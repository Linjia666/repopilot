package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.RuntimeBusinessRecordMapper;
import com.lin.repopilot.mapper.RuntimeEvidenceCitationMapper;
import com.lin.repopilot.mapper.RuntimeLogMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.model.dto.RuntimePullRequest;
import com.lin.repopilot.model.entity.RuntimeBusinessRecord;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Regression tests for review findings on the Phase 14 runtime evidence path. */
class RuntimeEvidenceReviewFixTest {

    @Test
    void runtimePromptToggleFollowsRegisteredRuntimeTools() {
        InvestigationToolbox codeOnly = new InvestigationToolbox(null, null, null, new ObjectMapper());
        assertFalse(codeOnly.runtimeToolsEnabled());
        String plainSystem = InvestigationPrompts.systemPrompt(8, 4, 12, codeOnly.runtimeToolsEnabled());
        assertFalse(plainSystem.contains("query_logs_by_trace"));
        assertFalse(plainSystem.contains("runtimeEvidence"));

        InvestigationToolbox withRuntime = new InvestigationToolbox(null, null, null, new ObjectMapper(),
                mock(RuntimeEvidenceService.class));
        assertTrue(withRuntime.runtimeToolsEnabled());
        String system = InvestigationPrompts.systemPrompt(8, 4, 12, withRuntime.runtimeToolsEnabled());
        String user = InvestigationPrompts.userPrompt(1L, 2L, "调查重复入账", withRuntime.runtimeToolsEnabled());
        assertTrue(system.contains("query_logs_by_trace"));
        assertTrue(system.contains("query_business_record"));
        assertTrue(system.contains("runtimeEvidence"));
        assertTrue(user.contains("第 1 轮先调用 query_logs_by_trace"));
    }

    @Test
    void pullOrderSnapshotFiltersLedgerRowsByOrderId() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String query = exchange.getRequestURI().getQuery();
            String body;
            if ("/api/orders/O-1002".equals(path)) {
                body = "{\"code\":\"OK\",\"data\":{\"orderId\":\"O-1002\",\"amount\":100,\"traceId\":\"tr-a\"}}";
            } else if (path.endsWith("/payments")) {
                body = "{\"code\":\"OK\",\"data\":[{\"id\":\"P-1\",\"orderId\":\"O-1002\"}]}";
            } else if ("/api/notifies".equals(path)) {
                body = "{\"code\":\"OK\",\"data\":[{\"id\":\"N-1\",\"orderId\":\"O-1002\"}]}";
            } else if ("/api/accounts/ledger".equals(path)) {
                // Simulate an upstream service that ignores the orderId query parameter.
                assertTrue(query != null && query.contains("orderId=O-1002"));
                body = "{\"code\":\"OK\",\"data\":["
                        + "{\"id\":10,\"orderId\":\"O-1002\",\"amount\":100},"
                        + "{\"id\":11,\"orderId\":\"O-1002\",\"amount\":100},"
                        + "{\"id\":99,\"orderId\":\"O-9999\",\"amount\":500}]}";
            } else {
                body = "{\"code\":\"NOT_FOUND\"}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            RuntimeLogMapper logMapper = mock(RuntimeLogMapper.class);
            RuntimeBusinessRecordMapper recordMapper = mock(RuntimeBusinessRecordMapper.class);
            RuntimeEvidenceCitationMapper citationMapper = mock(RuntimeEvidenceCitationMapper.class);
            TicketInvestigationMapper ticketInvMapper = mock(TicketInvestigationMapper.class);
            BugTicketMapper ticketMapper = mock(BugTicketMapper.class);
            AppProperties properties = new AppProperties();
            TicketTextProcessor textProcessor = new TicketTextProcessor(new SecretScanner(properties), properties);
            RuntimeEvidenceService service = new RuntimeEvidenceService(logMapper, recordMapper, citationMapper,
                    ticketInvMapper, ticketMapper, new EventIngestAuth("test-token"), textProcessor,
                    new ObjectMapper(), 7, "http://127.0.0.1:" + server.getAddress().getPort());

            service.pullOrderSnapshot("test-token", new RuntimePullRequest("mall-pay", "O-1002"));

            ArgumentCaptor<RuntimeBusinessRecord> captor = ArgumentCaptor.forClass(RuntimeBusinessRecord.class);
            verify(recordMapper, times(5)).insertIgnore(captor.capture());
            List<RuntimeBusinessRecord> rows = captor.getAllValues();
            assertTrue(rows.stream().allMatch(r -> !r.getDataJson().contains("O-9999")));
            assertTrue(rows.stream().filter(r -> "LEDGER_ENTRY".equals(r.getRecordType()))
                    .allMatch(r -> r.getRecordKey().startsWith("orderId:O-1002:")));
        } finally {
            server.stop(0);
        }
    }
}
