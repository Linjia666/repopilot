package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.model.dto.TreeEntry;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.springframework.stereotype.Component;

/**
 * Reads file metadata strictly from Git tree objects at the given commit, never from the filesystem,
 * so symbolic links are reported as SYMLINK and never followed.
 */
@Component
public class GitTreeInspector {

    public record TreeStats(int fileCount, long totalBytes) {
    }

    public TreeStats stats(Path workspaceDir, String commitSha) throws IOException {
        try (Repository repo = open(workspaceDir);
             RevWalk revWalk = new RevWalk(repo);
             TreeWalk treeWalk = new TreeWalk(repo)) {
            RevCommit commit = revWalk.parseCommit(ObjectId.fromString(commitSha));
            treeWalk.addTree(commit.getTree());
            treeWalk.setRecursive(true);
            int count = 0;
            long bytes = 0L;
            while (treeWalk.next()) {
                count++;
                if (!FileMode.GITLINK.equals(treeWalk.getFileMode(0))) {
                    bytes += blobSize(repo, treeWalk.getObjectId(0));
                }
            }
            return new TreeStats(count, bytes);
        }
    }

    public List<TreeEntry> listDirectory(Path workspaceDir, String commitSha, String normalizedPath) throws IOException {
        try (Repository repo = open(workspaceDir); RevWalk revWalk = new RevWalk(repo)) {
            RevCommit commit = revWalk.parseCommit(ObjectId.fromString(commitSha));
            ObjectId treeId = commit.getTree().getId();
            if (!normalizedPath.isEmpty()) {
                for (String segment : normalizedPath.split("/")) {
                    treeId = findSubtree(repo, treeId, segment, normalizedPath);
                }
            }
            List<TreeEntry> entries = new ArrayList<>();
            try (TreeWalk treeWalk = new TreeWalk(repo)) {
                treeWalk.addTree(treeId);
                treeWalk.setRecursive(false);
                while (treeWalk.next()) {
                    String name = treeWalk.getNameString();
                    FileMode mode = treeWalk.getFileMode(0);
                    ObjectId objectId = treeWalk.getObjectId(0);
                    String path = normalizedPath.isEmpty() ? name : normalizedPath + "/" + name;
                    if (treeWalk.isSubtree()) {
                        entries.add(new TreeEntry(path, name, "DIR", null, null, false,
                                hasVisibleChildren(repo, objectId)));
                    } else if (FileMode.GITLINK.equals(mode)) {
                        entries.add(new TreeEntry(path, name, "SUBMODULE", null, objectId.getName(), false, null));
                    } else if (FileMode.SYMLINK.equals(mode)) {
                        entries.add(new TreeEntry(path, name, "SYMLINK", blobSize(repo, objectId),
                                objectId.getName(), SensitiveRules.isSensitive(name), null));
                    } else {
                        entries.add(new TreeEntry(path, name, "FILE", blobSize(repo, objectId),
                                objectId.getName(), SensitiveRules.isSensitive(name), null));
                    }
                }
            }
            return entries;
        }
    }

    /**
     * Lists every leaf entry in the commit tree (files, symlinks and gitlinks), recursively.
     * Indexing and other security-sensitive callers can therefore work without touching the work tree.
     */
    public List<TreeEntry> listAllEntries(Path workspaceDir, String commitSha) throws IOException {
        try (Repository repo = open(workspaceDir);
             RevWalk revWalk = new RevWalk(repo);
             TreeWalk treeWalk = new TreeWalk(repo)) {
            RevCommit commit = revWalk.parseCommit(ObjectId.fromString(commitSha));
            treeWalk.addTree(commit.getTree());
            treeWalk.setRecursive(true);
            List<TreeEntry> entries = new ArrayList<>();
            while (treeWalk.next()) {
                String path = treeWalk.getPathString();
                String name = treeWalk.getNameString();
                FileMode mode = treeWalk.getFileMode(0);
                ObjectId objectId = treeWalk.getObjectId(0);
                if (FileMode.GITLINK.equals(mode)) {
                    entries.add(new TreeEntry(path, name, "SUBMODULE", null, objectId.getName(),
                            SensitiveRules.isSensitive(name), null));
                } else if (FileMode.SYMLINK.equals(mode)) {
                    entries.add(new TreeEntry(path, name, "SYMLINK", blobSize(repo, objectId),
                            objectId.getName(), SensitiveRules.isSensitive(name), null));
                } else {
                    entries.add(new TreeEntry(path, name, "FILE", blobSize(repo, objectId),
                            objectId.getName(), SensitiveRules.isSensitive(name), null));
                }
            }
            return entries;
        }
    }

    /**
     * Finds one exact entry in the commit tree. Returns null when the path does not exist.
     * The returned entry is never resolved through the filesystem, so symlinks are not followed.
     */
    public TreeEntry findEntry(Path workspaceDir, String commitSha, String normalizedPath) throws IOException {
        try (Repository repo = open(workspaceDir); RevWalk revWalk = new RevWalk(repo)) {
            RevCommit commit = revWalk.parseCommit(ObjectId.fromString(commitSha));
            try (TreeWalk treeWalk = TreeWalk.forPath(repo, normalizedPath, commit.getTree())) {
                if (treeWalk == null) {
                    return null;
                }
                FileMode mode = treeWalk.getFileMode(0);
                ObjectId objectId = treeWalk.getObjectId(0);
                String name = treeWalk.getNameString();
                if (treeWalk.isSubtree()) {
                    return new TreeEntry(normalizedPath, name, "DIR", null, null,
                            SensitiveRules.isSensitive(name), hasVisibleChildren(repo, objectId));
                }
                if (FileMode.GITLINK.equals(mode)) {
                    return new TreeEntry(normalizedPath, name, "SUBMODULE", null, objectId.getName(),
                            SensitiveRules.isSensitive(name), null);
                }
                if (FileMode.SYMLINK.equals(mode)) {
                    return new TreeEntry(normalizedPath, name, "SYMLINK", blobSize(repo, objectId),
                            objectId.getName(), SensitiveRules.isSensitive(name), null);
                }
                return new TreeEntry(normalizedPath, name, "FILE", blobSize(repo, objectId),
                        objectId.getName(), SensitiveRules.isSensitive(name), null);
            }
        }
    }

    /**
     * Reads a regular-file blob directly from Git objects. Directories, symlinks and submodules are rejected.
     */
    public byte[] readBlob(Path workspaceDir, String commitSha, String normalizedPath) throws IOException {
        try (Repository repo = open(workspaceDir); RevWalk revWalk = new RevWalk(repo)) {
            RevCommit commit = revWalk.parseCommit(ObjectId.fromString(commitSha));
            try (TreeWalk treeWalk = TreeWalk.forPath(repo, normalizedPath, commit.getTree())) {
                if (treeWalk == null) {
                    throw new BizException(ErrorCode.NOT_FOUND, "文件不存在：" + normalizedPath);
                }
                FileMode mode = treeWalk.getFileMode(0);
                if (treeWalk.isSubtree() || FileMode.GITLINK.equals(mode) || FileMode.SYMLINK.equals(mode)
                        || (!FileMode.REGULAR_FILE.equals(mode) && !FileMode.EXECUTABLE_FILE.equals(mode))) {
                    throw new BizException(ErrorCode.PATH_FORBIDDEN, "路径不是普通文件：" + normalizedPath);
                }
                ObjectId objectId = treeWalk.getObjectId(0);
                return repo.open(objectId, Constants.OBJ_BLOB).getBytes();
            }
        }
    }

    private ObjectId findSubtree(Repository repo, ObjectId treeId, String segment, String fullPath) throws IOException {
        try (TreeWalk treeWalk = new TreeWalk(repo)) {
            treeWalk.addTree(treeId);
            treeWalk.setRecursive(false);
            while (treeWalk.next()) {
                if (treeWalk.getNameString().equals(segment)) {
                    if (!treeWalk.isSubtree()) {
                        throw new BizException(ErrorCode.PATH_FORBIDDEN, "路径不是目录：" + fullPath);
                    }
                    return treeWalk.getObjectId(0);
                }
            }
        }
        throw new BizException(ErrorCode.NOT_FOUND, "路径不存在：" + fullPath);
    }

    private boolean hasVisibleChildren(Repository repo, ObjectId treeId) throws IOException {
        try (TreeWalk treeWalk = new TreeWalk(repo)) {
            treeWalk.addTree(treeId);
            treeWalk.setRecursive(false);
            while (treeWalk.next()) {
                if (!".git".equals(treeWalk.getNameString())) {
                    return true;
                }
            }
        }
        return false;
    }

    private long blobSize(Repository repo, ObjectId blobId) {
        try {
            return repo.open(blobId, Constants.OBJ_BLOB).getSize();
        } catch (IOException e) {
            return 0L;
        }
    }

    private Repository open(Path workspaceDir) throws IOException {
        return new FileRepositoryBuilder()
                .setGitDir(workspaceDir.resolve(".git").toFile())
                .build();
    }
}
