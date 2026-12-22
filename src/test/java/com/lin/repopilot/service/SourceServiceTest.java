package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.SourceView;
import com.lin.repopilot.model.dto.TreeEntry;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SourceServiceTest {

    private SnapshotMapper snapshotMapper;
    private WorkspaceManager workspaceManager;
    private GitTreeInspector gitTreeInspector;
    private SourceService sourceService;

    @BeforeEach
    void setUp() {
        snapshotMapper = mock(SnapshotMapper.class);
        workspaceManager = mock(WorkspaceManager.class);
        gitTreeInspector = mock(GitTreeInspector.class);
        sourceService = new SourceService(snapshotMapper, workspaceManager, gitTreeInspector);
    }

    @Test
    void validatesPathAndLineParametersBeforeReadingAnything() {
        assertCode(ErrorCode.INVALID_PARAMETER,
                () -> sourceService.getSource(1L, null, 1, 2));
        assertCode(ErrorCode.INVALID_PARAMETER,
                () -> sourceService.getSource(1L, "  ", 1, 2));
        assertCode(ErrorCode.INVALID_PARAMETER,
                () -> sourceService.getSource(1L, "src/A.java", 0, 2));
        assertCode(ErrorCode.INVALID_PARAMETER,
                () -> sourceService.getSource(1L, "src/A.java", 5, 4));
        assertCode(ErrorCode.INVALID_PARAMETER,
                () -> sourceService.getSource(1L, "src/A.java", 1, 201));
        assertCode(ErrorCode.PATH_FORBIDDEN,
                () -> sourceService.getSource(1L, "../A.java", 1, 2));
    }

    @Test
    void rejectsSensitiveNamesBeforeLookupOrRead() {
        assertCode(ErrorCode.PATH_FORBIDDEN,
                () -> sourceService.getSource(1L, ".env", 1, 2));
        assertCode(ErrorCode.PATH_FORBIDDEN,
                () -> sourceService.getSource(1L, "config/server.pem", 1, 2));
        assertCode(ErrorCode.PATH_FORBIDDEN,
                () -> sourceService.getSource(1L, "id_rsa_backup", 1, 2));
    }

    @Test
    void returnsRequestedLineSliceFromRegularFile() throws Exception {
        RepositorySnapshot snapshot = snapshot();
        when(snapshotMapper.findById(1L)).thenReturn(snapshot);
        when(workspaceManager.resolveWithinRoot("snapshots/x")).thenReturn(Path.of("workspace/snapshots/x"));
        TreeEntry entry = new TreeEntry("src/A.java", "A.java", "FILE", 42L, "blob", false, null);
        when(gitTreeInspector.findEntry(any(), anyString(), eq("src/A.java"))).thenReturn(entry);
        byte[] bytes = "line1\r\nline2\r\nline3\r\nline4\r\n".getBytes(StandardCharsets.UTF_8);
        when(gitTreeInspector.readBlob(any(), anyString(), eq("src/A.java"))).thenReturn(bytes);

        SourceView view = sourceService.getSource(1L, "src/A.java", 2, 3);
        assertEquals("src/A.java", view.path());
        assertEquals("JAVA", view.language());
        assertEquals(2, view.startLine());
        assertEquals(3, view.endLine());
        assertEquals(4, view.totalLines());
        assertEquals(2, view.lines().size());
        assertEquals(2, view.lines().get(0).line());
        assertEquals("line2", view.lines().get(0).text());
        assertEquals("line3", view.lines().get(1).text());
    }

    @Test
    void rejectsNonFileEntriesAndBinarySource() throws Exception {
        when(snapshotMapper.findById(1L)).thenReturn(snapshot());
        when(workspaceManager.resolveWithinRoot("snapshots/x")).thenReturn(Path.of("workspace/snapshots/x"));
        when(gitTreeInspector.findEntry(any(), anyString(), eq("link"))).thenReturn(
                new TreeEntry("link", "link", "SYMLINK", 3L, "blob", false, null));
        assertCode(ErrorCode.PATH_FORBIDDEN, () -> sourceService.getSource(1L, "link", 1, 1));

        when(gitTreeInspector.findEntry(any(), anyString(), eq("bin.dat"))).thenReturn(
                new TreeEntry("bin.dat", "bin.dat", "FILE", 3L, "blob", false, null));
        when(gitTreeInspector.readBlob(any(), anyString(), eq("bin.dat")))
                .thenReturn(new byte[]{'a', 0, 'b'});
        assertCode(ErrorCode.INVALID_PARAMETER, () -> sourceService.getSource(1L, "bin.dat", 1, 1));

        when(gitTreeInspector.findEntry(any(), anyString(), eq("bad.txt"))).thenReturn(
                new TreeEntry("bad.txt", "bad.txt", "FILE", 2L, "blob", false, null));
        when(gitTreeInspector.readBlob(any(), anyString(), eq("bad.txt")))
                .thenReturn(new byte[]{(byte) 0xC3, (byte) 0x28});
        assertCode(ErrorCode.INVALID_PARAMETER, () -> sourceService.getSource(1L, "bad.txt", 1, 1));
    }

    @Test
    void emptyFileIsHandledWithoutBypassingLineLimit() throws Exception {
        when(snapshotMapper.findById(1L)).thenReturn(snapshot());
        when(workspaceManager.resolveWithinRoot("snapshots/x")).thenReturn(Path.of("workspace/snapshots/x"));
        when(gitTreeInspector.findEntry(any(), anyString(), eq("empty.txt"))).thenReturn(
                new TreeEntry("empty.txt", "empty.txt", "FILE", 0L, "blob", false, null));
        when(gitTreeInspector.readBlob(any(), anyString(), eq("empty.txt"))).thenReturn(new byte[0]);

        SourceView view = sourceService.getSource(1L, "empty.txt", null, null);
        assertEquals(0, view.totalLines());
        assertEquals(0, view.lines().size());
        assertCode(ErrorCode.INVALID_PARAMETER, () -> sourceService.getSource(1L, "empty.txt", 2, null));
    }

    private static RepositorySnapshot snapshot() {
        RepositorySnapshot snapshot = new RepositorySnapshot();
        snapshot.setId(1L);
        snapshot.setRepositoryId(1L);
        snapshot.setCommitSha("0123456789012345678901234567890123456789");
        snapshot.setWorkspacePath("snapshots/x");
        return snapshot;
    }

    private static void assertCode(ErrorCode expected, org.junit.jupiter.api.function.Executable executable) {
        BizException error = assertThrows(BizException.class, executable);
        assertEquals(expected, error.errorCode());
    }
}
