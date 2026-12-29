package com.lin.repopilot.service;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.model.dto.PatchEditItem;
import com.lin.repopilot.model.dto.PatchValidationItem;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Deterministic validation of proposed edits. The model output is never trusted:
 * every edit must target an evidence Java file in the snapshot, match its original snippet
 * exactly once, produce a non-empty different replacement, respect file/edit caps, and leave the
 * file parseable by JavaParser at the configured language level. Rejected edits never mutate the
 * working copy; accepted edits are applied in order and the final contents are returned for diff
 * generation. Nothing here writes to the snapshot workspace or calls target repository code.
 */
@Component
public class PatchEditValidator {

    private static final int MAX_REASON_CHARS = 500;
    private static final int MAX_PARSER_MESSAGE_CHARS = 300;

    public record ValidationResult(
            List<PatchEditItem> submitted,
            List<PatchEditItem> accepted,
            List<PatchValidationItem> items,
            List<UnifiedDiffGenerator.FileChange> fileChanges) {
    }

    /**
     * @param allowedFiles          eligible evidence Java files (normalized path -> full original text)
     * @param fileRejectionReasons  reasons for evidence paths that were not eligible (normalized path -> reason)
     * @param submitted             model edits in submission order
     * @param structuralErrors      optional per-index structural parse errors (for malformed items)
     */
    public ValidationResult validate(Map<String, String> allowedFiles,
                                     Map<String, String> fileRejectionReasons,
                                     List<PatchEditItem> submitted,
                                     Map<Integer, String> structuralErrors,
                                     AppProperties.Patch cfg,
                                     ParserConfiguration.LanguageLevel languageLevel) {
        return validate(allowedFiles, fileRejectionReasons, submitted, structuralErrors, cfg, languageLevel,
                null, null);
    }

    /**
     * Phase 15 overload: additionally checks newly introduced calls against the task symbol index,
     * JRE reflection and the baseline call graph via {@link PatchSymbolValidator}. The old 6-arg
     * method keeps its original behaviour (no symbol check) for backward compatibility.
     */
    public ValidationResult validate(Map<String, String> allowedFiles,
                                     Map<String, String> fileRejectionReasons,
                                     List<PatchEditItem> submitted,
                                     Map<Integer, String> structuralErrors,
                                     AppProperties.Patch cfg,
                                     ParserConfiguration.LanguageLevel languageLevel,
                                     Long indexJobId,
                                     PatchSymbolValidator symbolValidator) {
        List<PatchEditItem> edits = submitted == null ? List.of() : submitted;
        Map<String, String> allowed = allowedFiles == null ? Map.of() : allowedFiles;
        Map<String, String> knownReasons = fileRejectionReasons == null ? Map.of() : fileRejectionReasons;
        Map<Integer, String> structErrors = structuralErrors == null ? Map.of() : structuralErrors;
        int maxFiles = Math.max(1, cfg.getMaxFiles());
        int maxEditsPerFile = Math.max(1, cfg.getMaxEditsPerFile());
        int maxSubmitted = Math.max(1, cfg.getMaxSubmittedEdits());
        int maxSnippetChars = Math.max(1, cfg.getMaxSnippetChars());

        JavaParser parser = new JavaParser(new ParserConfiguration().setLanguageLevel(languageLevel));
        Map<String, String> working = new LinkedHashMap<>();
        List<String> acceptedFileOrder = new ArrayList<>();
        Map<String, Integer> acceptedPerFile = new HashMap<>();
        Set<String> filesWithAccepted = new HashSet<>();
        Map<String, Boolean> baselineParse = new HashMap<>();
        List<PatchEditItem> acceptedEdits = new ArrayList<>();
        List<PatchValidationItem> items = new ArrayList<>();

        for (int pos = 0; pos < edits.size(); pos++) {
            PatchEditItem edit = edits.get(pos);
            if (edit == null) {
                items.add(new PatchValidationItem(pos, null, "REJECTED", "编辑条目为空", null, null));
                continue;
            }
            int idx = edit.index();
            String rawFile = edit.file() == null ? "" : edit.file().trim();
            String displayPath = rawFile.isEmpty() ? null : rawFile;
            String structural = structErrors.get(idx);
            if (structural != null) {
                items.add(new PatchValidationItem(idx, displayPath, "REJECTED", clip(structural), null, null));
                continue;
            }
            if (pos >= maxSubmitted) {
                items.add(new PatchValidationItem(idx, displayPath, "REJECTED",
                        clip("超过单次最多提交 " + maxSubmitted + " 条编辑上限"), null, null));
                continue;
            }
            String original = edit.originalSnippet();
            String replacement = edit.replacementSnippet();
            String rationale = edit.rationale();
            List<String> reasons = new ArrayList<>();
            if (rawFile.isEmpty()) {
                reasons.add("缺少文件路径");
            }
            if (original == null || original.isEmpty()) {
                reasons.add("originalSnippet 不能为空");
            } else if (original.isBlank()) {
                reasons.add("originalSnippet 不能为空白");
            } else if (original.length() > maxSnippetChars) {
                reasons.add("originalSnippet 超过 " + maxSnippetChars + " 字符上限");
            }
            if (replacement == null || replacement.isEmpty()) {
                reasons.add("replacementSnippet 不能为空");
            } else if (replacement.isBlank()) {
                reasons.add("replacementSnippet 不能为空白");
            } else if (replacement.length() > maxSnippetChars) {
                reasons.add("replacementSnippet 超过 " + maxSnippetChars + " 字符上限");
            }
            if (original != null && !original.isEmpty() && replacement != null
                    && replacement.equals(original)) {
                reasons.add("replacementSnippet 与 originalSnippet 相同，未产生修改");
            }
            if (rationale == null || rationale.isBlank()) {
                reasons.add("缺少 rationale");
            }
            String path = null;
            if (!rawFile.isEmpty()) {
                try {
                    path = FileTreeService.normalizePath(rawFile);
                } catch (BizException e) {
                    reasons.add("文件路径不合法：" + e.getMessage());
                }
            }
            if (path != null) {
                displayPath = path;
                String fileName = path.substring(path.lastIndexOf('/') + 1);
                if (SensitiveRules.isSensitive(fileName)) {
                    reasons.add("敏感文件不可修改");
                } else if (knownReasons.containsKey(path)) {
                    reasons.add(knownReasons.get(path));
                } else if (!allowed.containsKey(path)) {
                    reasons.add("文件不在有效证据涉及的 Java 文件范围内");
                }
            }
            if (reasons.isEmpty()) {
                if (!filesWithAccepted.contains(path) && filesWithAccepted.size() >= maxFiles) {
                    reasons.add("超过单次最多 " + maxFiles + " 个文件上限");
                } else if (acceptedPerFile.getOrDefault(path, 0) >= maxEditsPerFile) {
                    reasons.add("超过单文件最多 " + maxEditsPerFile + " 处编辑上限");
                }
            }
            if (reasons.isEmpty()) {
                boolean baselineOk = baselineParse.computeIfAbsent(path,
                        key -> parseOk(parser, allowed.get(key)));
                if (!baselineOk) {
                    reasons.add("原文件无法通过 JavaParser 解析，拒绝该文件的所有编辑");
                }
            }
            if (reasons.isEmpty()) {
                String originalContent = allowed.get(path);
                int originalCount = countOccurrences(originalContent, original);
                if (originalCount == 0) {
                    reasons.add("originalSnippet 在文件原文中未找到（必须逐字符精确匹配，含缩进）");
                } else if (originalCount > 1) {
                    reasons.add("originalSnippet 在文件原文中出现 " + originalCount + " 次（必须仅出现一次）");
                } else {
                    String current = working.getOrDefault(path, originalContent);
                    int currentCount = countOccurrences(current, original);
                    if (currentCount == 0) {
                        reasons.add("originalSnippet 在前序编辑后已不存在（与前面的编辑冲突）");
                    } else if (currentCount > 1) {
                        reasons.add("应用前序编辑后 originalSnippet 出现 " + currentCount + " 次（必须仅出现一次）");
                    } else {
                        int matchPos = current.indexOf(original);
                        String next = current.substring(0, matchPos) + replacement
                                + current.substring(matchPos + original.length());
                        if (next.isBlank()) {
                            reasons.add("编辑后文件内容为空，拒绝（不允许删除文件内容）");
                        } else {
                            ParseResult<CompilationUnit> parsed = parser.parse(next);
                            if (!parsed.isSuccessful() || parsed.getResult().isEmpty()) {
                                reasons.add("应用编辑后 JavaParser 解析失败：" + firstProblem(parsed));
                            } else {
                                List<String> symbolReasons = symbolValidator == null ? List.of()
                                        : symbolValidator.validate(current, next, indexJobId);
                                if (!symbolReasons.isEmpty()) {
                                    reasons.addAll(symbolReasons);
                                } else {
                                    working.put(path, next);
                                    if (filesWithAccepted.add(path)) {
                                        acceptedFileOrder.add(path);
                                    }
                                    acceptedPerFile.merge(path, 1, Integer::sum);
                                    int startLine = lineAt(current, matchPos);
                                    int endLine = lineAt(current, matchPos + Math.max(0, original.length() - 1));
                                    items.add(new PatchValidationItem(idx, path, "ACCEPTED", null,
                                            startLine, endLine));
                                    acceptedEdits.add(new PatchEditItem(idx, path, original, replacement, rationale));
                                    continue;
                                }
                            }
                        }
                    }
                }
            }
            items.add(new PatchValidationItem(idx, displayPath, "REJECTED",
                    clip(String.join("；", reasons)), null, null));
        }

        List<UnifiedDiffGenerator.FileChange> changes = new ArrayList<>();
        for (String path : acceptedFileOrder) {
            String originalContent = allowed.get(path);
            String modified = working.get(path);
            if (originalContent != null && modified != null && !originalContent.equals(modified)) {
                changes.add(new UnifiedDiffGenerator.FileChange(path, originalContent, modified));
            }
        }
        return new ValidationResult(edits, acceptedEdits, items, changes);
    }

    private static boolean parseOk(JavaParser parser, String content) {
        if (content == null) {
            return false;
        }
        ParseResult<CompilationUnit> result = parser.parse(content);
        return result.isSuccessful() && result.getResult().isPresent();
    }

    private static String firstProblem(ParseResult<CompilationUnit> parsed) {
        if (parsed == null || parsed.getProblems() == null || parsed.getProblems().isEmpty()) {
            return "未知解析错误";
        }
        String message = parsed.getProblems().get(0).getMessage();
        if (message == null || message.isBlank()) {
            message = "未知解析错误";
        }
        return message.length() > MAX_PARSER_MESSAGE_CHARS
                ? message.substring(0, MAX_PARSER_MESSAGE_CHARS) : message;
    }

    private static int countOccurrences(String text, String snippet) {
        int count = 0;
        int from = 0;
        while (true) {
            int index = text.indexOf(snippet, from);
            if (index < 0) {
                break;
            }
            count++;
            from = index + 1;
        }
        return count;
    }

    private static int lineAt(String text, int offset) {
        int line = 1;
        int limit = Math.min(offset, text.length());
        for (int i = 0; i < limit; i++) {
            if (text.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    private static String clip(String value) {
        if (value == null) {
            return "";
        }
        return value.length() > MAX_REASON_CHARS ? value.substring(0, MAX_REASON_CHARS) : value;
    }
}
