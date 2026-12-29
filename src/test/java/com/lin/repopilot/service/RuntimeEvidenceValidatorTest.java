package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.CallEdgeMapper;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.mapper.RuntimeEvidenceCitationMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.model.dto.InvestigationReport;
import com.lin.repopilot.model.dto.SourceLineView;
import com.lin.repopilot.model.dto.SourceView;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.IndexedFile;
import com.lin.repopilot.model.entity.RuntimeBusinessRecord;
import com.lin.repopilot.model.entity.RuntimeEvidenceCitation;
import com.lin.repopilot.model.entity.RuntimeLogEntry;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class RuntimeEvidenceValidatorTest {

    private IndexedFileMapper indexedFileMapper;
    private CallEdgeMapper callEdgeMapper;
    private SourceService sourceService;
    private RuntimeEvidenceService runtimeService;
    private RuntimeEvidenceCitationMapper citationMapper;
    private TicketInvestigationMapper ticketInvestigationMapper;
    private BugTicketMapper ticketMapper;
    private InvestigationReportValidator validator;
    private SourceReadTracker reads;
    private RuntimeReadTracker runtimeReads;

    @BeforeEach
    void setUp() {
        indexedFileMapper = mock(IndexedFileMapper.class);
        callEdgeMapper = mock(CallEdgeMapper.class);
        sourceService = mock(SourceService.class);
        runtimeService = mock(RuntimeEvidenceService.class);
        citationMapper = mock(RuntimeEvidenceCitationMapper.class);
        ticketInvestigationMapper = mock(TicketInvestigationMapper.class);
        ticketMapper = mock(BugTicketMapper.class);
        validator = new InvestigationReportValidator(new ObjectMapper(), indexedFileMapper, callEdgeMapper,
                sourceService, runtimeService, citationMapper, ticketInvestigationMapper, ticketMapper);
        reads = new SourceReadTracker();
        runtimeReads = new RuntimeReadTracker(new ObjectMapper());
    }

    private void stubCodeEvidence() {
        IndexedFile file = new IndexedFile();
        file.setId(40L);
        when(indexedFileMapper.findByJobIdAndPath(3L, "src/A.java")).thenReturn(file);
        when(sourceService.getSource(6L, "src/A.java", 10, 12)).thenReturn(new SourceView(
                6L, "deadbeef", "src/A.java", "JAVA", 10, 12, 30,
                List.of(new SourceLineView(10, "if (alreadyCredited(notifyId)) return;"),
                        new SourceLineView(11, "account.credit(amount);"),
                        new SourceLineView(12, "return OK;"))));
        when(callEdgeMapper.findByFileAndLineRange(3L, 40L, 10, 12)).thenReturn(List.of());
        reads.record("src/A.java", 10, 12);
    }

    private static String report(String codeEvidence, String runtimeEvidence, String confidence) {
        return "{\"problemRestatement\":\"p\","
                + "\"rootCauseHypotheses\":[{\"hypothesis\":\"h\",\"confidence\":\"" + confidence + "\"}],"
                + "\"evidence\":" + codeEvidence + ","
                + (runtimeEvidence == null ? "" : "\"runtimeEvidence\":" + runtimeEvidence + ",")
                + "\"impactScope\":\"i\",\"fixSuggestions\":[\"f\"],"
                + "\"confidence\":\"" + confidence + "\",\"uncertainties\":[]}";
    }

    @Test
    void acceptsQueriedRuntimeCitationsAndPersistsAcceptedRows() {
        stubCodeEvidence();
        RuntimeLogEntry log = new RuntimeLogEntry();
        log.setLogId("log-1");
        log.setTraceId("trace-1");
        log.setReceivedAt(LocalDateTime.now());
        when(runtimeService.findLogByLogId("log-1")).thenReturn(log);
        RuntimeBusinessRecord record = new RuntimeBusinessRecord();
        record.setId(7L);
        record.setRecordType("NOTIFY_RECORD");
        record.setRecordKey("N-1001#1");
        record.setTraceId("trace-1");
        record.setCapturedAt(LocalDateTime.now());
        when(runtimeService.findRecordById(7L)).thenReturn(record);
        when(ticketInvestigationMapper.findTicketIdByTaskId(55L)).thenReturn(17L);
        BugTicket ticket = new BugTicket();
        ticket.setTraceId("trace-1");
        when(ticketMapper.findById(17L)).thenReturn(ticket);
        runtimeReads.recordFromResultText(InvestigationToolbox.QUERY_LOGS_BY_TRACE,
                "{\"items\":[{\"logId\":\"log-1\"}]}");
        runtimeReads.recordFromResultText(InvestigationToolbox.QUERY_BUSINESS_RECORD,
                "{\"items\":[{\"id\":7,\"recordKey\":\"N-1001#1\"}]}");

        String raw = report("[{\"file\":\"src/A.java\",\"startLine\":10,\"endLine\":12,\"note\":\"n\"}]",
                "[{\"kind\":\"LOG\",\"sourceId\":\"log-1\",\"traceId\":\"trace-1\",\"note\":\"log evidence\"},"
                        + "{\"kind\":\"BUSINESS_RECORD\",\"sourceId\":\"7\",\"recordKey\":\"N-1001#1\","
                        + "\"traceId\":\"trace-1\",\"note\":\"record evidence\"}]", "HIGH");
        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(
                raw, 6L, 3L, 12, reads, runtimeReads, 55L);
        assertTrue(outcome.valid(), outcome.errorMessage());
        assertEquals("HIGH", outcome.report().confidence());
        assertTrue(outcome.report().warnings().stream().anyMatch(w -> w.contains("有效 2 条，拒绝 0 条")));
        ArgumentCaptor<RuntimeEvidenceCitation> captor = ArgumentCaptor.forClass(RuntimeEvidenceCitation.class);
        verify(citationMapper, times(2)).insert(captor.capture());
        assertTrue(captor.getAllValues().stream().allMatch(c -> "ACCEPTED".equals(c.getStatus())));
    }

    @Test
    void rejectsFabricatedRuntimeCitationsAndCapsRuntimeOnlyConfidenceAtMedium() {
        runtimeReads.recordFromResultText(InvestigationToolbox.QUERY_LOGS_BY_TRACE,
                "{\"items\":[{\"logId\":\"log-1\"}]}");
        RuntimeLogEntry log = new RuntimeLogEntry();
        log.setLogId("log-1");
        log.setTraceId("trace-1");
        log.setReceivedAt(LocalDateTime.now());
        when(runtimeService.findLogByLogId("log-1")).thenReturn(log);
        when(runtimeService.findLogByLogId("log-fake")).thenReturn(null);

        String raw = report("[]",
                "[{\"kind\":\"LOG\",\"sourceId\":\"log-fake\",\"traceId\":\"trace-1\",\"note\":\"fake\"},"
                        + "{\"kind\":\"LOG\",\"sourceId\":\"log-1\",\"traceId\":\"trace-other\",\"note\":\"mismatch\"}]",
                "HIGH");
        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(
                raw, 6L, 3L, 12, reads, runtimeReads, 55L);
        assertTrue(outcome.valid(), outcome.errorMessage());
        assertEquals("LOW", outcome.report().confidence());
        assertTrue(outcome.report().confidenceAdjusted());
        ArgumentCaptor<RuntimeEvidenceCitation> captor = ArgumentCaptor.forClass(RuntimeEvidenceCitation.class);
        verify(citationMapper, times(2)).insert(captor.capture());
        assertTrue(captor.getAllValues().stream().allMatch(c -> "REJECTED".equals(c.getStatus())));

        String runtimeOnly = report("[]",
                "[{\"kind\":\"LOG\",\"sourceId\":\"log-1\",\"traceId\":\"trace-1\",\"note\":\"valid\"}]", "HIGH");
        InvestigationReportValidator.ValidationOutcome medium = validator.validate(
                runtimeOnly, 6L, 3L, 12, reads, runtimeReads, 55L);
        assertTrue(medium.valid(), medium.errorMessage());
        assertEquals("MEDIUM", medium.report().confidence());
        assertTrue(medium.report().confidenceAdjusted());
    }

    @Test
    void rejectsTraceMismatchWithTicketAndRequiresToolRead() {
        RuntimeLogEntry log = new RuntimeLogEntry();
        log.setLogId("log-1");
        log.setTraceId("trace-1");
        log.setReceivedAt(LocalDateTime.now());
        when(runtimeService.findLogByLogId("log-1")).thenReturn(log);
        when(ticketInvestigationMapper.findTicketIdByTaskId(55L)).thenReturn(17L);
        BugTicket ticket = new BugTicket();
        ticket.setTraceId("ticket-trace");
        when(ticketMapper.findById(17L)).thenReturn(ticket);
        runtimeReads.recordFromResultText(InvestigationToolbox.QUERY_LOGS_BY_TRACE,
                "{\"items\":[{\"logId\":\"log-1\"}]}");

        String raw = report("[]",
                "[{\"kind\":\"LOG\",\"sourceId\":\"log-1\",\"traceId\":\"trace-1\",\"note\":\"no cross trace label\"}]",
                "HIGH");
        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(
                raw, 6L, 3L, 12, reads, runtimeReads, 55L);
        ArgumentCaptor<RuntimeEvidenceCitation> captor = ArgumentCaptor.forClass(RuntimeEvidenceCitation.class);
        verify(citationMapper).insert(captor.capture());
        assertEquals("REJECTED", captor.getValue().getStatus());
        assertTrue(captor.getValue().getRejectReason().contains("来源工单链路不一致"));
    }
}
