package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.CodeContentHit;
import com.lin.repopilot.model.dto.CodeContentSearchView;
import com.lin.repopilot.model.dto.SourceView;
import com.lin.repopilot.model.dto.TreeEntry;
import com.lin.repopilot.model.entity.IndexedFile;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SourceServiceTest {

    private SnapshotMapper snapshotMapper;
    private WorkspaceManager workspaceManager;
    private GitTreeInspector gitTreeInspector;
    private IndexedFileMapper indexedFileMapper;
    private SourceService sourceService;

    @BeforeEach
    void setUp() {
        snapshotMapper = mock(SnapshotMapper.class);
        workspaceManager = mock(WorkspaceManager.class);
        gitTreeInspector = mock(GitTreeInspector.class);
        indexedFileMapper = mock(IndexedFileMapper.class);
        sourceService = new SourceService(snapshotMapper, workspaceManager, gitTreeInspector, indexedFileMapper);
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

    @Test
    void searchJavaContentSkipsSensitiveAndNonJavaAndReturnsCaseInsensitiveLineHits() throws Exception {
        when(snapshotMapper.findById(1L)).thenReturn(snapshot());
        when(workspaceManager.resolveWithinRoot("snapshots/x")).thenReturn(Path.of("workspace/snapshots/x"));
        when(indexedFileMapper.findByIndexJobId(3L)).thenReturn(List.of(
                indexed("config/.env.java", "JAVA", "PARSED"),
                indexed("src/secret.java", "JAVA", "SKIPPED_SENSITIVE"),
                indexed("README.md", "MARKDOWN", "PARSED"),
                indexed("src/A.java", "JAVA", "PARSED"),
                indexed("src/B.java", "JAVA", "PARSED")));

        TreeEntry file = new TreeEntry("x", "x", "FILE", 10L, "blob", false, null);
        when(gitTreeInspector.findEntry(any(), anyString(), eq("src/A.java"))).thenReturn(file);
        when(gitTreeInspector.readBlob(any(), anyString(), eq("src/A.java"))).thenReturn(
                ("class A {\n    void f() {\n        throw new BizException(ErrorCode.NOT_FOUND);\n    }\n}")
                        .getBytes(StandardCharsets.UTF_8));
        when(gitTreeInspector.findEntry(any(), anyString(), eq("src/B.java"))).thenReturn(file);
        when(gitTreeInspector.readBlob(any(), anyString(), eq("src/B.java"))).thenReturn(
                "class B {\n    // not_found 注释\n    int x;\n}".getBytes(StandardCharsets.UTF_8));

        CodeContentSearchView view = sourceService.searchJavaContent(1L, 3L, "not_found", 1, 10);

        assertEquals("not_found", view.keyword());
        assertEquals(3L, view.indexJobId());
        assertEquals(2, view.total());
        assertEquals(2, view.returned());
        assertEquals(2, view.filesScanned());
        assertEquals(2, view.filesSkippedSensitive());
        assertFalse(view.truncated());
        assertEquals("src/A.java", view.hits().get(0).path());
        assertEquals(3, view.hits().get(0).line());
        assertTrue(view.hits().get(0).text().contains("NOT_FOUND"));
        assertEquals(1, view.hits().get(0).contextStart());
        assertEquals(5, view.hits().get(0).contextEnd());
        assertEquals(5, view.hits().get(0).context().size());
        assertEquals(3, view.hits().get(0).context().get(2).line());
        assertTrue(view.hits().get(0).context().get(2).text().contains("NOT_FOUND"));
        assertTrue(view.hits().get(0).context().get(0).text().contains("class A"));
        assertEquals("src/B.java", view.hits().get(1).path());
        assertEquals(2, view.hits().get(1).line());
        assertTrue(view.hits().get(1).text().contains("not_found"));
        assertEquals(1, view.hits().get(1).contextStart());
        assertEquals(4, view.hits().get(1).contextEnd());
        assertEquals(4, view.hits().get(1).context().size());

        verify(gitTreeInspector, never()).findEntry(any(), anyString(), eq("config/.env.java"));
        verify(gitTreeInspector, never()).readBlob(any(), anyString(), eq("config/.env.java"));
        verify(gitTreeInspector, never()).findEntry(any(), anyString(), eq("src/secret.java"));
        verify(gitTreeInspector, never()).readBlob(any(), anyString(), eq("src/secret.java"));
        verify(gitTreeInspector, never()).findEntry(any(), anyString(), eq("README.md"));
        verify(gitTreeInspector, never()).readBlob(any(), anyString(), eq("README.md"));
    }

    @Test
    void searchJavaContentCapsHitsTruncatesLineAndPaginates() throws Exception {
        when(snapshotMapper.findById(1L)).thenReturn(snapshot());
        when(workspaceManager.resolveWithinRoot("snapshots/x")).thenReturn(Path.of("workspace/snapshots/x"));
        when(indexedFileMapper.findByIndexJobId(3L)).thenReturn(List.of(
                indexed("src/Big.java", "JAVA", "PARSED")));
        StringBuilder content = new StringBuilder("needle ").append("b".repeat(300)).append('\n');
        for (int i = 2; i <= 205; i++) {
            content.append("int x = ").append(i).append("; // NEEDLE\n");
        }
        TreeEntry file = new TreeEntry("src/Big.java", "Big.java", "FILE", 1000L, "blob", false, null);
        when(gitTreeInspector.findEntry(any(), anyString(), eq("src/Big.java"))).thenReturn(file);
        when(gitTreeInspector.readBlob(any(), anyString(), eq("src/Big.java")))
                .thenReturn(content.toString().getBytes(StandardCharsets.UTF_8));

        CodeContentSearchView first = sourceService.searchJavaContent(1L, 3L, "needle", 1, 30);

        assertTrue(first.truncated());
        assertEquals(SourceService.MAX_CONTENT_HITS, first.total());
        assertEquals(SourceService.MAX_CONTENT_HITS, first.hitLimit());
        assertEquals(30, first.returned());
        assertEquals(7, first.totalPages());
        assertEquals(1, first.filesScanned());
        assertEquals(1, first.hits().get(0).line());
        assertEquals(SourceService.CONTENT_HIT_MAX_CHARS, first.hits().get(0).text().length());
        assertTrue(first.hits().get(0).text().startsWith("needle "));
        assertEquals(30, first.hits().get(29).line());

        CodeContentSearchView last = sourceService.searchJavaContent(1L, 3L, "needle", 7, 30);
        assertEquals(20, last.returned());
        assertEquals(7, last.page());
        assertEquals(200, last.hits().get(19).line());
        assertTrue(sourceService.searchJavaContent(1L, 3L, "needle", 8, 30).hits().isEmpty());
    }

    @Test
    void searchJavaContentReturnsClippedContextAroundHitsAndClampsToFileBounds() throws Exception {
        when(snapshotMapper.findById(1L)).thenReturn(snapshot());
        when(workspaceManager.resolveWithinRoot("snapshots/x")).thenReturn(Path.of("workspace/snapshots/x"));
        when(indexedFileMapper.findByIndexJobId(3L)).thenReturn(List.of(
                indexed("src/C.java", "JAVA", "PARSED")));
        StringBuilder content = new StringBuilder();
        content.append("// TARGET line1\n");
        content.append("int a = 2;\n");
        content.append("int b = 3;\n");
        content.append("int c = 4;\n");
        content.append("long ").append("x".repeat(300)).append('\n');
        content.append("int target();\n");
        for (int i = 7; i <= 11; i++) {
            content.append("int n").append(i).append(";\n");
        }
        content.append("// end TARGET\n");
        TreeEntry file = new TreeEntry("src/C.java", "C.java", "FILE", 1000L, "blob", false, null);
        when(gitTreeInspector.findEntry(any(), anyString(), eq("src/C.java"))).thenReturn(file);
        when(gitTreeInspector.readBlob(any(), anyString(), eq("src/C.java")))
                .thenReturn(content.toString().getBytes(StandardCharsets.UTF_8));

        CodeContentSearchView view = sourceService.searchJavaContent(1L, 3L, "target", 1, 10);

        assertEquals(3, view.total());
        CodeContentHit first = view.hits().get(0);
        assertEquals(1, first.line());
        assertEquals(1, first.contextStart());
        assertEquals(4, first.contextEnd());
        assertEquals(4, first.context().size());
        CodeContentHit middle = view.hits().get(1);
        assertEquals(6, middle.line());
        assertEquals(3, middle.contextStart());
        assertEquals(9, middle.contextEnd());
        assertEquals(7, middle.context().size());
        assertEquals(SourceService.CONTENT_HIT_MAX_CHARS,
                middle.context().get(2).text().length());
        assertTrue(middle.context().get(2).text().startsWith("long "));
        assertEquals(5, middle.context().get(2).line());
        assertEquals(6, middle.context().get(3).line());
        assertTrue(middle.context().get(3).text().contains("target"));
        CodeContentHit last = view.hits().get(2);
        assertEquals(12, last.line());
        assertEquals(9, last.contextStart());
        assertEquals(12, last.contextEnd());
        assertEquals(4, last.context().size());
        assertEquals(12, last.context().get(3).line());
    }

    private static IndexedFile indexed(String path, String language, String parseStatus) {
        IndexedFile file = new IndexedFile();
        file.setPath(path);
        file.setLanguage(language);
        file.setParseStatus(parseStatus);
        return file;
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
