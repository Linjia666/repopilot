package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.TreeEntry;
import com.lin.repopilot.model.dto.TreeView;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class FileTreeService {

    private static final Logger log = LoggerFactory.getLogger(FileTreeService.class);

    private final SnapshotMapper snapshotMapper;
    private final WorkspaceManager workspaceManager;
    private final GitTreeInspector gitTreeInspector;

    public FileTreeService(SnapshotMapper snapshotMapper, WorkspaceManager workspaceManager,
                           GitTreeInspector gitTreeInspector) {
        this.snapshotMapper = snapshotMapper;
        this.workspaceManager = workspaceManager;
        this.gitTreeInspector = gitTreeInspector;
    }

    public TreeView listTree(Long snapshotId, String rawPath) {
        String path = normalizePath(rawPath);
        RepositorySnapshot snapshot = snapshotMapper.findById(snapshotId);
        if (snapshot == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "快照不存在");
        }
        Path workspaceDir = workspaceManager.resolveWithinRoot(snapshot.getWorkspacePath());
        try {
            List<TreeEntry> entries = gitTreeInspector.listDirectory(workspaceDir, snapshot.getCommitSha(), path);
            return new TreeView(path, snapshot.getCommitSha(), entries);
        } catch (IOException e) {
            log.warn("Failed to list tree for snapshot {}: {}", snapshotId, e.getClass().getSimpleName());
            throw new BizException(ErrorCode.INTERNAL_ERROR, "读取文件树失败");
        }
    }

    static String normalizePath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return "";
        }
        if (rawPath.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
            throw forbidden("路径包含控制字符");
        }
        if (rawPath.startsWith("/") || rawPath.startsWith("\\") || rawPath.contains("\\") || rawPath.contains(":")) {
            throw forbidden("路径不允许为绝对路径或包含反斜杠");
        }
        String path = rawPath.endsWith("/") ? rawPath.substring(0, rawPath.length() - 1) : rawPath;
        if (path.isEmpty()) {
            throw forbidden("路径不合法");
        }
        String[] segments = path.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw forbidden("路径包含非法片段");
            }
        }
        return String.join("/", segments);
    }

    private static BizException forbidden(String message) {
        return new BizException(ErrorCode.PATH_FORBIDDEN, message);
    }
}
