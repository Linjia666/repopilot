package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.SourceLineView;
import com.lin.repopilot.model.dto.SourceView;
import com.lin.repopilot.model.dto.TreeEntry;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * Read-only source snippets straight from Git blobs. No logger is used here: file contents and
 * paths are never written to logs. Sensitive file names are rejected before any lookup or read.
 */
@Service
public class SourceService {

    public static final int MAX_LINES = 200;
    private static final long MAX_SOURCE_BYTES = 2L * 1024 * 1024;

    private final SnapshotMapper snapshotMapper;
    private final WorkspaceManager workspaceManager;
    private final GitTreeInspector gitTreeInspector;

    public SourceService(SnapshotMapper snapshotMapper, WorkspaceManager workspaceManager,
                         GitTreeInspector gitTreeInspector) {
        this.snapshotMapper = snapshotMapper;
        this.workspaceManager = workspaceManager;
        this.gitTreeInspector = gitTreeInspector;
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
        List<String> allLines = TextLines.lines(content);
        int totalLines = allLines.size();
        String language = Languages.detect(path);
        if (totalLines == 0) {
            if (start > 1) {
                throw invalid("startLine 超出文件总行数（0）");
            }
            return new SourceView(snapshotId, snapshot.getCommitSha(), path, language, 1, 0, 0, List.of());
        }
        if (start > totalLines) {
            throw invalid("startLine 超出文件总行数（" + totalLines + "）");
        }
        int actualEnd = Math.min(end, totalLines);
        List<SourceLineView> lines = new ArrayList<>(actualEnd - start + 1);
        for (int line = start; line <= actualEnd; line++) {
            lines.add(new SourceLineView(line, allLines.get(line - 1)));
        }
        return new SourceView(snapshotId, snapshot.getCommitSha(), path, language, start, actualEnd, totalLines, lines);
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_PARAMETER, message);
    }
}
