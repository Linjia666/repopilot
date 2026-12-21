package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceManagerTest {

    @TempDir
    Path tempDir;

    private WorkspaceManager manager() {
        AppProperties properties = new AppProperties();
        properties.getWorkspace().setRoot(tempDir.resolve("workspace").toString());
        return new WorkspaceManager(properties);
    }

    @Test
    void resolvesSnapshotPathInsideRoot() {
        WorkspaceManager manager = manager();
        String rel = manager.newSnapshotRelativePath();
        assertTrue(rel.startsWith("snapshots/"));
        Path resolved = manager.resolveWithinRoot(rel);
        assertEquals(manager.root().resolve(rel).normalize(), resolved);
    }

    @Test
    void deletesWorkspaceContainingReadOnlyFiles() throws Exception {
        WorkspaceManager manager = manager();
        String rel = manager.newSnapshotRelativePath();
        Path dir = manager.resolveWithinRoot(rel);
        Files.createDirectories(dir.resolve(".git/objects/pack"));
        Path readOnlyFile = dir.resolve(".git/objects/pack/test.pack");
        Files.writeString(readOnlyFile, "readonly");
        readOnlyFile.toFile().setReadOnly();

        assertTrue(manager.deleteWorkspaceQuietly(rel));
        assertTrue(Files.notExists(dir), "snapshot workspace should be fully removed");
    }

    @Test
    void rejectsTraversalAndOutOfRootPaths() {
        WorkspaceManager manager = manager();
        String[] bad = {
                null, "", " ", "/etc", "\\windows", "snapshots/../secret", "../outside",
                "snapshots", "snapshots/", "other/abc", "snapshots/abc/../../x", "snapshots\\abc",
                "C:/temp/x", "snapshots/./x", "snapshots//x"
        };
        for (String rel : bad) {
            BizException ex = assertThrows(BizException.class, () -> manager.resolveWithinRoot(rel), "path=" + rel);
            assertEquals(ErrorCode.PATH_FORBIDDEN, ex.errorCode(), "path=" + rel);
        }
    }
}
