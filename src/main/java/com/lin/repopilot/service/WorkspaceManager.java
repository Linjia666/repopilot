package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class WorkspaceManager {

    private static final Logger log = LoggerFactory.getLogger(WorkspaceManager.class);
    private static final String SNAPSHOTS_DIR = "snapshots";

    private final AppProperties properties;
    private final Path root;
    private final Set<String> activeWrites = ConcurrentHashMap.newKeySet();

    public WorkspaceManager(AppProperties properties) {
        this.properties = properties;
        this.root = Paths.get(properties.getWorkspace().getRoot()).toAbsolutePath().normalize();
    }

    @PostConstruct
    public void init() throws IOException {
        Files.createDirectories(root.resolve(SNAPSHOTS_DIR));
        log.info("Workspace root initialized: {}", root);
    }

    public Path root() {
        return root;
    }

    public String newSnapshotRelativePath() {
        return SNAPSHOTS_DIR + "/" + UUID.randomUUID();
    }

    public Path resolveWithinRoot(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw forbidden("工作区相对路径为空");
        }
        if (relativePath.startsWith("/") || relativePath.startsWith("\\") || relativePath.contains("\\")
                || relativePath.contains(":") || relativePath.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
            throw forbidden("工作区路径包含非法字符");
        }
        String[] segments = relativePath.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw forbidden("工作区路径包含非法片段");
            }
        }
        Path resolved = root.resolve(relativePath).normalize();
        Path snapshotsBase = root.resolve(SNAPSHOTS_DIR).normalize();
        if (!resolved.startsWith(snapshotsBase) || resolved.equals(snapshotsBase)) {
            throw forbidden("工作区路径越界，拒绝访问");
        }
        return resolved;
    }

    public long usedBytes() {
        if (!Files.isDirectory(root)) {
            return 0L;
        }
        long[] total = {0L};
        try (Stream<Path> stream = Files.walk(root)) {
            stream.forEach(p -> {
                try {
                    if (Files.isRegularFile(p)) {
                        total[0] += Files.size(p);
                    }
                } catch (IOException ignored) {
                    // best effort accounting
                }
            });
        } catch (IOException e) {
            log.warn("Failed to compute workspace usage: {}", e.getClass().getSimpleName());
        }
        return total[0];
    }

    public long usableSpaceBytes() {
        try {
            return Files.getFileStore(root).getUsableSpace();
        } catch (IOException e) {
            log.warn("Failed to read usable disk space: {}", e.getClass().getSimpleName());
            return 0L;
        }
    }

    public long quotaBytes() {
        return properties.getWorkspace().getQuotaMb() * 1024L * 1024L;
    }

    public void markActiveWriting(String relativePath) {
        activeWrites.add(relativePath);
    }

    public void unmarkActiveWriting(String relativePath) {
        if (relativePath != null) {
            activeWrites.remove(relativePath);
        }
    }

    public boolean isActiveWriting(String relativePath) {
        return relativePath != null && activeWrites.contains(relativePath);
    }

    public boolean deleteWorkspaceQuietly(String relativePath) {
        if (isActiveWriting(relativePath)) {
            log.warn("Skip cleaning workspace {} because a clone thread is still writing to it", relativePath);
            return false;
        }
        try {
            Path dir = resolveWithinRoot(relativePath);
            deleteRecursively(dir);
            return !Files.exists(dir);
        } catch (Exception e) {
            log.warn("Failed to clean workspace {}: {}", relativePath, e.getClass().getSimpleName());
            return false;
        }
    }

    public void cleanOrphanWorkspaces(Set<String> referencedRelativePaths) {
        Path base = root.resolve(SNAPSHOTS_DIR).normalize();
        if (!Files.isDirectory(base)) {
            return;
        }
        try (Stream<Path> stream = Files.list(base)) {
            stream.filter(Files::isDirectory).forEach(path -> {
                String relative = SNAPSHOTS_DIR + "/" + path.getFileName();
                if (!referencedRelativePaths.contains(relative)) {
                    deleteWorkspaceQuietly(relative);
                }
            });
        } catch (IOException e) {
            log.warn("Failed to scan workspace for orphan directories: {}", e.getClass().getSimpleName());
        }
    }

    public void deleteRecursively(Path dir) throws IOException {
        Path normalized = dir.toAbsolutePath().normalize();
        Path snapshotsBase = root.resolve(SNAPSHOTS_DIR).normalize();
        if (!normalized.startsWith(snapshotsBase) || normalized.equals(snapshotsBase)) {
            throw forbidden("拒绝删除工作区之外的路径");
        }
        if (!Files.exists(normalized)) {
            return;
        }
        Files.walkFileTree(normalized, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                deleteReadOnlyAware(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                deleteReadOnlyAware(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private void deleteReadOnlyAware(Path path) throws IOException {
        try {
            Files.deleteIfExists(path);
        } catch (AccessDeniedException e) {
            // Git pack files and directories checked out by JGit may be read-only on Windows.
            java.io.File file = path.toFile();
            if (file.exists()) {
                file.setWritable(true);
            }
            Files.deleteIfExists(path);
        }
    }

    private BizException forbidden(String message) {
        return new BizException(ErrorCode.PATH_FORBIDDEN, message);
    }
}
