package com.lin.repopilot.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.model.dto.PatchRepairFeedback;
import com.lin.repopilot.model.dto.PatchValidationItem;
import com.lin.repopilot.model.dto.PatchValidationView;
import com.lin.repopilot.model.dto.TestCaseResultView;
import com.lin.repopilot.model.dto.TestQualitySummaryView;
import com.lin.repopilot.model.entity.PatchSuggestion;
import com.lin.repopilot.model.entity.PatchValidation;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Builds bounded, sanitized failure feedback for the next automatic repair round. Compile errors
 * are extracted from the stored sandbox log, failed cases prefer stored test_case_result rows and
 * fall back to log parsing, baseline comparison comes from the persisted test-quality summary, and
 * generation-stage rejections come from the patch validation JSON. All text is masked with
 * {@link SecretScanner} before persistence or prompt injection.
 */
@Component
public class PatchRepairFeedbackBuilder {

    static final int MAX_COMPILE_ERRORS = 10;
    static final int MAX_FAILED_TESTS = 10;
    static final int MAX_EDIT_REJECTIONS = 10;
    static final int MAX_TEXT_CHARS = 500;
    static final int MAX_LOG_EXCERPT_CHARS = 2000;
    /** Fail-closed placeholder used when masking itself fails; raw text is never persisted or prompted. */
    static final String REDACT_FAILED_PLACEHOLDER = "[脱敏失败，内容已丢弃]";

    private static final Pattern COMPILE_ERROR = Pattern.compile(
            "(?m)^(?:\\[ERROR\\]\\s+)?(?:/work/)?([^\\s:\\[\\]]+\\.java):\\[(\\d+)(?:,\\d+)?\\]\\s*(.+)$");
    private static final Pattern FAILED_TEST_LINE = Pattern.compile(
            "(?m)^\\[ERROR\\]\\s+(?:Failures:\\s*)?([\\w.$]+)\\.([\\w$]+)(?:\\.[\\w$]+)?\\s*.*$");
    private static final Pattern TESTS_RUN = Pattern.compile("Tests run:\\s*(\\d+),\\s*Failures:\\s*(\\d+),\\s*Errors:\\s*(\\d+)");

    private final SecretScanner secretScanner;
    private final ObjectMapper objectMapper;
    private final int maxSnippetChars;

    public PatchRepairFeedbackBuilder(SecretScanner secretScanner, AppProperties properties,
                                      ObjectMapper objectMapper) {
        this.secretScanner = secretScanner;
        this.maxSnippetChars = properties.getSecret().getMaxSnippetChars();
        this.objectMapper = objectMapper.copy()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    public PatchRepairFeedback build(int round, PatchSuggestion sourcePatch, PatchValidation sourceValidation,
                                     TestQualitySummaryView quality, String logText) {
        int sourceVersion = sourcePatch == null || sourcePatch.getVersion() == null
                ? 0 : sourcePatch.getVersion();
        List<PatchRepairFeedback.CompileErrorItem> compileErrors = parseCompileErrors(logText);
        List<PatchRepairFeedback.FailedTestItem> failedTests = failedTests(quality, logText);
        PatchRepairFeedback.BaselineCompare baseline = baselineCompare(quality);
        List<String> editRejections = editRejections(sourcePatch);
        // Prefer the sandbox validation's error code/message when present (sandbox failures leave
        // the patch READY with null error fields); fall back to the patch's generation error.
        String rawCode = hasText(sourceValidation == null ? null : sourceValidation.getErrorCode())
                ? sourceValidation.getErrorCode()
                : (sourcePatch == null ? null : sourcePatch.getErrorCode());
        String rawMessage = hasText(sourceValidation == null ? null : sourceValidation.getErrorMessage())
                ? sourceValidation.getErrorMessage()
                : (sourcePatch == null ? null : sourcePatch.getErrorMessage());
        String safeError = sanitize(rawMessage);
        String logExcerpt = logExcerpt(logText);
        return new PatchRepairFeedback(
                round,
                sourceVersion,
                sourceValidation == null ? null : sourceValidation.getId(),
                sourceValidation == null ? null : sourceValidation.getStatus(),
                clip(sanitize(rawCode), 60),
                safeError == null ? null : clip(safeError, MAX_TEXT_CHARS),
                compileErrors,
                failedTests,
                baseline,
                editRejections,
                logExcerpt);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    public String summary(PatchRepairFeedback feedback) {
        if (feedback == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("v").append(feedback.sourcePatchVersion()).append(' ');
        if (feedback.sandboxStatus() != null && !feedback.sandboxStatus().isBlank()) {
            sb.append(feedback.sandboxStatus());
        } else {
            sb.append("生成失败");
            if (feedback.errorCode() != null) {
                sb.append('(').append(feedback.errorCode()).append(')');
            }
        }
        if (feedback.compileErrors() != null && !feedback.compileErrors().isEmpty()) {
            sb.append("：编译错误 ").append(feedback.compileErrors().size()).append(" 条");
            PatchRepairFeedback.CompileErrorItem first = feedback.compileErrors().get(0);
            sb.append("（").append(clip(first.file(), 120));
            if (first.line() != null) {
                sb.append(':').append(first.line());
            }
            sb.append(' ').append(clip(first.message(), 120)).append("）");
        } else if (feedback.failedTests() != null && !feedback.failedTests().isEmpty()) {
            PatchRepairFeedback.FailedTestItem first = feedback.failedTests().get(0);
            sb.append("：失败用例 ").append(feedback.failedTests().size()).append(" 个（")
                    .append(clip(first.classname(), 100)).append('#').append(clip(first.testName(), 100))
                    .append(' ').append(clip(first.message(), 120)).append("）");
        } else if (feedback.errorMessage() != null && !feedback.errorMessage().isBlank()) {
            sb.append("：").append(clip(feedback.errorMessage(), 180));
        }
        if (feedback.editRejections() != null && !feedback.editRejections().isEmpty()) {
            sb.append("；编辑被拦截：").append(clip(feedback.editRejections().get(0), 180));
        }
        return clip(sb.toString(), 500);
    }

    List<PatchRepairFeedback.CompileErrorItem> parseCompileErrors(String logText) {
        if (logText == null || logText.isBlank()) {
            return List.of();
        }
        Set<String> seen = new LinkedHashSet<>();
        List<PatchRepairFeedback.CompileErrorItem> items = new ArrayList<>();
        Matcher matcher = COMPILE_ERROR.matcher(logText);
        while (matcher.find() && items.size() < MAX_COMPILE_ERRORS) {
            String file = matcher.group(1).replace('\\', '/');
            if (file.startsWith("/work/")) {
                file = file.substring("/work/".length());
            }
            Integer line;
            try {
                line = Integer.valueOf(matcher.group(2));
            } catch (NumberFormatException e) {
                line = null;
            }
            String message = clip(sanitize(matcher.group(3)), MAX_TEXT_CHARS);
            String key = file + ":" + line + ":" + message;
            if (message == null || message.isBlank() || !seen.add(key)) {
                continue;
            }
            items.add(new PatchRepairFeedback.CompileErrorItem(clip(file, 300), line, message));
        }
        return items;
    }

    private List<PatchRepairFeedback.FailedTestItem> failedTests(TestQualitySummaryView quality, String logText) {
        List<PatchRepairFeedback.FailedTestItem> items = new ArrayList<>();
        if (quality != null && quality.cases() != null) {
            for (TestCaseResultView item : quality.cases()) {
                if (item == null || items.size() >= MAX_FAILED_TESTS) {
                    continue;
                }
                if (!"FAILED".equals(item.status()) && !"ERROR".equals(item.status())) {
                    continue;
                }
                String message = clip(sanitize(item.failureMessage()), MAX_TEXT_CHARS);
                items.add(new PatchRepairFeedback.FailedTestItem(clip(item.classname(), 200),
                        clip(item.testName(), 160), item.status(), message));
            }
        }
        if (!items.isEmpty() || logText == null || logText.isBlank()) {
            return items;
        }
        Set<String> seen = new LinkedHashSet<>();
        Matcher matcher = FAILED_TEST_LINE.matcher(logText);
        while (matcher.find() && items.size() < MAX_FAILED_TESTS) {
            String classname = matcher.group(1);
            String testName = matcher.group(2);
            if (!seen.add(classname + "#" + testName)) {
                continue;
            }
            items.add(new PatchRepairFeedback.FailedTestItem(clip(classname, 200), clip(testName, 160),
                    "FAILED", "日志解析到失败用例（摘要不可用）"));
        }
        return items;
    }

    private PatchRepairFeedback.BaselineCompare baselineCompare(TestQualitySummaryView quality) {
        if (quality == null) {
            // Fail-closed: without a persisted test-quality summary no baseline counts are invented.
            return new PatchRepairFeedback.BaselineCompare(null, null, "NOT_COMPARED", null, null, null,
                    "无测试质量摘要，未进行基线对比（NOT_COMPARED）");
        }
        return new PatchRepairFeedback.BaselineCompare(
                quality.baselineValidationId(),
                quality.baselineReportStatus(),
                quality.compareStatus(),
                quality.newFailureCount(),
                quality.fixedFailureCount(),
                quality.unchangedFailureCount(),
                clip(sanitize(quality.compareNote()), 400));
    }

    private List<String> editRejections(PatchSuggestion sourcePatch) {
        if (sourcePatch == null || sourcePatch.getValidationJson() == null
                || sourcePatch.getValidationJson().isBlank()) {
            return List.of();
        }
        try {
            PatchValidationView view = objectMapper.readValue(sourcePatch.getValidationJson(),
                    PatchValidationView.class);
            if (view == null || view.items() == null) {
                return List.of();
            }
            List<String> rejections = new ArrayList<>();
            for (PatchValidationItem item : view.items()) {
                if (item == null || !"REJECTED".equals(item.status()) || rejections.size() >= MAX_EDIT_REJECTIONS) {
                    continue;
                }
                StringBuilder sb = new StringBuilder();
                sb.append('#').append(item.index() + 1).append(' ');
                if (item.file() != null && !item.file().isBlank()) {
                    sb.append(item.file()).append(' ');
                }
                sb.append(item.reason() == null ? "未通过校验" : item.reason());
                rejections.add(clip(sanitize(sb.toString()), MAX_TEXT_CHARS));
            }
            return rejections;
        } catch (Exception e) {
            return List.of();
        }
    }

    private String logExcerpt(String logText) {
        if (logText == null || logText.isBlank()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        int lines = 0;
        for (String line : logText.split("\\R")) {
            if (lines >= 60 || sb.length() >= MAX_LOG_EXCERPT_CHARS) {
                break;
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.contains("ERROR") || trimmed.contains("FAIL") || trimmed.contains("Tests run:")
                    || trimmed.contains("BUILD") || trimmed.contains("Exception")
                    || trimmed.contains("expected:") || trimmed.contains("but was:")) {
                sb.append(clip(sanitize(trimmed), 300)).append('\n');
                lines++;
            }
        }
        String excerpt = sb.toString().trim();
        return excerpt.isEmpty() ? null : clip(excerpt, MAX_LOG_EXCERPT_CHARS);
    }

    /**
     * Masks credentials before persistence or prompt injection. Fail-closed: if masking throws,
     * the raw text is dropped and replaced by a fixed placeholder instead of being returned as-is.
     * Package-private so {@link PatchRepairService} uses the same masking for persisted messages.
     */
    String sanitize(String text) {
        if (text == null) {
            return null;
        }
        try {
            return secretScanner.redactText(text, maxSnippetChars);
        } catch (RuntimeException e) {
            return REDACT_FAILED_PLACEHOLDER;
        }
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }
}
