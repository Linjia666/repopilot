package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.EventIngestMapper;
import com.lin.repopilot.mapper.EventServiceMappingMapper;
import com.lin.repopilot.mapper.RepositoryMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.CreateTicketRequest;
import com.lin.repopilot.model.dto.EventDetailView;
import com.lin.repopilot.model.dto.EventServiceMappingView;
import com.lin.repopilot.model.dto.EventSummaryView;
import com.lin.repopilot.model.dto.IngestEventRequest;
import com.lin.repopilot.model.dto.IngestEventResultView;
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.model.dto.TicketDetailView;
import com.lin.repopilot.model.dto.UpsertEventServiceMappingRequest;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.EventIngest;
import com.lin.repopilot.model.entity.EventServiceMapping;
import com.lin.repopilot.model.entity.RepositoryEntity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

class EventIngestServiceTest {

    private EventIngestMapper eventMapper;
    private EventServiceMappingMapper mappingMapper;
    private TicketService ticketService;
    private BugTicketMapper ticketMapper;
    private RepositoryMapper repositoryMapper;
    private SnapshotMapper snapshotMapper;
    private TicketTextProcessor textProcessor;
    private EventTicketRules rules;
    private EventIngestService service;
    private final Map<Long, EventIngest> store = new LinkedHashMap<>();
    private final AtomicLong seq = new AtomicLong(100);
    private EventServiceMapping mapping;

    @BeforeEach
    void setUp() {
        eventMapper = mock(EventIngestMapper.class);
        mappingMapper = mock(EventServiceMappingMapper.class);
        ticketService = mock(TicketService.class);
        ticketMapper = mock(BugTicketMapper.class);
        repositoryMapper = mock(RepositoryMapper.class);
        snapshotMapper = mock(SnapshotMapper.class);
        AppProperties properties = new AppProperties();
        textProcessor = new TicketTextProcessor(new SecretScanner(properties), properties);
        rules = new EventTicketRules();
        store.clear();
        seq.set(100);

        doAnswer(inv -> {
            EventIngest e = inv.getArgument(0);
            e.setId(seq.incrementAndGet());
            e.setStatus(EventTicketRules.STATUS_RECEIVED);
            store.put(e.getId(), e);
            return 1;
        }).when(eventMapper).insert(any(EventIngest.class));
        when(eventMapper.findById(any())).thenAnswer(inv -> store.get(inv.getArgument(0)));
        when(eventMapper.findByEventId(any())).thenAnswer(inv -> {
            String id = inv.getArgument(0);
            return store.values().stream().filter(e -> id.equals(e.getEventId())).findFirst().orElse(null);
        });
        when(eventMapper.updateDecision(any())).thenAnswer(inv -> {
            EventIngest e = inv.getArgument(0);
            store.put(e.getId(), e);
            return 1;
        });
        when(eventMapper.incrementMergeCount(any())).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            EventIngest e = store.get(id);
            if (e != null) e.setMergeCount((e.getMergeCount() == null ? 1 : e.getMergeCount()) + 1);
            return 1;
        });
        when(eventMapper.markFailed(any(), any(), any())).thenAnswer(inv -> {
            EventIngest e = store.get(inv.getArgument(0));
            if (e != null) {
                e.setStatus(EventTicketRules.STATUS_FAILED);
                e.setRetryCount((e.getRetryCount() == null ? 0 : e.getRetryCount()) + 1);
                e.setLastErrorCode(inv.getArgument(1));
                e.setLastErrorMessage(inv.getArgument(2));
            }
            return 1;
        });
        when(eventMapper.markRetrying(any())).thenAnswer(inv -> {
            EventIngest e = store.get(inv.getArgument(0));
            if (e != null) e.setStatus(EventTicketRules.STATUS_RECEIVED);
            return e == null ? 0 : 1;
        });
        when(eventMapper.findActiveMergeCandidate(any(), any())).thenReturn(null);
        when(eventMapper.findRetryable(anyInt(), anyInt())).thenReturn(List.of());

        mapping = new EventServiceMapping();
        mapping.setId(1L);
        mapping.setServiceName("mall-pay");
        mapping.setRepositoryId(13L);
        mapping.setSnapshotId(13L);
        mapping.setEnabled(true);
        when(mappingMapper.findByServiceName("mall-pay")).thenReturn(mapping);

        when(ticketService.createTicketFromEvent(any(CreateTicketRequest.class), nullable(String.class)))
                .thenAnswer(inv -> ticketDetail(900L, "BUG-20261227-0002"));
        when(ticketMapper.findById(900L)).thenAnswer(inv -> {
            BugTicket t = new BugTicket();
            t.setId(900L);
            t.setTicketNo("BUG-20261227-0002");
            return t;
        });

        service = new EventIngestService(eventMapper, mappingMapper, ticketService, ticketMapper,
                repositoryMapper, snapshotMapper, textProcessor, rules, new ObjectMapper());
    }

    @Test
    void errorAnomalyCreatesOpenTicketWithCanonicalFingerprint() {
        IngestEventResultView result = service.ingest(request("evt-1", "DUPLICATE_CREDIT", "ERROR", "ANOMALY", null));
        assertFalse(result.duplicated());
        assertEquals(EventTicketRules.STATUS_TICKET_CREATED, result.status());
        assertEquals(900L, result.ticketId());
        assertEquals("BUG-20261227-0002", result.ticketNo());
        assertEquals(64, result.errorFingerprint().length());
        ArgumentCaptor<CreateTicketRequest> captor = ArgumentCaptor.forClass(CreateTicketRequest.class);
        verify(ticketService).createTicketFromEvent(captor.capture(), any());
        assertEquals(13L, captor.getValue().repositoryId());
        assertEquals(13L, captor.getValue().snapshotId());
        assertEquals("P1", captor.getValue().priority());
        assertEquals("DATA", captor.getValue().bugType());
        assertEquals(EventTicketRules.TICKET_REPORTER, captor.getValue().reporter());
        assertTrue(captor.getValue().description().contains("eventId=evt-1"));
        assertTrue(captor.getValue().description().contains("业务异常指纹（非堆栈指纹）"));
    }

    @Test
    void sameEventIdSamePayloadIsIdempotent() {
        IngestEventRequest req = request("evt-dup", "DUP", "ERROR", "ANOMALY", null);
        IngestEventResultView first = service.ingest(req);
        IngestEventResultView second = service.ingest(req);
        assertFalse(first.duplicated());
        assertTrue(second.duplicated());
        assertEquals(first.id(), second.id());
        assertEquals(900L, second.ticketId());
        org.mockito.Mockito.verify(ticketService, org.mockito.Mockito.times(1))
                .createTicketFromEvent(any(CreateTicketRequest.class), nullable(String.class));
    }

    @Test
    void sameEventIdDifferentPayloadConflicts() {
        IngestEventResultView first = service.ingest(request("evt-conflict", "DUP", "ERROR", "ANOMALY", null));
        assertEquals(900L, first.ticketId());
        IngestEventRequest base = request("evt-conflict", "DUP", "ERROR", "ANOMALY", null);
        IngestEventRequest changed = new IngestEventRequest(base.eventId(), base.serviceName(), base.severity(),
                base.eventType(), base.errorType(), base.anomalyCode(), base.traceId(),
                base.environment(), base.occurredAt(), base.title(), "different message",
                base.stack(), base.businessContext());
        BizException e = assertThrows(BizException.class, () -> service.ingest(changed));
        assertEquals(ErrorCode.EVENT_PAYLOAD_CONFLICT, e.errorCode());
    }

    @Test
    void duplicateKeyRaceReturnsExistingResult() {
        IngestEventResultView first = service.ingest(request("evt-race", "DUP", "ERROR", "ANOMALY", null));
        doAnswer(inv -> { throw new DuplicateKeyException("duplicate"); })
                .when(eventMapper).insert(any(EventIngest.class));
        IngestEventResultView second = service.ingest(request("evt-race", "DUP", "ERROR", "ANOMALY", null));
        assertTrue(second.duplicated());
        assertEquals(first.id(), second.id());
    }

    @Test
    void stormEventsMergeIntoOneTicketAndIncrementCount() {
        IngestEventResultView first = service.ingest(request("evt-storm-1", "DUPLICATE_CREDIT", "ERROR", "ANOMALY", null));
        EventIngest primary = store.get(first.id());
        when(eventMapper.findActiveMergeCandidate(any(), any())).thenReturn(primary);
        IngestEventResultView second = service.ingest(request("evt-storm-2", "DUPLICATE_CREDIT", "ERROR", "ANOMALY", null));
        assertEquals(EventTicketRules.STATUS_MERGED, second.status());
        assertEquals(primary.getId(), second.primaryEventId());
        assertEquals(900L, second.ticketId());
        assertEquals(2, second.mergeCount());
        org.mockito.Mockito.verify(ticketService, org.mockito.Mockito.times(1))
                .createTicketFromEvent(any(CreateTicketRequest.class), nullable(String.class));
    }

    @Test
    void noiseEventIsRecordedWithoutTicket() {
        IngestEventResultView result = service.ingest(
                request("evt-noise", "EXPECTED_BUSINESS_REJECTION", "WARN", "EXCEPTION", null));
        assertEquals(EventTicketRules.STATUS_NOISE, result.status());
        assertNull(result.ticketId());
        verify(ticketService, never()).createTicketFromEvent(any(), nullable(String.class));
    }

    @Test
    void unmappedServiceIsRecordedWithoutTicket() {
        IngestEventRequest req = request("evt-unmapped", "DUP", "ERROR", "ANOMALY", null);
        req = new IngestEventRequest(req.eventId(), "other-service", req.severity(), req.eventType(),
                req.errorType(), req.anomalyCode(), req.traceId(), req.environment(), req.occurredAt(),
                req.title(), req.message(), req.stack(), req.businessContext());
        IngestEventResultView result = service.ingest(req);
        assertEquals(EventTicketRules.STATUS_UNMAPPED, result.status());
        assertNull(result.ticketId());
    }

    @Test
    void disabledMappingIsTreatedAsUnmapped() {
        mapping.setEnabled(false);
        IngestEventResultView result = service.ingest(request("evt-disabled", "DUP", "ERROR", "ANOMALY", null));
        assertEquals(EventTicketRules.STATUS_UNMAPPED, result.status());
    }

    @Test
    void redactionMasksSecretsAndSetsFlag() {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("orderId", "O-1001");
        context.put("apiKey", "sk-abcdefghijklmnopqrstuvwxyz");
        IngestEventRequest req = request("evt-secret", "DUP", "ERROR", "ANOMALY", context);
        req = new IngestEventRequest(req.eventId(), req.serviceName(), req.severity(), req.eventType(),
                req.errorType(), req.anomalyCode(), req.traceId(), req.environment(), req.occurredAt(),
                req.title(), "password=SuperSecret123", req.stack(), req.businessContext());
        IngestEventResultView result = service.ingest(req);
        assertTrue(result.redactionApplied());
        EventDetailView detail = service.getEvent(result.id());
        assertFalse(detail.description().contains("SuperSecret123"));
        assertFalse(detail.businessContextJson().contains("sk-abcdefghijklmnopqrstuvwxyz"));
        assertFalse(detail.businessContextJson().contains("SuperSecret123"));
        assertTrue(detail.description().contains("***"));
    }

    @Test
    void jsonSensitiveContextKeysAreMasked() {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("orderId", "O-1001");
        context.put("password", "SuperSecret98765");
        IngestEventResultView result = service.ingest(request("evt-json-redaction", "DUP",
                "ERROR", "ANOMALY", context));
        EventDetailView detail = service.getEvent(result.id());
        assertTrue(result.redactionApplied());
        assertFalse(detail.businessContextJson().contains("SuperSecret98765"));
        assertFalse(detail.description().contains("SuperSecret98765"));
        assertTrue(detail.businessContextJson().contains("Su***65"));
    }

    @Test
    void nestedSensitiveContextKeysAreMasked() {
        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("password", "NestedSecret999");
        inner.put("note", "harmless");
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("orderId", "O-1001");
        context.put("payment", inner);
        IngestEventResultView result = service.ingest(request("evt-nested-redaction", "DUP",
                "ERROR", "ANOMALY", context));
        EventDetailView detail = service.getEvent(result.id());
        assertTrue(result.redactionApplied());
        assertFalse(detail.businessContextJson().contains("NestedSecret999"));
        assertFalse(detail.description().contains("NestedSecret999"));
        assertTrue(detail.businessContextJson().contains("Ne***99"));
    }

    @Test
    void realStackFingerprintIsPassedToTicket() {
        String stack = "java.lang.IllegalStateException: duplicate credit\n"
                + "\tat com.mall.pay.service.PayCallbackService.handle(PayCallbackService.java:56)\n"
                + "\tat com.mall.pay.http.PayHttpServer.route(PayHttpServer.java:150)\n"
                + "\tat com.mall.pay.http.PayHttpServer.handle(PayHttpServer.java:80)";
        IngestEventResultView result = service.ingest(request("evt-stack", "IllegalStateException", "ERROR", "EXCEPTION", null, stack, null));
        assertEquals(textProcessor.fingerprint(stack), result.errorFingerprint());
        ArgumentCaptor<String> fp = ArgumentCaptor.forClass(String.class);
        verify(ticketService).createTicketFromEvent(any(CreateTicketRequest.class), fp.capture());
        assertEquals(result.errorFingerprint(), fp.getValue());
    }

    @Test
    void ticketCreationFailureIsStoredAsFailedWithRetryCount() {
        when(ticketService.createTicketFromEvent(any(CreateTicketRequest.class), nullable(String.class)))
                .thenThrow(new BizException(ErrorCode.INTERNAL_ERROR, "password=SuperSecret123 failed"));
        IngestEventResultView result = service.ingest(request("evt-fail", "DUP", "ERROR", "ANOMALY", null));
        assertEquals(EventTicketRules.STATUS_FAILED, result.status());
        EventDetailView detail = service.getEvent(result.id());
        assertEquals(1, detail.retryCount());
        assertEquals("INTERNAL_ERROR", detail.lastErrorCode());
        assertFalse(detail.lastErrorMessage().contains("SuperSecret123"));
        assertTrue(detail.lastErrorMessage().contains("***"));
    }

    @Test
    void retryFailedEventSucceeds() {
        when(ticketService.createTicketFromEvent(any(CreateTicketRequest.class), nullable(String.class)))
                .thenThrow(new BizException(ErrorCode.INTERNAL_ERROR, "transient"))
                .thenReturn(ticketDetail(900L, "BUG-20261227-0002"));
        IngestEventResultView first = service.ingest(request("evt-retry", "DUP", "ERROR", "ANOMALY", null));
        assertEquals(EventTicketRules.STATUS_FAILED, first.status());
        EventDetailView retried = service.retry(first.id());
        assertEquals(EventTicketRules.STATUS_TICKET_CREATED, retried.status());
        assertEquals(900L, retried.ticketId());
    }

    @Test
    void retryNonFailedEventIsRejected() {
        IngestEventResultView first = service.ingest(request("evt-retry-ok", "DUP", "ERROR", "ANOMALY", null));
        BizException e = assertThrows(BizException.class, () -> service.retry(first.id()));
        assertEquals(ErrorCode.EVENT_NOT_RETRYABLE, e.errorCode());
    }

    @Test
    void retryBeyondMaxIsRejected() {
        IngestEventResultView first = service.ingest(request("evt-retry-max", "DUP", "ERROR", "ANOMALY", null));
        EventIngest stored = store.get(first.id());
        stored.setRetryCount(3);
        BizException e = assertThrows(BizException.class, () -> service.retry(first.id()));
        assertEquals(ErrorCode.EVENT_NOT_RETRYABLE, e.errorCode());
    }

    @Test
    void scheduledRetryAttemptsFailedEvents() {
        IngestEventResultView first = service.ingest(request("evt-sched", "DUP", "ERROR", "ANOMALY", null));
        when(eventMapper.findRetryable(anyInt(), anyInt())).thenReturn(List.of(store.get(first.id())));
        service.scheduledRetry();
        verify(eventMapper).markRetrying(first.id());
    }

    @Test
    void recoverStaleReceivedMarksCutoff() {
        service.recoverStaleReceived();
        verify(eventMapper).markStaleReceived(any());
    }

    @Test
    void listEventsFiltersAndValidates() {
        service.ingest(request("evt-list", "DUP", "ERROR", "ANOMALY", null));
        when(eventMapper.countPage(any(), any(), any(), any(), any())).thenReturn(1L);
        when(eventMapper.findPage(any(), any(), any(), any(), any(), anyLong(), anyInt()))
                .thenReturn(new ArrayList<>(store.values()));
        PageView<EventSummaryView> page = service.listEvents("TICKET_CREATED", "mall-pay", "ERROR",
                900L, "evt-list", 1, 20);
        assertEquals(1, page.total());
        assertEquals(1, page.items().size());
        assertEquals("evt-list", page.items().get(0).eventId());
        assertThrows(BizException.class, () -> service.listEvents("BAD", null, null, null, null, 1, 20));
        assertThrows(BizException.class, () -> service.listEvents(null, null, null, null, null, 1, 101));
    }

    @Test
    void upsertMappingCreatesAndUpdates() {
        RepositoryEntity repo = new RepositoryEntity();
        repo.setId(13L);
        when(repositoryMapper.findById(13L)).thenReturn(repo);
        com.lin.repopilot.model.entity.RepositorySnapshot snapshot =
                new com.lin.repopilot.model.entity.RepositorySnapshot();
        snapshot.setId(13L);
        snapshot.setRepositoryId(13L);
        when(snapshotMapper.findById(13L)).thenReturn(snapshot);
        when(mappingMapper.findAll()).thenReturn(List.of());
        when(mappingMapper.findByServiceName("mall-pay")).thenReturn(null);
        doAnswer(inv -> {
            EventServiceMapping m = inv.getArgument(0);
            m.setId(1L);
            return 1;
        }).when(mappingMapper).insert(any(EventServiceMapping.class));
        when(mappingMapper.findById(1L)).thenAnswer(inv -> {
            EventServiceMapping m = new EventServiceMapping();
            m.setId(1L);
            m.setServiceName("mall-pay");
            m.setRepositoryId(13L);
            m.setSnapshotId(13L);
            m.setEnabled(true);
            return m;
        });
        EventServiceMappingView created = service.upsertMapping(
                new UpsertEventServiceMappingRequest("mall-pay", 13L, 13L, "alice", true));
        assertEquals("mall-pay", created.serviceName());
        assertEquals(13L, created.repositoryId());
        verify(mappingMapper).insert(any(EventServiceMapping.class));
    }

    @Test
    void invalidParametersAreRejected() {
        assertThrows(BizException.class, () -> service.ingest(null));
        assertThrows(BizException.class, () -> service.ingest(
                request("bad id!", "DUP", "ERROR", "ANOMALY", null)));
        assertThrows(BizException.class, () -> service.ingest(
                request("evt-bad-sev", "DUP", "TRACE", "ANOMALY", null)));
        assertThrows(BizException.class, () -> service.ingest(
                request("evt-bad-time", "DUP", "ERROR", "ANOMALY", null, null, "not-a-time")));
    }

    @Test
    void occurredAtIsParsedWhenValid() {
        IngestEventResultView result = service.ingest(
                request("evt-time", "DUP", "ERROR", "ANOMALY", null, null, "2026-12-27T10:51:01"));
        assertNotNull(service.getEvent(result.id()).occurredAt());
    }

    private static IngestEventRequest request(String eventId, String errorType, String severity,
                                              String eventType, Map<String, Object> context) {
        return request(eventId, errorType, severity, eventType, context, null, null);
    }

    private static IngestEventRequest request(String eventId, String errorType, String severity,
                                              String eventType, Map<String, Object> context,
                                              String stack, String occurredAt) {
        return new IngestEventRequest(eventId, "mall-pay", severity, eventType, errorType, "N-1001",
                "tr-p13-" + eventId, "PROD", occurredAt, "支付重复入账告警",
                "同一 notifyId 回调两次，账户重复入账", stack, context);
    }

    private static TicketDetailView ticketDetail(Long id, String ticketNo) {
        return new TicketDetailView(id, ticketNo, "支付重复入账", "描述", "P1", "DATA", "OPEN",
                13L, "fixture/mall-pay", 13L, "fbb2f22", "main", "fbb2f22", "main",
                "PROD", "tr-p13", null, null, "event-ingest", null, null, null, null, null,
                0, null, null, List.of(), null, List.of(), List.of());
    }
}
