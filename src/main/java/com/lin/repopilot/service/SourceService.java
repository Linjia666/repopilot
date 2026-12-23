package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.CodeContentHit;
import com.lin.repopilot.model.dto.CodeContentSearchView;
import com.lin.repopilot.model.dto.SourceLineView;
import com.lin.repopilot.model.dto.SourceView;
import com.lin.repopilot.model.dto.TreeEntry;
import com.lin.repopilot.model.entity.IndexedFile;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;

/**
 * Read-only source snippets straight from Git blobs. No logger is used here: file contents and
 * paths are never written to logs. Sensitive file names are rejected before any lookup or read.
 * Also hosts the literal content search used by the investigation agent; it reads only indexed
 * Java blobs, skips sensitive files without reading them and caps both hit count and line length.
 */
@Service
public class SourceService {

    public static final int MAX_LINES = 200;
    public static final int MAX_CONTENT_HITS = 200;
    public static final int CONTENT_HIT_MAX_CHARS = 240;
    public static final int CONTENT_CONTEXT_RADIUS = 3;
    private static final int MAX_CONTENT_KEYWORD_LENGTH = 200;
    private static final long MAX_SOURCE_BYTES = 2L * 1024 * 1024;

    private final SnapshotMapper snapshotMapper;
    private final WorkspaceManager workspaceManager;
    private final GitTreeInspector gitTreeInspector;
    private final IndexedFileMapper indexedFileMapper;

    public SourceService(SnapshotMapper snapshotMapper, WorkspaceManager workspaceManager,
                         GitTreeInspector gitTreeInspector, IndexedFileMapper indexedFileMapper) {
        this.snapshotMapper = snapshotMapper;
        this.workspaceManager = workspaceManager;
        this.gitTreeInspector = gitTreeInspector;
        this.indexedFileMapper = indexedFileMapper;
    }

    public SourceView getSource(Long snapshotId, String rawPath, Integer startLine, Integer endLine) {
        if (rawPath == null || rawPath.isBlank()) {
            throw invalid("参数 path 不能为空");
        }
        String path = FileTreeService.normalizePath(rawPath);
        if (path.isEmpty()) {
            throw invalid("参数 path 不能为空");
        }
        int start = startLine == null ? 1 : startLine;
        if (start < 1) {
            throw invalid("参数 startLine 必须 >= 1");
        }
        int end;
        if (endLine == null) {
            long proposed = (long) start + MAX_LINES - 1L;
            end = proposed > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) proposed;
        } else {
            end = endLine;
            if (end < start) {
                throw invalid("参数 endLine 必须 >= startLine");
            }
        }
        if ((long) end - start + 1L > MAX_LINES) {
            throw invalid("单次最多读取 " + MAX_LINES + " 行源码");
        }

        String fileName = path.substring(path.lastIndexOf('/') + 1);
        if (SensitiveRules.isSensitive(fileName)) {
            throw new BizException(ErrorCode.PATH_FORBIDDEN, "敏感文件不允许读取源码");
        }

        RepositorySnapshot snapshot = snapshotMapper.findById(snapshotId);
        if (snapshot == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "快照不存在");
        }
        Path workspaceDir = workspaceManager.resolveWithinRoot(snapshot.getWorkspacePath());
        LoadedFile loaded = loadRegularTextFile(snapshot, workspaceDir, path);
        List<String> allLines = TextLines.lines(loaded.content());
        int totalLines = allLines.size();
        if (totalLines == 0) {
            if (start > 1) {
                throw invalid("startLine 超出文件总行数（0）");
            }
            return new SourceView(snapshotId, snapshot.getCommitSha(), path, loaded.language(), 1, 0, 0, List.of());
        }
        if (start > totalLines) {
            throw invalid("startLine 超出文件总行数（" + totalLines + "）");
        }
        int actualEnd = Math.min(end, totalLines);
        List<SourceLineView> lines = new ArrayList<>(actualEnd - start + 1);
        for (int line = start; line <= actualEnd; line++) {
            lines.add(new SourceLineView(line, allLines.get(line - 1)));
        }
        return new SourceView(snapshotId, snapshot.getCommitSha(), path, loaded.language(),
                start, actualEnd, totalLines, lines);
    }

    /**
     * Reads the complete UTF-8 text of one regular file in the snapshot (same path, sensitive
     * name, file type, size and NUL checks as {@link #getSource}). Read-only: the snapshot
     * workspace is never modified. File content is returned to the caller only and never logged.
     */
    public String readSourceText(Long snapshotId, String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw invalid("参数 path 不能为空");
        }
        String path = FileTreeService.normalizePath(rawPath);
        if (path.isEmpty()) {
            throw invalid("参数 path 不能为空");
        }
        String fileName = path.substring(path.lastIndexOf('/') + 1);
        if (SensitiveRules.isSensitive(fileName)) {
            throw new BizException(ErrorCode.PATH_FORBIDDEN, "敏感文件不允许读取源码");
        }
        RepositorySnapshot snapshot = snapshotMapper.findById(snapshotId);
        if (snapshot == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "快照不存在");
        }
        Path workspaceDir = workspaceManager.resolveWithinRoot(snapshot.getWorkspacePath());
        return loadRegularTextFile(snapshot, workspaceDir, path).content();
    }

    /**
     * Case-insensitive literal search over the Java files recorded in the given index version.
     * Only files already indexed as Java are read; sensitive names and sensitive index entries are
     * skipped before any blob lookup; non-Java files are never read. At most
     * {@value #MAX_CONTENT_HITS} hits are collected; each hit carries the hit line plus
     * {@value #CONTENT_CONTEXT_RADIUS} lines of context on both sides, and every returned line
     * text is clipped to {@value #CONTENT_HIT_MAX_CHARS} chars. When more hits exist than the cap,
     * {@code truncated} is true.
     */
    public CodeContentSearchView searchJavaContent(Long snapshotId, Long indexJobId, String rawKeyword,
                                                   int page, int size) {
        if (rawKeyword == null || rawKeyword.isBlank()) {
            throw invalid("参数 keyword 不能为空");
        }
        String keyword = rawKeyword.trim();
        if (keyword.length() > MAX_CONTENT_KEYWORD_LENGTH) {
            throw invalid("参数 keyword 长度不能超过 " + MAX_CONTENT_KEYWORD_LENGTH);
        }
        if (page < 1) {
            throw invalid("参数 page 必须 >= 1");
        }
        if (size < 1 || size > 30) {
            throw invalid("参数 size 必须在 1-30 之间");
        }
        RepositorySnapshot snapshot = snapshotMapper.findById(snapshotId);
        if (snapshot == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "快照不存在");
        }
        if (indexJobId == null) {
            throw new BizException(ErrorCode.INDEX_NOT_READY, "快照尚未建立可用索引，请先建立索引");
        }
        Path workspaceDir = workspaceManager.resolveWithinRoot(snapshot.getWorkspacePath());
        String keywordLower = keyword.toLowerCase(Locale.ROOT);
        List<IndexedFile> indexedFiles = new ArrayList<>(indexedFileMapper.findByIndexJobId(indexJobId));
        indexedFiles.sort(Comparator.comparing(IndexedFile::getPath, Comparator.nullsLast(String::compareTo)));

        List<CodeContentHit> hits = new ArrayList<>();
        boolean truncated = false;
        int filesScanned = 0;
        int filesSkippedSensitive = 0;
        outer:
        for (IndexedFile file : indexedFiles) {
            String rawPath = file.getPath();
            if (rawPath == null || rawPath.isBlank()) {
                continue;
            }
            String fileName = rawPath.substring(rawPath.lastIndexOf('/') + 1);
            if ("SKIPPED_SENSITIVE".equals(file.getParseStatus()) || SensitiveRules.isSensitive(fileName)) {
                filesSkippedSensitive++;
                continue;
            }
            if (!Languages.JAVA.equals(file.getLanguage())) {
                continue;
            }
            if (!"PARSED".equals(file.getParseStatus()) && !"PARSE_FAILED".equals(file.getParseStatus())) {
                continue;
            }
            String path;
            try {
                path = FileTreeService.normalizePath(rawPath);
            } catch (BizException e) {
                continue;
            }
            if (path.isEmpty()) {
                continue;
            }
            LoadedFile loaded;
            try {
                loaded = loadRegularTextFile(snapshot, workspaceDir, path);
            } catch (BizException e) {
                // Files that fail the same source read checks (binary, too large, missing) are skipped.
                continue;
            }
            filesScanned++;
            List<String> lines = TextLines.lines(loaded.content());
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (!line.toLowerCase(Locale.ROOT).contains(keywordLower)) {
                    continue;
                }
                if (hits.size() >= MAX_CONTENT_HITS) {
                    truncated = true;
                    break outer;
                }
                int hitLine = i + 1;
                int contextStart = Math.max(1, hitLine - CONTENT_CONTEXT_RADIUS);
                int contextEnd = Math.min(lines.size(), hitLine + CONTENT_CONTEXT_RADIUS);
                List<SourceLineView> context = new ArrayList<>(contextEnd - contextStart + 1);
                for (int l = contextStart; l <= contextEnd; l++) {
                    context.add(new SourceLineView(l, clipContentLine(lines.get(l - 1))));
                }
                hits.add(new CodeContentHit(path, hitLine, clipContentLine(line), contextStart, contextEnd,
                        List.copyOf(context)));
            }
        }
        long total = hits.size();
        int totalPages = total == 0 ? 0 : (int) ((total + size - 1) / size);
        long offset = (long) (page - 1) * size;
        List<CodeContentHit> pageHits = offset >= total ? List.of()
                : List.copyOf(hits.subList((int) offset, (int) Math.min(total, offset + size)));
        return new CodeContentSearchView(keyword, indexJobId, pageHits, total, page, size, totalPages,
                pageHits.size(), truncated, MAX_CONTENT_HITS, filesScanned, filesSkippedSensitive);
    }

    private record LoadedFile(String content, String language) {
    }

    private static String clipContentLine(String line) {
        return line.length() > CONTENT_HIT_MAX_CHARS ? line.substring(0, CONTENT_HIT_MAX_CHARS) : line;
    }

    private LoadedFile loadRegularTextFile(RepositorySnapshot snapshot, Path workspaceDir, String path) {
        TreeEntry entry;
        try {
            entry = gitTreeInspector.findEntry(workspaceDir, snapshot.getCommitSha(), path);
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "读取文件信息失败");
        }
        if (entry == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "文件不存在");
        }
        if (!"FILE".equals(entry.type())) {
            throw new BizException(ErrorCode.PATH_FORBIDDEN, "仅支持读取普通文件");
        }
        if (entry.size() != null && entry.size() > MAX_SOURCE_BYTES) {
            throw invalid("文件超过源码查看上限（2 MB）");
        }
        String content;
        try {
            byte[] bytes = gitTreeInspector.readBlob(workspaceDir, snapshot.getCommitSha(), path);
            content = TextLines.decodeUtf8(bytes);
        } catch (CharacterCodingException e) {
            throw invalid("文件不是有效的 UTF-8 文本");
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "读取源码失败");
        }
        if (TextLines.containsNul(content)) {
            throw invalid("文件包含 NUL 字节，疑似二进制文件");
        }
        return new LoadedFile(content, Languages.detect(path));
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_PARAMETER, message);
    }
}
