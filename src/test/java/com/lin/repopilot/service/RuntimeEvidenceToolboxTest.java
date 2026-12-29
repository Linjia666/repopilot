package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.agent.tool.ToolSpecification;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RuntimeEvidenceToolboxTest {

    private RuntimeEvidenceService runtimeService;
    private InvestigationToolbox toolbox;

    @BeforeEach
    void setUp() {
        runtimeService = mock(RuntimeEvidenceService.class);
        toolbox = new InvestigationToolbox(mock(IndexJobService.class), mock(SourceService.class),
                mock(FileTreeService.class), new ObjectMapper(), runtimeService);
    }

    @Test
    void exposesNineReadOnlyToolsWhenRuntimeEnabled() {
        List<String> names = toolbox.specifications().stream().map(ToolSpecification::name).toList();
        assertEquals(9, names.size());
        assertTrue(names.contains(InvestigationToolbox.QUERY_LOGS_BY_TRACE));
        assertTrue(names.contains(InvestigationToolbox.QUERY_BUSINESS_RECORD));
        assertFalse(names.contains("execute_sql"));
    }

    @Test
    void parseRejectsUnknownKeysAndNonWhitelistedRecordTypes() {
        assertEquals("INVALID_PARAMETER",
                assertThrows(InvestigationToolbox.ToolCallException.class,
                        () -> toolbox.parse(InvestigationToolbox.QUERY_LOGS_BY_TRACE,
                                "{\"traceId\":\"t-1\",\"sql\":\"DROP TABLE\"}")).code());
        assertEquals("RUNTIME_QUERY_NOT_ALLOWED",
                assertThrows(InvestigationToolbox.ToolCallException.class,
                        () -> toolbox.parse(InvestigationToolbox.QUERY_BUSINESS_RECORD,
                                "{\"recordType\":\"USERS\",\"recordKey\":\"1\"}")).code());
        InvestigationToolbox.ParsedToolCall parsed = toolbox.parse(
                InvestigationToolbox.QUERY_LOGS_BY_TRACE, "{\"traceId\":\"t-1\",\"limit\":20}");
        assertEquals(InvestigationToolbox.QUERY_LOGS_BY_TRACE, parsed.toolName());
        assertEquals(20, parsed.args().get("limit"));
    }

    @Test
    void executeRecordsOnlyReturnedSourceIdsInTracker() {
        RuntimeReadTracker tracker = new RuntimeReadTracker(new ObjectMapper());
        toolbox.withRuntimeReads(tracker);
        try {
            when(runtimeService.toolQueryLogs(anyMap())).thenReturn(
                    "{\"source\":\"runtime_log_entry\",\"queriedAt\":\"2026-12-28 10:00:00\","
                            + "\"items\":[{\"logId\":\"log-1\",\"message\":\"credit\"}]}");
            InvestigationToolbox.ParsedToolCall parsed = toolbox.parse(
                    InvestigationToolbox.QUERY_LOGS_BY_TRACE, "{\"traceId\":\"t-1\"}");
            InvestigationToolbox.ToolResult result = toolbox.execute(6L, parsed);
            assertEquals("OK", result.resultStatus());
            assertTrue(result.resultText().contains("log-1"));
            assertTrue(tracker.coversLog("log-1"));
            assertFalse(tracker.coversLog("log-fake"));
        } finally {
            toolbox.clearRuntimeReads();
        }
    }
}
