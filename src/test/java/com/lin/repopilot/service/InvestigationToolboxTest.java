package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.model.dto.CallEdgeView;
import com.lin.repopilot.model.dto.CodeContentHit;
import com.lin.repopilot.model.dto.CodeContentSearchView;
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.model.dto.SourceView;
import com.lin.repopilot.model.dto.SymbolDefinitionView;
import com.lin.repopilot.model.dto.TreeEntry;
import com.lin.repopilot.model.dto.TreeView;
import com.lin.repopilot.model.entity.IndexJob;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class InvestigationToolboxTest {

    private IndexJobService indexJobService;
    private SourceService sourceService;
    private FileTreeService fileTreeService;
    private InvestigationToolbox toolbox;

    @BeforeEach
    void setUp() {
        indexJobService = mock(IndexJobService.class);
        sourceService = mock(SourceService.class);
        fileTreeService = mock(FileTreeService.class);
        toolbox = new InvestigationToolbox(indexJobService, sourceService, fileTreeService, new ObjectMapper());
    }

    @Test
    void exposesSevenWhitelistedTools() {
        List<String> names = toolbox.specifications().stream().map(s -> s.name()).toList();
        assertEquals(List.of("find_symbol_definitions", "search_keyword", "search_code_content",
                "get_callers", "get_callees", "get_source", "list_files"), names);
    }

    @Test
    void rejectsUnknownToolAndMalformedArguments() {
        InvestigationToolbox.ToolCallException unknown = assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("write_file", "{}"));
        assertEquals("UNKNOWN_TOOL", unknown.code());

        InvestigationToolbox.ToolCallException badJson = assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("search_keyword", "not json"));
        assertEquals("INVALID_PARAMETER", badJson.code());

        InvestigationToolbox.ToolCallException arrayArgs = assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("search_keyword", "[]"));
        assertEquals("INVALID_PARAMETER", arrayArgs.code());

        InvestigationToolbox.ToolCallException extraArg = assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("search_keyword", "{\"q\":\"a\",\"snapshotId\":6}"));
        assertEquals("INVALID_PARAMETER", extraArg.code());

        InvestigationToolbox.ToolCallException missing = assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("get_source", "{}"));
        assertEquals("INVALID_PARAMETER", missing.code());
    }

    @Test
    void fillsDefaultsAndCanonicalizesFingerprint() {
        InvestigationToolbox.ParsedToolCall minimal = toolbox.parse("find_symbol_definitions", "{\"name\":\" A \"}");
        InvestigationToolbox.ParsedToolCall explicit = toolbox.parse("find_symbol_definitions",
                "{\"name\":\"A\",\"exact\":false,\"page\":1,\"size\":10}");
        InvestigationToolbox.ParsedToolCall different = toolbox.parse("find_symbol_definitions",
                "{\"name\":\"A\",\"page\":2}");
        assertEquals(minimal.fingerprint(), explicit.fingerprint());
        assertNotEquals(minimal.fingerprint(), different.fingerprint());
        assertEquals("A", minimal.args().get("name"));
        assertEquals(false, minimal.args().get("exact"));
        assertEquals(1, minimal.args().get("page"));
        assertEquals(10, minimal.args().get("size"));

        InvestigationToolbox.ParsedToolCall source = toolbox.parse("get_source",
                "{\"path\":\"src/A.java\",\"startLine\":11}");
        assertEquals(11, source.args().get("startLine"));
        assertEquals(70, source.args().get("endLine"));
    }

    @Test
    void validatesToolArguments() {
        assertEquals("INVALID_PARAMETER", assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("find_symbol_definitions", "{\"name\":\"A\",\"size\":31}")).code());
        assertEquals("INVALID_PARAMETER", assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("find_symbol_definitions", "{\"name\":\"A\",\"kind\":\"BAD\"}")).code());
        assertEquals("INVALID_PARAMETER", assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("get_callers", "{\"symbolId\":\"1\"}")).code());
        assertEquals("INVALID_PARAMETER", assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("get_callers", "{\"symbolId\":0}")).code());
        assertEquals("INVALID_PARAMETER", assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("get_callees", "{\"symbolId\":-5}")).code());
        assertEquals("INVALID_PARAMETER", assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("get_source", "{\"path\":\"a.java\",\"startLine\":1,\"endLine\":201}")).code());
        assertEquals("INVALID_PARAMETER", assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("get_source", "{\"path\":\"a.java\",\"startLine\":5,\"endLine\":4}")).code());
        assertEquals("PATH_FORBIDDEN", assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("get_source", "{\"path\":\"../secret.txt\"}")).code());
        assertEquals("PATH_FORBIDDEN", assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("list_files", "{\"path\":\"/etc\"}")).code());

        assertEquals("INVALID_PARAMETER", assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("search_code_content", "{}")).code());
        assertEquals("INVALID_PARAMETER", assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("search_code_content", "{\"keyword\":\"   \"}")).code());
        assertEquals("INVALID_PARAMETER", assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("search_code_content", "{\"keyword\":\"" + "a".repeat(201) + "\"}")).code());
        assertEquals("INVALID_PARAMETER", assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("search_code_content", "{\"keyword\":\"x\",\"size\":31}")).code());
        assertEquals("INVALID_PARAMETER", assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("search_code_content", "{\"keyword\":\"x\",\"page\":0}")).code());
        assertEquals("INVALID_PARAMETER", assertThrows(InvestigationToolbox.ToolCallException.class,
                () -> toolbox.parse("search_code_content", "{\"keyword\":\"x\",\"path\":\"a.java\"}")).code());
    }

    @Test
    void missingIndexReturnsStructuredErrorInsteadOfThrowing() {
        when(indexJobService.requireLatestSuccessJob(6L))
                .thenThrow(new BizException(ErrorCode.INDEX_NOT_READY, "快照尚未建立可用索引，请先建立索引"));
        InvestigationToolbox.ParsedToolCall call = toolbox.parse("search_keyword", "{\"q\":\"foo\"}");
        InvestigationToolbox.ToolResult result = toolbox.execute(6L, call);
        assertEquals("ERROR", result.resultStatus());
        assertTrue(result.resultText().contains("\"INDEX_NOT_READY\""));
        assertTrue(result.evidenceRefs().isEmpty());
    }

    @Test
    void findDefinitionsReturnsSymbolsAndEvidenceRefs() {
        stubReadyIndex(6L);
        SymbolDefinitionView symbol = new SymbolDefinitionView(200L, 3L, 40L,
                "src/main/java/A.java", 198L, "METHOD", "foo", "com.A.foo", "foo()",
                "com.A.foo()", "public", 10, 20);
        when(indexJobService.getDefinitions(6L, "foo", true, "METHOD", 1, 10))
                .thenReturn(PageView.of(List.of(symbol), 1, 1, 10));
        InvestigationToolbox.ToolResult result = toolbox.execute(6L,
                toolbox.parse("find_symbol_definitions", "{\"name\":\"foo\",\"exact\":true,\"kind\":\"METHOD\"}"));
        assertEquals("OK", result.resultStatus());
        assertTrue(result.resultText().contains("com.A.foo"));
        assertEquals(1, result.evidenceRefs().size());
        assertEquals("src/main/java/A.java", result.evidenceRefs().get(0).file());
        assertEquals(10, result.evidenceRefs().get(0).startLine());
        assertEquals(20, result.evidenceRefs().get(0).endLine());
    }

    @Test
    void calleesResultAnnotatesUnresolvedAndPassesResolutionStatus() {
        stubReadyIndex(6L);
        CallEdgeView edge = new CallEdgeView();
        edge.setId(1L);
        edge.setCallerSymbolId(200L);
        edge.setCallerKind("METHOD");
        edge.setCallerName("foo");
        edge.setCallerFilePath("src/A.java");
        edge.setCallerStartLine(10);
        edge.setCalleeName("toLowerCase");
        edge.setCallFilePath("src/A.java");
        edge.setCallLine(14);
        edge.setResolutionStatus("UNRESOLVED");
        when(indexJobService.getCallees(6L, 200L, 1, 10)).thenReturn(PageView.of(List.of(edge), 1, 1, 10));
        InvestigationToolbox.ToolResult result = toolbox.execute(6L,
                toolbox.parse("get_callees", "{\"symbolId\":200}"));
        assertEquals("OK", result.resultStatus());
        assertTrue(result.resultText().contains("\"resolutionStatus\":\"UNRESOLVED\""));
        assertTrue(result.resultText().contains("不能视为确定调用关系"));
        assertEquals(1, result.evidenceRefs().size());
        assertEquals("UNRESOLVED", result.evidenceRefs().get(0).resolutionStatus());
        assertEquals("toLowerCase", result.evidenceRefs().get(0).calleeName());
        assertEquals(14, result.evidenceRefs().get(0).startLine());
    }

    @Test
    void searchCodeContentParsesKeywordAndReturnsHitsWithEvidenceRefs() {
        stubReadyIndex(6L);
        CodeContentSearchView view = new CodeContentSearchView("not_found", 3L,
                List.of(new CodeContentHit("src/A.java", 2, "throw new BizException(ErrorCode.NOT_FOUND)",
                        1, 5, List.of(new com.lin.repopilot.model.dto.SourceLineView(1, "class A {"),
                        new com.lin.repopilot.model.dto.SourceLineView(2, "throw new BizException(ErrorCode.NOT_FOUND)")))),
                1, 1, 10, 1, 1, false, 200, 1, 0);
        when(sourceService.searchJavaContent(6L, 3L, "not_found", 1, 5)).thenReturn(view);
        InvestigationToolbox.ParsedToolCall parsed = toolbox.parse("search_code_content",
                "{\"keyword\":\" not_found \"}");
        assertEquals("not_found", parsed.args().get("keyword"));
        assertEquals(1, parsed.args().get("page"));
        assertEquals(5, parsed.args().get("size"));
        InvestigationToolbox.ToolResult result = toolbox.execute(6L, parsed);
        assertEquals("OK", result.resultStatus());
        assertTrue(result.resultText().contains("\"path\":\"src/A.java\""));
        assertTrue(result.resultText().contains("\"line\":2"));
        assertTrue(result.resultText().contains("\"contextStart\":1"));
        assertTrue(result.resultText().contains("\"contextEnd\":5"));
        assertTrue(result.resultText().contains("\"truncated\":false"));
        assertEquals(1, result.evidenceRefs().size());
        assertEquals("src/A.java", result.evidenceRefs().get(0).file());
        assertEquals(1, result.evidenceRefs().get(0).startLine());
        assertEquals(5, result.evidenceRefs().get(0).endLine());
    }

    @Test
    void searchCodeContentBizErrorIsStructured() {
        stubReadyIndex(6L);
        when(sourceService.searchJavaContent(6L, 3L, "x", 1, 5))
                .thenThrow(new BizException(ErrorCode.INVALID_PARAMETER, "参数 keyword 不能为空"));
        InvestigationToolbox.ToolResult result = toolbox.execute(6L,
                toolbox.parse("search_code_content", "{\"keyword\":\"x\"}"));
        assertEquals("ERROR", result.resultStatus());
        assertTrue(result.resultText().contains("INVALID_PARAMETER"));
        assertTrue(result.evidenceRefs().isEmpty());
    }

    @Test
    void getSourceUsesServiceAndReturnsLineEvidence() {
        stubReadyIndex(6L);
        SourceView view = new SourceView(6L, "sha", "src/A.java", "JAVA", 1, 2, 100,
                List.of(new com.lin.repopilot.model.dto.SourceLineView(1, "class A {"),
                        new com.lin.repopilot.model.dto.SourceLineView(2, "}")));
        when(sourceService.getSource(6L, "src/A.java", 1, 60)).thenReturn(view);
        InvestigationToolbox.ToolResult result = toolbox.execute(6L,
                toolbox.parse("get_source", "{\"path\":\"src/A.java\"}"));
        assertEquals("OK", result.resultStatus());
        assertEquals("src/A.java", result.evidenceRefs().get(0).file());
        assertEquals(1, result.evidenceRefs().get(0).startLine());
        assertEquals(2, result.evidenceRefs().get(0).endLine());
    }

    @Test
    void sourceAndTreeErrorsAreStructured() {
        stubReadyIndex(6L);
        when(sourceService.getSource(6L, ".env", 1, 60))
                .thenThrow(new BizException(ErrorCode.PATH_FORBIDDEN, "敏感文件不允许读取源码"));
        InvestigationToolbox.ToolResult sourceResult = toolbox.execute(6L,
                toolbox.parse("get_source", "{\"path\":\".env\"}"));
        assertEquals("ERROR", sourceResult.resultStatus());
        assertTrue(sourceResult.resultText().contains("PATH_FORBIDDEN"));

        when(fileTreeService.listTree(6L, "")).thenThrow(new BizException(ErrorCode.INTERNAL_ERROR, "boom"));
        InvestigationToolbox.ToolResult treeResult = toolbox.execute(6L, toolbox.parse("list_files", "{}"));
        assertEquals("ERROR", treeResult.resultStatus());
        assertTrue(treeResult.resultText().contains("INTERNAL_ERROR"));
    }

    @Test
    void listFilesTruncatesAt200Entries() {
        stubReadyIndex(6L);
        List<TreeEntry> entries = new ArrayList<>();
        for (int i = 0; i < 250; i++) {
            entries.add(new TreeEntry("src/f" + i + ".java", "f" + i + ".java", "FILE", 10L, null, false, false));
        }
        when(fileTreeService.listTree(6L, "src")).thenReturn(new TreeView("src", "sha", entries));
        InvestigationToolbox.ToolResult result = toolbox.execute(6L,
                toolbox.parse("list_files", "{\"path\":\"src\"}"));
        assertEquals("OK", result.resultStatus());
        assertTrue(result.resultText().contains("\"truncated\":true"));
        assertTrue(result.resultText().contains("\"returned\":200"));
        assertTrue(result.resultText().contains("\"total\":250"));
        assertTrue(result.evidenceRefs().isEmpty());
    }

    @Test
    void findDefinitionsBizErrorIsConvertedToStructuredError() {
        stubReadyIndex(6L);
        when(indexJobService.getDefinitions(eq(6L), any(), eq(false), eq(null), eq(1), eq(10)))
                .thenThrow(new BizException(ErrorCode.INVALID_PARAMETER, "bad"));
        InvestigationToolbox.ToolResult result = toolbox.execute(6L,
                toolbox.parse("find_symbol_definitions", "{\"name\":\"x\"}"));
        assertEquals("ERROR", result.resultStatus());
        assertTrue(result.resultText().contains("INVALID_PARAMETER"));
    }

    private void stubReadyIndex(Long snapshotId) {
        IndexJob job = new IndexJob();
        job.setId(3L);
        job.setSnapshotId(snapshotId);
        job.setStatus("SUCCESS");
        when(indexJobService.requireLatestSuccessJob(snapshotId)).thenReturn(job);
    }

    @Test
    void unknownToolNameInExecuteReturnsError() {
        assertEquals("ERROR", toolbox.execute(6L, new InvestigationToolbox.ParsedToolCall("x", java.util.Map.of(), "fp"))
                .resultStatus());
    }
}
