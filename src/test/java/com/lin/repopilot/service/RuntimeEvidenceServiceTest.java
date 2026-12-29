package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.RuntimeBusinessRecordMapper;
import com.lin.repopilot.mapper.RuntimeEvidenceCitationMapper;
import com.lin.repopilot.mapper.RuntimeLogMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.model.dto.BatchIngestResultView;
import com.lin.repopilot.model.dto.IngestRuntimeLogRequest;
import com.lin.repopilot.model.dto.IngestRuntimeRecordRequest;
import com.lin.repopilot.model.dto.RuntimeBusinessRecordInput;
import com.lin.repopilot.model.dto.RuntimeBusinessRecordView;
import com.lin.repopilot.model.dto.RuntimeLogInput;
import com.lin.repopilot.model.dto.RuntimeLogView;
import com.lin.repopilot.model.dto.RuntimePullRequest;
import com.lin.repopilot.model.dto.RuntimeQueryResultView;
import com.lin.repopilot.model.entity.RuntimeBusinessRecord;
import com.lin.repopilot.model.entity.RuntimeLogEntry;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class RuntimeEvidenceServiceTest {

    private RuntimeLogMapper logMapper;
    private RuntimeBusinessRecordMapper recordMapper;
    private RuntimeEvidenceCitationMapper citationMapper;
    private TicketInvestigationMapper ticketInvestigationMapper;
    private BugTicketMapper ticketMapper;
    private EventIngestAuth auth;
    private RuntimeEvidenceService service;

    @BeforeEach
    void setUp() {
        logMapper = mock(RuntimeLogMapper.class);
        recordMapper = mock(RuntimeBusinessRecordMapper.class);
        citationMapper = mock(RuntimeEvidenceCitationMapper.class);
        ticketInvestigationMapper = mock(TicketInvestigationMapper.class);
        ticketMapper = mock(BugTicketMapper.class);
        auth = new EventIngestAuth("test-token");
        AppProperties properties = new AppProperties();
        TicketTextProcessor textProcessor = new TicketTextProcessor(new SecretScanner(properties), properties);
        service = new RuntimeEvidenceService(logMapper, recordMapper, citationMapper,
                ticketInvestigationMapper, ticketMapper, auth, textProcessor, new ObjectMapper(),
                7, "http://127.0.0.1:8090");
    }

    @Test
    void ingestIsFailClosedOnMissingAndWrongToken() {
        IngestRuntimeLogRequest req = new IngestRuntimeLogRequest("mall-pay", List.of());
        assertEquals(ErrorCode.INGEST_NOT_CONFIGURED,
                assertThrows(BizException.class, () -> new RuntimeEvidenceService(logMapper, recordMapper,
                        citationMapper, ticketInvestigationMapper, ticketMapper, new EventIngestAuth(""),
                        new TicketTextProcessor(new SecretScanner(new AppProperties()), new AppProperties()),
                        new ObjectMapper(), 7, "http://127.0.0.1:8090").ingestLogs(null, req)).errorCode());
        assertEquals(ErrorCode.EVENT_AUTH_FAILED,
                assertThrows(BizException.class, () -> service.ingestLogs("wrong", req)).errorCode());
    }

    @Test
    void ingestLogsRedactsSecretsAndMarksDuplicates() {
        RuntimeLogInput input = new RuntimeLogInput("log-1", "trace-1", "ERROR", "duplicate_credit_detected",
                "password=SuperSecret98765 notifyId=N-1001", "2026-12-28T10:00:00.000");
        when(logMapper.insertIgnore(any(RuntimeLogEntry.class))).thenReturn(1, 0);
        BatchIngestResultView first = service.ingestLogs("test-token",
                new IngestRuntimeLogRequest("mall-pay", List.of(input)));
        assertEquals(1, first.accepted());
        assertEquals(1, first.redacted());
        BatchIngestResultView second = service.ingestLogs("test-token",
                new IngestRuntimeLogRequest("mall-pay", List.of(input)));
        assertEquals(1, second.duplicates());
        ArgumentCaptor<RuntimeLogEntry> captor = ArgumentCaptor.forClass(RuntimeLogEntry.class);
        verify(logMapper, org.mockito.Mockito.times(2)).insertIgnore(captor.capture());
        String stored = captor.getAllValues().get(0).getMessage();
        assertFalse(stored.contains("SuperSecret98765"));
        assertTrue(stored.contains("password=Su***65") || stored.contains("***"));
        assertEquals(Boolean.TRUE, captor.getAllValues().get(0).getRedactionApplied());
    }

    @Test
    void ingestBusinessRecordsMasksNestedSensitiveKeysAndRejectsNonWhitelist() {
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("password", "SuperSecret98765");
        nested.put("notifyId", "N-1001");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("credentials", nested);
        data.put("amount", 100);
        when(recordMapper.insertIgnore(any(RuntimeBusinessRecord.class))).thenReturn(1);
        BatchIngestResultView result = service.ingestBusinessRecords("test-token",
                new IngestRuntimeRecordRequest("mall-pay", List.of(
                        new RuntimeBusinessRecordInput("NOTIFY_RECORD", "N-1001#1", "trace-1", null, data))));
        assertEquals(1, result.accepted());
        assertEquals(1, result.redacted());
        ArgumentCaptor<RuntimeBusinessRecord> captor = ArgumentCaptor.forClass(RuntimeBusinessRecord.class);
        verify(recordMapper).insertIgnore(captor.capture());
        assertFalse(captor.getValue().getDataJson().contains("SuperSecret98765"));
        assertTrue(captor.getValue().getDataJson().contains("***"));
        assertEquals(ErrorCode.RUNTIME_QUERY_NOT_ALLOWED,
                assertThrows(BizException.class, () -> service.ingestBusinessRecords("test-token",
                        new IngestRuntimeRecordRequest("mall-pay", List.of(
                                new RuntimeBusinessRecordInput("DROP_TABLE", "x", "t", null, Map.of())))))
                        .errorCode());
    }

    @Test
    void queriesAreBoundedWithTruncationFlagAndSource() {
        List<RuntimeLogEntry> rows = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            RuntimeLogEntry entry = new RuntimeLogEntry();
            entry.setLogId("log-" + i);
            entry.setServiceName("mall-pay");
            entry.setTraceId("trace-1");
            entry.setLevel("INFO");
            entry.setMessage("line " + i);
            entry.setReceivedAt(LocalDateTime.now());
            rows.add(entry);
        }
        when(logMapper.query(eq("trace-1"), isNull(), isNull(), isNull(), isNull(), eq(6)))
                .thenReturn(rows);
        RuntimeQueryResultView<RuntimeLogView> view = service.queryLogs("trace-1", null, null, null, null, 5);
        assertEquals(5, view.items().size());
        assertTrue(view.truncated());
        assertEquals(RuntimeEvidenceService.SOURCE_LOGS, view.source());
        assertNotNull(view.queriedAt());
        assertEquals(ErrorCode.RUNTIME_EVIDENCE_INVALID,
                assertThrows(BizException.class, () -> service.queryLogs("trace-1", null, null, null, null, 999))
                        .errorCode());
    }

    @Test
    void pullRejectsArbitraryOrderIdAndNonWhitelistedQuery() {
        assertEquals(ErrorCode.RUNTIME_QUERY_NOT_ALLOWED,
                assertThrows(BizException.class, () -> service.pullOrderSnapshot("test-token",
                        new RuntimePullRequest("mall-pay", "../etc/passwd"))).errorCode());
        assertEquals(ErrorCode.RUNTIME_QUERY_NOT_ALLOWED,
                assertThrows(BizException.class, () -> service.toolQueryBusinessRecord(
                        Map.of("recordType", "SELECT * FROM accounts", "recordKey", "1"))).errorCode());
    }

    @Test
    void toolQueriesEnforceRequiredAndBoundedArguments() {
        assertEquals(ErrorCode.RUNTIME_EVIDENCE_INVALID,
                assertThrows(BizException.class, () -> service.toolQueryLogs(Map.of("limit", 500))).errorCode());
        String json = service.toolQueryLogs(Map.of("traceId", "trace-1", "limit", 10));
        assertTrue(json.contains("\"source\":\"runtime_log_entry\""));
        assertTrue(json.contains("\"queriedAt\""));
    }

    @Test
    void cleanupDeletesExpiredRowsInBoundedBatches() {
        service.cleanupExpired();
        verify(logMapper).deleteExpired(any(LocalDateTime.class), eq(200));
        verify(recordMapper).deleteExpired(any(LocalDateTime.class), eq(200));
    }
}
