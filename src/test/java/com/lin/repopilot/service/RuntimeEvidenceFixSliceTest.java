package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.RuntimeBusinessRecordMapper;
import com.lin.repopilot.mapper.RuntimeEvidenceCitationMapper;
import com.lin.repopilot.mapper.RuntimeLogMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.model.entity.RuntimeBusinessRecord;
import dev.langchain4j.agent.tool.ToolSpecification;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Regression tests for the Phase 14 follow-up slice: prompt schema and trace-scoped record lookup. */
class RuntimeEvidenceFixSliceTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private RuntimeEvidenceService newService(RuntimeBusinessRecordMapper recordMapper) {
        AppProperties properties = new AppProperties();
        TicketTextProcessor textProcessor = new TicketTextProcessor(new SecretScanner(properties), properties);
        return new RuntimeEvidenceService(mock(RuntimeLogMapper.class), recordMapper,
                mock(RuntimeEvidenceCitationMapper.class), mock(TicketInvestigationMapper.class),
                mock(BugTicketMapper.class), new EventIngestAuth("test-token"), textProcessor,
                new ObjectMapper(), 7, "http://127.0.0.1:8090");
    }

    private InvestigationToolbox newToolbox(RuntimeEvidenceService service) {
        return new InvestigationToolbox(mock(IndexJobService.class), mock(SourceService.class),
                mock(FileTreeService.class), new ObjectMapper(), service);
    }

    @Test
    void finalOutputJsonExampleListsRuntimeEvidenceFieldWithExampleItems() {
        String prompt = InvestigationPrompts.systemPrompt(14, 3, 12, true);
        int finalOutput = prompt.indexOf("最终输出：");
        assertTrue(finalOutput > 0);
        String tail = prompt.substring(finalOutput);
        assertTrue(tail.contains("\"runtimeEvidence\": ["));
        assertTrue(tail.contains("\"kind\": \"LOG\""));
        assertTrue(tail.contains("\"kind\": \"BUSINESS_RECORD\""));
        assertTrue(tail.contains("\"sourceId\""));
        assertTrue(tail.contains("\"traceId\""));
        assertTrue(tail.contains("\"recordKey\""));
        assertTrue(tail.contains("\"note\""));
        assertTrue(prompt.contains("不要猜 recordKey"));
        assertTrue(prompt.contains("runtimeEvidence 为可选字段"));
        assertTrue(prompt.contains("没有运行时引用时省略该字段或给空数组"));
        assertFalse(InvestigationPrompts.systemPrompt(14, 3, 12, false).contains("runtimeEvidence"));
        assertFalse(InvestigationPrompts.userPrompt(1L, 2L, "q", false).contains("runtimeEvidence"));
        assertTrue(InvestigationPrompts.userPrompt(1L, 2L, "q", true).contains("query_business_record"));
    }

    @Test
    void toolboxAcceptsTraceOnlyRecordLookupAndKeepsGuards() {
        InvestigationToolbox toolbox = newToolbox(mock(RuntimeEvidenceService.class));
        InvestigationToolbox.ParsedToolCall byTrace = toolbox.parse(
                InvestigationToolbox.QUERY_BUSINESS_RECORD, "{\"traceId\":\"tr-1\"}");
        assertEquals("tr-1", byTrace.args().get("traceId"));
        assertFalse(byTrace.args().containsKey("recordKey"));
        assertFalse(byTrace.args().containsKey("recordType"));

        InvestigationToolbox.ParsedToolCall byTraceAndType = toolbox.parse(
                InvestigationToolbox.QUERY_BUSINESS_RECORD,
                "{\"traceId\":\"tr-1\",\"recordType\":\"notify_record\",\"limit\":30}");
        assertEquals("NOTIFY_RECORD", byTraceAndType.args().get("recordType"));
        assertEquals(30, byTraceAndType.args().get("limit"));

        InvestigationToolbox.ParsedToolCall byKey = toolbox.parse(
                InvestigationToolbox.QUERY_BUSINESS_RECORD, "{\"recordKey\":\"NOTIFY:N-1:1\"}");
        assertEquals("NOTIFY:N-1:1", byKey.args().get("recordKey"));

        assertEquals("INVALID_PARAMETER",
                assertThrows(InvestigationToolbox.ToolCallException.class,
                        () -> toolbox.parse(InvestigationToolbox.QUERY_BUSINESS_RECORD, "{}")).code());
        assertEquals("INVALID_PARAMETER",
                assertThrows(InvestigationToolbox.ToolCallException.class,
                        () -> toolbox.parse(InvestigationToolbox.QUERY_BUSINESS_RECORD,
                                "{\"traceId\":\"tr-1\",\"sql\":\"DROP TABLE\"}")).code());
        assertEquals("INVALID_PARAMETER",
                assertThrows(InvestigationToolbox.ToolCallException.class,
                        () -> toolbox.parse(InvestigationToolbox.QUERY_BUSINESS_RECORD,
                                "{\"traceId\":\"tr-1\",\"limit\":101}")).code());
        assertEquals("RUNTIME_QUERY_NOT_ALLOWED",
                assertThrows(InvestigationToolbox.ToolCallException.class,
                        () -> toolbox.parse(InvestigationToolbox.QUERY_BUSINESS_RECORD,
                                "{\"traceId\":\"tr-1\",\"recordType\":\"USERS\"}")).code());

        ToolSpecification spec = toolbox.specifications().stream()
                .filter(s -> InvestigationToolbox.QUERY_BUSINESS_RECORD.equals(s.name()))
                .findFirst().orElse(null);
        assertNotNull(spec);
        assertTrue(spec.description().contains("recordType 可选"));
        assertTrue(spec.description().contains("recordKey 与 traceId 至少提供一个"));
    }

    @Test
    void serviceReturnsAllTraceRecordsWithRealKeysAndValidatesParameters() throws Exception {
        RuntimeBusinessRecordMapper recordMapper = mock(RuntimeBusinessRecordMapper.class);
        RuntimeBusinessRecord record = new RuntimeBusinessRecord();
        record.setId(37L);
        record.setServiceName("mall-pay");
        record.setRecordType("NOTIFY_RECORD");
        record.setRecordKey("NOTIFY:N-P14-1005:2");
        record.setTraceId("tr-p14-live-005");
        record.setCapturedAt(LocalDateTime.of(2026, 12, 28, 20, 18, 37));
        record.setDataJson("{\"notifyId\":\"N-P14-1005\"}");
        record.setRedactionApplied(false);
        when(recordMapper.query(isNull(), isNull(), isNull(), eq("tr-p14-live-005"), eq(51)))
                .thenReturn(List.of(record));
        RuntimeEvidenceService service = newService(recordMapper);

        String result = service.toolQueryBusinessRecord(Map.of("traceId", "tr-p14-live-005"));
        JsonNode node = JSON.readTree(result);
        assertEquals("runtime_business_record", node.path("source").asText());
        assertEquals(50, node.path("limit").asInt());
        assertEquals(1, node.path("items").size());
        assertEquals("NOTIFY:N-P14-1005:2", node.path("items").get(0).path("recordKey").asText());
        assertEquals(37, node.path("items").get(0).path("id").asInt());
        verify(recordMapper).query(isNull(), isNull(), isNull(), eq("tr-p14-live-005"), anyInt());

        when(recordMapper.query(isNull(), eq("LEDGER_ENTRY"), isNull(), eq("tr-p14-live-005"), eq(31)))
                .thenReturn(List.of());
        JsonNode typed = JSON.readTree(service.toolQueryBusinessRecord(
                Map.of("traceId", "tr-p14-live-005", "recordType", "ledger_entry", "limit", 30)));
        assertEquals(30, typed.path("limit").asInt());
        assertEquals(0, typed.path("items").size());

        BizException missing = assertThrows(BizException.class,
                () -> service.toolQueryBusinessRecord(Map.of("recordType", "ORDER")));
        assertEquals(ErrorCode.RUNTIME_EVIDENCE_INVALID, missing.errorCode());
        BizException badType = assertThrows(BizException.class,
                () -> service.toolQueryBusinessRecord(Map.of("traceId", "tr-1", "recordType", "USERS")));
        assertEquals(ErrorCode.RUNTIME_QUERY_NOT_ALLOWED, badType.errorCode());
        BizException badLimit = assertThrows(BizException.class,
                () -> service.toolQueryBusinessRecord(Map.of("traceId", "tr-1", "limit", 101)));
        assertEquals(ErrorCode.RUNTIME_EVIDENCE_INVALID, badLimit.errorCode());

        when(recordMapper.query(isNull(), isNull(), eq("NOTIFY:N-1:1"), eq("tr-1"), eq(51)))
                .thenReturn(List.of(record));
        JsonNode keyed = JSON.readTree(service.toolQueryBusinessRecord(
                Map.of("recordKey", "NOTIFY:N-1:1", "traceId", "tr-1")));
        assertEquals(1, keyed.path("items").size());
        verify(recordMapper).query(isNull(), isNull(), eq("NOTIFY:N-1:1"), eq("tr-1"), anyInt());
    }
}
