package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.TreeEntry;
import com.lin.repopilot.model.entity.IndexJob;
import com.lin.repopilot.model.entity.IndexedFile;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Tool-level tests for search_code_content: sensitive skip, hit line numbers, truncation. */
class SearchCodeContentToolTest {

    private SnapshotMapper snapshotMapper;
    private WorkspaceManager workspaceManager;
    private GitTreeInspector gitTreeInspector;
    private IndexedFileMapper indexedFileMapper;
    private IndexJobService indexJobService;
    private InvestigationToolbox toolbox;

    @BeforeEach
    void setUp() {
        snapshotMapper = mock(SnapshotMapper.class);
        workspaceManager = mock(WorkspaceManager.class);
        gitTreeInspector = mock(GitTreeInspector.class);
        indexedFileMapper = mock(IndexedFileMapper.class);
        indexJobService = mock(IndexJobService.class);
        SourceService sourceService = new SourceService(snapshotMapper, workspaceManager,
                gitTreeInspector, indexedFileMapper);
        toolbox = new InvestigationToolbox(indexJobService, sourceService,
                mock(FileTreeService.class), new ObjectMapper());

        RepositorySnapshot snapshot = new RepositorySnapshot();
        snapshot.setId(6L);
        snapshot.setRepositoryId(1L);
        snapshot.setCommitSha("0123456789012345678901234567890123456789");
        snapshot.setWorkspacePath("snapshots/x");
        when(snapshotMapper.findById(6L)).thenReturn(snapshot);
        when(workspaceManager.resolveWithinRoot("snapshots/x")).thenReturn(Path.of("workspace/snapshots/x"));
        IndexJob job = new IndexJob();
        job.setId(3L);
        job.setSnapshotId(6L);
        job.setStatus("SUCCESS");
        when(indexJobService.requireLatestSuccessJob(6L)).thenReturn(job);
    }

    @Test
    void searchCodeContentSkipsSensitiveAndNonJavaAndReturnsLineHits() throws Exception {
        when(indexedFileMapper.findByIndexJobId(3L)).thenReturn(List.of(
                indexed("config/.env.java", "JAVA", "PARSED"),
                indexed("src/secret.java", "JAVA", "SKIPPED_SENSITIVE"),
                indexed("README.md", "MARKDOWN", "PARSED"),
                indexed("src/A.java", "JAVA", "PARSED")));
        TreeEntry entry = new TreeEntry("x", "x", "FILE", 10L, "blob", false, null);
        when(gitTreeInspector.findEntry(any(), anyString(), eq("src/A.java"))).thenReturn(entry);
        when(gitTreeInspector.readBlob(any(), anyString(), eq("src/A.java"))).thenReturn(
                ("class A {\n    void f() {\n        throw new BizException(ErrorCode.NOT_FOUND);\n    }\n}")
                        .getBytes(StandardCharsets.UTF_8));

        InvestigationToolbox.ToolResult result = toolbox.execute(6L,
                toolbox.parse("search_code_content", "{\"keyword\":\"not_found\"}"));

        assertEquals("OK", result.resultStatus());
        JsonNode root = new ObjectMapper().readTree(result.resultText());
        assertEquals("not_found", root.get("keyword").asText());
        assertEquals(1, root.get("total").asInt());
        assertFalse(root.get("truncated").asBoolean());
        assertEquals(2, root.get("filesSkippedSensitive").asInt());
        assertEquals("src/A.java", root.get("hits").get(0).get("path").asText());
        assertEquals(3, root.get("hits").get(0).get("line").asInt());
        assertTrue(root.get("hits").get(0).get("text").asText().contains("NOT_FOUND"));
        assertEquals(1, root.get("hits").get(0).get("contextStart").asInt());
        assertEquals(5, root.get("hits").get(0).get("contextEnd").asInt());
        assertEquals(5, root.get("hits").get(0).get("context").size());
        assertEquals(3, root.get("hits").get(0).get("context").get(2).get("line").asInt());
        assertTrue(root.get("hits").get(0).get("context").get(2).get("text").asText().contains("NOT_FOUND"));
        assertFalse(result.resultText().contains(".env.java"));
        assertFalse(result.resultText().contains("secret.java"));
        assertFalse(result.resultText().contains("README.md"));
        assertEquals(1, result.evidenceRefs().size());
        assertEquals("src/A.java", result.evidenceRefs().get(0).file());
        assertEquals(1, result.evidenceRefs().get(0).startLine());
        assertEquals(5, result.evidenceRefs().get(0).endLine());
        verify(gitTreeInspector, never()).readBlob(any(), anyString(), eq("config/.env.java"));
        verify(gitTreeInspector, never()).readBlob(any(), anyString(), eq("src/secret.java"));
        verify(gitTreeInspector, never()).readBlob(any(), anyString(), eq("README.md"));
    }

    @Test
    void searchCodeContentMarksTruncationAndClipsHitLineText() throws Exception {
        when(indexedFileMapper.findByIndexJobId(3L)).thenReturn(List.of(
                indexed("src/Big.java", "JAVA", "PARSED")));
        StringBuilder content = new StringBuilder("needle ").append("b".repeat(300)).append('\n');
        for (int i = 2; i <= 205; i++) {
            content.append("int x = ").append(i).append("; // NEEDLE\n");
        }
        TreeEntry entry = new TreeEntry("src/Big.java", "Big.java", "FILE", 1000L, "blob", false, null);
        when(gitTreeInspector.findEntry(any(), anyString(), eq("src/Big.java"))).thenReturn(entry);
        when(gitTreeInspector.readBlob(any(), anyString(), eq("src/Big.java")))
                .thenReturn(content.toString().getBytes(StandardCharsets.UTF_8));

        InvestigationToolbox.ToolResult result = toolbox.execute(6L,
                toolbox.parse("search_code_content", "{\"keyword\":\"needle\"}"));

        assertEquals("OK", result.resultStatus());
        JsonNode root = new ObjectMapper().readTree(result.resultText());
        assertTrue(root.get("truncated").asBoolean());
        assertEquals(SourceService.MAX_CONTENT_HITS, root.get("total").asInt());
        assertEquals(SourceService.MAX_CONTENT_HITS, root.get("hitLimit").asInt());
        assertEquals(5, root.get("returned").asInt());
        assertEquals(40, root.get("totalPages").asInt());
        assertEquals(1, root.get("hits").get(0).get("line").asInt());
        assertEquals(SourceService.CONTENT_HIT_MAX_CHARS, root.get("hits").get(0).get("text").asText().length());
        assertEquals(5, result.evidenceRefs().size());
    }

    private static IndexedFile indexed(String path, String language, String parseStatus) {
        IndexedFile file = new IndexedFile();
        file.setPath(path);
        file.setLanguage(language);
        file.setParseStatus(parseStatus);
        return file;
    }
}
