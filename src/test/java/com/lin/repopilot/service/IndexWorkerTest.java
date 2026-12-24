package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.javaparser.ParserConfiguration;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.TreeEntry;
import com.lin.repopilot.model.entity.IndexJob;
import com.lin.repopilot.model.entity.IndexedFile;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class IndexWorkerTest {

    private static final String COMMIT = "0123456789012345678901234567890123456789";

    private SnapshotMapper snapshotMapper;
    private IndexJobMapper indexJobMapper;
    private WorkspaceManager workspaceManager;
    private GitTreeInspector gitTreeInspector;
    private IndexPersistenceService persistenceService;
    private IndexWorker worker;
    private AppProperties properties;

    @BeforeEach
    void setUp() {
        properties = new AppProperties();
        properties.getIndex().setMinFreeMb(0);
        snapshotMapper = mock(SnapshotMapper.class);
        indexJobMapper = mock(IndexJobMapper.class);
        workspaceManager = mock(WorkspaceManager.class);
        gitTreeInspector = mock(GitTreeInspector.class);
        persistenceService = mock(IndexPersistenceService.class);
        JavaCodeAnalyzer analyzer = new JavaCodeAnalyzer(ParserConfiguration.LanguageLevel.JAVA_21);
        SecretScanner secretScanner = new SecretScanner(properties);
        worker = new IndexWorker(properties, snapshotMapper, indexJobMapper, workspaceManager,
                gitTreeInspector, analyzer, persistenceService, secretScanner);
    }

    @Test
    void readsOnlyNonSensitiveJavaFilesAndPersistsHonestCounts() throws Exception {
        IndexJob job = new IndexJob();
        job.setId(9L);
        job.setSnapshotId(4L);
        job.setStatus("PENDING");
        when(indexJobMapper.findById(9L)).thenReturn(job);
        RepositorySnapshot snapshot = new RepositorySnapshot();
        snapshot.setId(4L);
        snapshot.setCommitSha(COMMIT);
        snapshot.setWorkspacePath("snapshots/x");
        when(snapshotMapper.findById(4L)).thenReturn(snapshot);
        when(workspaceManager.resolveWithinRoot("snapshots/x")).thenReturn(Path.of("workspace/snapshots/x"));
        when(indexJobMapper.markIndexing(eq(9L), any(LocalDateTime.class), anyInt())).thenReturn(1);

        List<TreeEntry> entries = List.of(
                new TreeEntry(".env", ".env", "FILE", 10L, "b1", true, null),
                new TreeEntry("README.md", "README.md", "FILE", 20L, "b2", false, null),
                new TreeEntry("link", "link", "SYMLINK", 5L, "b3", false, null),
                new TreeEntry("src/main/java/com/demo/App.java", "App.java", "FILE", 60L, "b4", false, null),
                new TreeEntry("src/main/java/com/demo/Broken.java", "Broken.java", "FILE", 12L, "b5", false, null));
        when(gitTreeInspector.listAllEntries(any(), eq(COMMIT))).thenReturn(entries);

        String app = "package com.demo;\npublic class App {\n  public void run() { helper(); }\n}\n";
        String broken = "package com.demo;\npublic class Broken {\n  void x( {\n}\n";
        when(gitTreeInspector.readBlob(any(), eq(COMMIT), eq("src/main/java/com/demo/App.java")))
                .thenReturn(app.getBytes(StandardCharsets.UTF_8));
        when(gitTreeInspector.readBlob(any(), eq(COMMIT), eq("src/main/java/com/demo/Broken.java")))
                .thenReturn(broken.getBytes(StandardCharsets.UTF_8));

        worker.runJob(9L);

        // Sensitive, non-Java and symlink entries are never read from Git blobs.
        verify(gitTreeInspector, never()).readBlob(any(), anyString(), eq(".env"));
        verify(gitTreeInspector, never()).readBlob(any(), anyString(), eq("README.md"));
        verify(gitTreeInspector, never()).readBlob(any(), anyString(), eq("link"));
        verify(gitTreeInspector).readBlob(any(), eq(COMMIT), eq("src/main/java/com/demo/App.java"));

        ArgumentCaptor<List<IndexedFile>> filesCaptor = ArgumentCaptor.forClass(List.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<JavaCodeAnalyzer.SymbolDraft>> symbolsCaptor = ArgumentCaptor.forClass(List.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<JavaCodeAnalyzer.CallDraft>> callsCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<SecretScanner.ScanResult> scanCaptor = ArgumentCaptor.forClass(SecretScanner.ScanResult.class);
        verify(persistenceService).switchIndex(eq(9L), eq(4L), filesCaptor.capture(), symbolsCaptor.capture(),
                callsCaptor.capture(), eq(1), eq(1), eq(2), eq(1), anyInt(), anyInt(), anyLong(),
                any(LocalDateTime.class), scanCaptor.capture());

        Map<String, IndexedFile> files = filesCaptor.getValue().stream()
                .collect(Collectors.toMap(IndexedFile::getPath, Function.identity()));
        IndexedFile env = files.get(".env");
        assertEquals("SKIPPED_SENSITIVE", env.getParseStatus());
        assertNull(env.getLanguage());
        assertNull(env.getLineCount());

        IndexedFile readme = files.get("README.md");
        assertEquals("SKIPPED", readme.getParseStatus());
        assertEquals("MARKDOWN", readme.getLanguage());
        assertNull(readme.getLineCount());

        IndexedFile link = files.get("link");
        assertEquals("SKIPPED", link.getParseStatus());
        assertNull(link.getLanguage());

        IndexedFile appFile = files.get("src/main/java/com/demo/App.java");
        assertEquals("PARSED", appFile.getParseStatus());
        assertEquals("JAVA", appFile.getLanguage());
        assertEquals(4, appFile.getLineCount());

        IndexedFile brokenFile = files.get("src/main/java/com/demo/Broken.java");
        assertEquals("PARSE_FAILED", brokenFile.getParseStatus());
        assertNotNull(brokenFile.getParseError());
        assertTrue(brokenFile.getParseError().contains("line"));

        // helper() is attributed to run() and honestly left UNRESOLVED; the broken file adds no calls.
        assertEquals(1, callsCaptor.getValue().size());
        assertEquals("helper", callsCaptor.getValue().get(0).calleeName());
        assertNull(callsCaptor.getValue().get(0).targetSymbolIndex());
        assertEquals(1, symbolsCaptor.getValue().stream().filter(s -> "METHOD".equals(s.kind())).count());

        // Secret scan sees only the two non-sensitive Java files; .env stays unread.
        SecretScanner.ScanResult scanResult = scanCaptor.getValue();
        assertEquals(2, scanResult.filesScanned());
        assertEquals(1, scanResult.filesSkippedSensitive());
        assertTrue(scanResult.findings().isEmpty());
    }

    @Test
    void scansNonSensitiveConfigAndJavaButNeverSensitiveFiles() throws Exception {
        IndexJob job = new IndexJob();
        job.setId(11L);
        job.setSnapshotId(5L);
        job.setStatus("PENDING");
        when(indexJobMapper.findById(11L)).thenReturn(job);
        RepositorySnapshot snapshot = new RepositorySnapshot();
        snapshot.setId(5L);
        snapshot.setCommitSha(COMMIT);
        snapshot.setWorkspacePath("snapshots/y");
        when(snapshotMapper.findById(5L)).thenReturn(snapshot);
        when(workspaceManager.resolveWithinRoot("snapshots/y")).thenReturn(Path.of("workspace/snapshots/y"));
        when(indexJobMapper.markIndexing(eq(11L), any(LocalDateTime.class), anyInt())).thenReturn(1);
        List<TreeEntry> entries = List.of(
                new TreeEntry(".env", ".env", "FILE", 40L, "b1", true, null),
                new TreeEntry("config/application.yml", "application.yml", "FILE", 60L, "b2", false, null),
                new TreeEntry("application.properties", "application.properties", "FILE", 80L, "b3",
                        false, null),
                new TreeEntry("README.md", "README.md", "FILE", 20L, "b4", false, null),
                new TreeEntry("src/main/java/com/demo/App.java", "App.java", "FILE", 120L, "b5",
                        false, null));
        when(gitTreeInspector.listAllEntries(any(), eq(COMMIT))).thenReturn(entries);
        String app = "package com.demo;\npublic class App {\n  String k = \"sk-abcdefghijklmnopqrstuvwx1234\";\n}\n";
        when(gitTreeInspector.readBlob(any(), eq(COMMIT), eq("src/main/java/com/demo/App.java")))
                .thenReturn(app.getBytes(StandardCharsets.UTF_8));
        when(gitTreeInspector.readBlob(any(), eq(COMMIT), eq("application.properties")))
                .thenReturn("db.password=FakeDbPass123\napi.key=${API_KEY}\n".getBytes(StandardCharsets.UTF_8));
        when(gitTreeInspector.readBlob(any(), eq(COMMIT), eq("config/application.yml")))
                .thenReturn("client-secret: FakeClientSecret123456\n".getBytes(StandardCharsets.UTF_8));

        worker.runJob(11L);

        verify(gitTreeInspector, never()).readBlob(any(), anyString(), eq(".env"));
        verify(gitTreeInspector, never()).readBlob(any(), anyString(), eq("README.md"));
        ArgumentCaptor<SecretScanner.ScanResult> scanCaptor = ArgumentCaptor.forClass(SecretScanner.ScanResult.class);
        verify(persistenceService).switchIndex(eq(11L), eq(5L), any(), any(), any(),
                anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), anyLong(),
                any(LocalDateTime.class), scanCaptor.capture());
        SecretScanner.ScanResult scan = scanCaptor.getValue();
        assertEquals(3, scan.filesScanned());
        assertEquals(1, scan.filesSkippedSensitive());
        assertEquals(3, scan.findings().size());
        assertEquals(List.of("API_KEY", "PASSWORD", "SECRET"),
                scan.findings().stream().map(SecretScanner.Finding::type).sorted().toList());
        assertTrue(scan.findings().stream().anyMatch(f -> f.path().equals("application.properties")
                && f.line() == 1 && f.maskedSnippet().equals("Fa***23")));
        assertTrue(scan.findings().stream().anyMatch(f -> f.path().equals("config/application.yml")
                && f.line() == 1 && f.maskedSnippet().equals("Fa***56")));
        assertTrue(scan.findings().stream().noneMatch(f -> f.path().equals(".env")));
    }

    @Test
    void exitsQuietlyWhenJobWasAlreadyPickedUp() throws Exception {
        IndexJob job = new IndexJob();
        job.setId(9L);
        job.setSnapshotId(4L);
        job.setStatus("PENDING");
        when(indexJobMapper.findById(9L)).thenReturn(job);
        RepositorySnapshot snapshot = new RepositorySnapshot();
        snapshot.setId(4L);
        snapshot.setCommitSha(COMMIT);
        snapshot.setWorkspacePath("snapshots/x");
        when(snapshotMapper.findById(4L)).thenReturn(snapshot);
        when(workspaceManager.resolveWithinRoot("snapshots/x")).thenReturn(Path.of("workspace/snapshots/x"));
        when(gitTreeInspector.listAllEntries(any(), eq(COMMIT))).thenReturn(List.of());
        when(indexJobMapper.markIndexing(eq(9L), any(LocalDateTime.class), anyInt())).thenReturn(0);

        worker.runJob(9L);

        verify(persistenceService, never()).switchIndex(anyLong(), anyLong(), any(), any(), any(),
                anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), anyLong(), any(), any());
    }
}
