package com.lin.repopilot.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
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
import com.lin.repopilot.model.entity.RepositorySnapshot;
import jakarta.annotation.PostConstruct;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Phase 13 event ingestion with deterministic classification, idempotency, storm merging,
 * redaction and bounded DB-backed retries. No LLM is ever called here; auto-created tickets stay
 * OPEN and investigation is started explicitly through the existing workflow.
 */
@Service
public class EventIngestService {

    private static final Logger log = LoggerFactory.getLogger(EventIngestService.class);
    private static final Pattern EVENT_ID = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
    private static final Pattern SERVICE_NAME = Pattern.compile("[A-Za-z0-9._-]{1,100}");
    private static final Pattern SENSITIVE_CONTEXT_KEY = Pattern.compile(
            "(?i).*(password|passwd|pwd|secret|token|api[_-]?key|access[_-]?key|credential).*");
    private static final int MERGE_WINDOW_SECONDS = 300;
    private static final int MAX_RETRIES = 3;
    private static final int RETRY_BATCH = 20;
    private static final int TITLE_MAX = 200;
    private static final int MESSAGE_MAX = 4000;
    private static final int STACK_MAX = 20000;
    private static final int CONTEXT_MAX = 8000;
    private static final int ERROR_TYPE_MAX = 100;
    private static final int LIST_MAX_PAGE_SIZE = 100;

    private final EventIngestMapper eventMapper;
    private final EventServiceMappingMapper mappingMapper;
    private final TicketService ticketService;
    private final BugTicketMapper ticketMapper;
    private final RepositoryMapper repositoryMapper;
    private final SnapshotMapper snapshotMapper;
    private final TicketTextProcessor textProcessor;
    private final EventTicketRules rules;
    private final ObjectMapper objectMapper;
    private final Object processLock = new Object();

    public EventIngestService(EventIngestMapper eventMapper, EventServiceMappingMapper mappingMapper,
                              TicketService ticketService, BugTicketMapper ticketMapper,
                              RepositoryMapper repositoryMapper, SnapshotMapper snapshotMapper,
                              TicketTextProcessor textProcessor, EventTicketRules rules,
                              ObjectMapper objectMapper) {
        this.eventMapper = eventMapper;
        this.mappingMapper = mappingMapper;
        this.ticketService = ticketService;
        this.ticketMapper = ticketMapper;
        this.repositoryMapper = repositoryMapper;
        this.snapshotMapper = snapshotMapper;
        this.textProcessor = textProcessor;
        this.rules = rules;
        this.objectMapper = objectMapper;
    }

    /** Marks events left in RECEIVED by a previous process as FAILED so the retry worker picks them up. */
    @PostConstruct
    public void recoverStaleReceived() {
        eventMapper.markStaleReceived(LocalDateTime.now().minusMinutes(2));
    }

    public IngestEventResultView ingest(IngestEventRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String eventId = requirePattern(request.eventId(), "eventId", EVENT_ID);
        String serviceName = requirePattern(request.serviceName(), "serviceName", SERVICE_NAME);
        String severity = requireEnum(request.severity(), "severity", EventTicketRules.SEVERITIES);
        String eventType = requireEnum(request.eventType(), "eventType", EventTicketRules.EVENT_TYPES);
        String errorType = textProcessor.optionalSingleLine(request.errorType(), "errorType", ERROR_TYPE_MAX);
        if (errorType == null || errorType.isBlank()) {
            throw invalid("参数 errorType 不能为空");
        }
        String anomalyCode = textProcessor.optionalSingleLine(request.anomalyCode(), "anomalyCode", 100);
        String traceId = textProcessor.optionalSingleLine(request.traceId(), "traceId", 128);
        String environment = textProcessor.optionalSingleLine(request.environment(), "environment", 64);
        String rawTitle = textProcessor.optionalSingleLine(request.title(), "title", TITLE_MAX);
        String rawMessage = textProcessor.optionalMultiLine(request.message(), "message", MESSAGE_MAX);
        String rawStack = textProcessor.optionalMultiLine(request.stack(), "stack", STACK_MAX);
        java.util.concurrent.atomic.AtomicBoolean contextRedacted = new java.util.concurrent.atomic.AtomicBoolean(false);
        Map<String, Object> canonicalContext = canonicalContext(request.businessContext(), contextRedacted);
        String rawContext = canonicalContext == null ? null : writeJson(canonicalContext);
        LocalDateTime occurredAt = parseOccurredAt(request.occurredAt());
        String payloadHash = payloadHash(request, canonicalContext);

        EventIngest existing = eventMapper.findByEventId(eventId);
        if (existing != null) {
            return duplicateResult(existing, payloadHash);
        }

        String title = rawTitle == null
                ? textProcessor.sanitizeSingleLine(serviceName + " " + errorType, TITLE_MAX)
                : rawTitle;
        String description = textProcessor.sanitizeMultiLine(
                "事件ID: " + eventId + "\n服务: " + serviceName + "\n错误类型: " + errorType
                        + (rawMessage == null ? "" : "\n详情: " + rawMessage)
                        + (rawContext == null ? "" : "\n业务上下文: " + rawContext), MESSAGE_MAX + 1000);
        String stack = rawStack == null ? null : textProcessor.sanitizeMultiLine(rawStack, STACK_MAX);
        String contextJson = rawContext == null ? null : textProcessor.sanitizeMultiLine(rawContext, CONTEXT_MAX + 500);
        boolean redactionApplied = textProcessor.containsRedactableSecret(request.title())
                || textProcessor.containsRedactableSecret(request.message())
                || textProcessor.containsRedactableSecret(request.stack())
                || textProcessor.containsRedactableSecret(rawContext)
                || contextRedacted.get()
                || textProcessor.containsRedactableSecret(request.errorType());
        EventTicketRules.Fingerprint fp = rules.fingerprintWithSource(
                stack, textProcessor, serviceName, errorType);
        String mergeKey = rules.mergeKey(serviceName, fp.value());

        EventIngest event = new EventIngest();
        event.setEventId(eventId);
        event.setPayloadHash(payloadHash);
        event.setServiceName(serviceName);
        event.setSeverity(severity);
        event.setEventType(eventType);
        event.setErrorType(errorType);
        event.setAnomalyCode(anomalyCode);
        event.setErrorFingerprint(fp.value());
        event.setFingerprintSource(fp.source());
        event.setMergeKey(mergeKey);
        event.setTraceId(traceId);
        event.setEnvironment(environment);
        event.setOccurredAt(occurredAt);
        event.setTitle(title);
        event.setDescription(description);
        event.setStackLog(stack);
        event.setBusinessContextJson(contextJson);
        event.setRedactionApplied(redactionApplied);
        event.setStatus(EventTicketRules.STATUS_RECEIVED);
        event.setDecisionReason("事件已落库，等待确定性规则判定");
        event.setMergeCount(1);
        event.setRetryCount(0);
        try {
            eventMapper.insert(event);
        } catch (DuplicateKeyException e) {
            EventIngest raced = eventMapper.findByEventId(eventId);
            if (raced != null) {
                return duplicateResult(raced, payloadHash);
            }
            throw e;
        }
        processEvent(event.getId());
        EventIngest finalEvent = eventMapper.findById(event.getId());
        return resultView(finalEvent, false);
    }

    /** Deterministic processing; safe to call again for RECEIVED or FAILED events. */
    public EventDetailView processEvent(Long eventId) {
        synchronized (processLock) {
            EventIngest event = eventMapper.findById(eventId);
            if (event == null) {
                throw new BizException(ErrorCode.EVENT_NOT_FOUND, "事件不存在");
            }
            EventServiceMapping mapping = mappingMapper.findByServiceName(event.getServiceName());
            boolean mapped = mapping != null && Boolean.TRUE.equals(mapping.getEnabled());
            EventTicketRules.Decision decision = rules.decide(
                    event.getSeverity(), event.getEventType(), event.getErrorType(), mapped);
            try {
                if (decision.createTicket()) {
                    EventIngest candidate = eventMapper.findActiveMergeCandidate(
                            event.getMergeKey(), LocalDateTime.now().minusSeconds(MERGE_WINDOW_SECONDS));
                    if (candidate != null && candidate.getId() != null && !candidate.getId().equals(eventId)) {
                        eventMapper.incrementMergeCount(candidate.getId());
                        EventIngest refreshed = eventMapper.findById(candidate.getId());
                        event.setStatus(EventTicketRules.STATUS_MERGED);
                        event.setPrimaryEventId(candidate.getId());
                        event.setTicketId(candidate.getTicketId());
                        event.setMergeCount(refreshed == null || refreshed.getMergeCount() == null
                                ? 2 : refreshed.getMergeCount());
                        event.setDecisionReason("5 分钟窗口内同服务同指纹合并到主事件 #" + candidate.getId()
                                + "，不重复建单");
                        eventMapper.updateDecision(event);
                    } else {
                        TicketDetailView ticket = ticketService.createTicketFromEvent(
                                ticketRequest(event, mapping, decision), event.getErrorFingerprint());
                        event.setStatus(EventTicketRules.STATUS_TICKET_CREATED);
                        event.setTicketId(ticket.id());
                        event.setMergeCount(1);
                        event.setDecisionReason(decision.decisionReason());
                        eventMapper.updateDecision(event);
                    }
                } else {
                    event.setStatus(decision.status());
                    event.setDecisionReason(decision.decisionReason());
                    event.setMergeCount(1);
                    eventMapper.updateDecision(event);
                }
            } catch (RuntimeException e) {
                String code = e instanceof BizException biz ? biz.errorCode().name() : "EVENT_PROCESS_FAILED";
                String safeMessage = textProcessor.sanitizeSingleLine(e.getMessage(), 300);
                eventMapper.markFailed(eventId, code, safeMessage == null ? code : safeMessage);
                log.warn("Event {} processing failed: {}", eventId, code);
            }
            return getEvent(eventId);
        }
    }

    public EventDetailView retry(Long eventId) {
        EventIngest event = eventMapper.findById(eventId);
        if (event == null) {
            throw new BizException(ErrorCode.EVENT_NOT_FOUND, "事件不存在");
        }
        if (!EventTicketRules.STATUS_FAILED.equals(event.getStatus())
                || (event.getRetryCount() != null && event.getRetryCount() >= MAX_RETRIES)) {
            throw new BizException(ErrorCode.EVENT_NOT_RETRYABLE, "仅可重试失败次数未达上限的 FAILED 事件");
        }
        eventMapper.markRetrying(eventId);
        return processEvent(eventId);
    }

    @Scheduled(fixedDelayString = "${repopilot.event.retry-interval-ms:5000}")
    public void scheduledRetry() {
        try {
            List<EventIngest> retryable = eventMapper.findRetryable(MAX_RETRIES, RETRY_BATCH);
            int attempted = 0;
            for (EventIngest event : retryable) {
                if (event.getId() == null) {
                    continue;
                }
                if (eventMapper.markRetrying(event.getId()) > 0) {
                    processEvent(event.getId());
                    attempted++;
                }
            }
            if (attempted > 0) {
                log.info("Event retry worker attempted {} event(s)", attempted);
            }
        } catch (Exception e) {
            log.warn("Event retry worker failed: {}", e.getClass().getSimpleName());
        }
    }

    public EventDetailView getEvent(Long id) {
        return detailView(requireEvent(id));
    }

    public PageView<EventSummaryView> listEvents(String status, String serviceName, String severity,
                                                 Long ticketId, String keyword, int page, int size) {
        if (page < 1) {
            throw invalid("参数 page 必须 >= 1");
        }
        if (size < 1 || size > LIST_MAX_PAGE_SIZE) {
            throw invalid("参数 size 必须在 1 到 " + LIST_MAX_PAGE_SIZE + " 之间");
        }
        String statusFilter = textProcessor.sanitizeSingleLine(status, 24);
        String serviceFilter = textProcessor.sanitizeSingleLine(serviceName, 100);
        String severityFilter = textProcessor.sanitizeSingleLine(severity, 16);
        String keywordFilter = textProcessor.sanitizeSingleLine(keyword, 100);
        if (statusFilter != null && statusFilter.isBlank()) statusFilter = null;
        if (serviceFilter != null && serviceFilter.isBlank()) serviceFilter = null;
        if (severityFilter != null && severityFilter.isBlank()) severityFilter = null;
        if (keywordFilter != null && keywordFilter.isBlank()) keywordFilter = null;
        if (statusFilter != null && !List.of(EventTicketRules.STATUS_RECEIVED, EventTicketRules.STATUS_TICKET_CREATED,
                EventTicketRules.STATUS_MERGED, EventTicketRules.STATUS_NOISE, EventTicketRules.STATUS_UNMAPPED,
                EventTicketRules.STATUS_FAILED).contains(statusFilter)) {
            throw invalid("参数 status 不合法：" + statusFilter);
        }
        long offset = (long) (page - 1) * size;
        long total = eventMapper.countPage(statusFilter, serviceFilter, severityFilter, ticketId, keywordFilter);
        List<EventSummaryView> items = new ArrayList<>();
        for (EventIngest row : eventMapper.findPage(statusFilter, serviceFilter, severityFilter,
                ticketId, keywordFilter, offset, size)) {
            items.add(summaryView(row));
        }
        return PageView.of(items, total, page, size);
    }

    public List<EventServiceMappingView> listMappings() {
        List<EventServiceMappingView> views = new ArrayList<>();
        for (EventServiceMapping mapping : mappingMapper.findAll()) {
            views.add(mappingView(mapping));
        }
        return views;
    }

    public EventServiceMappingView upsertMapping(UpsertEventServiceMappingRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String operator = textProcessor.requireActor(request.operator(), "操作者 operator");
        String service = textProcessor.requireText(request.serviceName(), "serviceName", 100);
        if (!SERVICE_NAME.matcher(service).matches()) {
            throw invalid("参数 serviceName 仅允许字母、数字、点、下划线和连字符");
        }
        if (request.repositoryId() == null) {
            throw invalid("参数 repositoryId 不能为空");
        }
        RepositoryEntity repository = repositoryMapper.findById(request.repositoryId());
        if (repository == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "仓库不存在");
        }
        Long snapshotId = request.snapshotId();
        if (snapshotId != null) {
            RepositorySnapshot snapshot = snapshotMapper.findById(snapshotId);
            if (snapshot == null || !request.repositoryId().equals(snapshot.getRepositoryId())) {
                throw invalid("快照不存在或不属于所选仓库");
            }
        }
        boolean enabled = request.enabled() == null || request.enabled();
        EventServiceMapping existing = mappingMapper.findByServiceName(service);
        if (existing == null) {
            EventServiceMapping created = new EventServiceMapping();
            created.setServiceName(service);
            created.setRepositoryId(request.repositoryId());
            created.setSnapshotId(snapshotId);
            created.setEnabled(enabled);
            created.setCreatedBy(operator);
            created.setUpdatedBy(operator);
            try {
                mappingMapper.insert(created);
            } catch (DuplicateKeyException e) {
                existing = mappingMapper.findByServiceName(service);
            }
            if (existing == null) {
                EventServiceMapping saved = mappingMapper.findByServiceName(service);
                return mappingView(saved == null ? created : saved);
            }
        }
        mappingMapper.update(existing.getId(), request.repositoryId(), snapshotId, enabled, operator);
        EventServiceMapping saved = mappingMapper.findById(existing.getId());
        return mappingView(saved == null ? existing : saved);
    }

    private EventIngest requireEvent(Long id) {
        if (id == null) {
            throw new BizException(ErrorCode.EVENT_NOT_FOUND, "事件不存在");
        }
        EventIngest event = eventMapper.findById(id);
        if (event == null) {
            throw new BizException(ErrorCode.EVENT_NOT_FOUND, "事件不存在");
        }
        return event;
    }

    private IngestEventResultView duplicateResult(EventIngest existing, String payloadHash) {
        if (!payloadHash.equals(existing.getPayloadHash())) {
            throw new BizException(ErrorCode.EVENT_PAYLOAD_CONFLICT,
                    "相同 eventId 对应不同 payload，拒绝覆盖历史事件");
        }
        return resultView(existing, true);
    }

    private IngestEventResultView resultView(EventIngest event, boolean duplicated) {
        String ticketNo = null;
        if (event.getTicketId() != null) {
            BugTicket ticket = ticketMapper.findById(event.getTicketId());
            if (ticket != null) {
                ticketNo = ticket.getTicketNo();
            }
        }
        return new IngestEventResultView(event.getId(), event.getEventId(), event.getStatus(), duplicated,
                event.getTicketId(), ticketNo, event.getPrimaryEventId(),
                event.getMergeCount() == null ? 1 : event.getMergeCount(), event.getErrorFingerprint(),
                event.getDecisionReason(), Boolean.TRUE.equals(event.getRedactionApplied()));
    }

    private CreateTicketRequest ticketRequest(EventIngest event, EventServiceMapping mapping,
                                              EventTicketRules.Decision decision) {
        String stackNote = "ANOMALY".equals(event.getFingerprintSource())
                ? "指纹来源：业务异常指纹（非堆栈指纹）"
                : "指纹来源：堆栈指纹";
        String description = "[事件接入中心自动创建（零 LLM 规则判定）] 来源事件 #" + event.getId()
                + " / eventId=" + event.getEventId()
                + "\n服务: " + event.getServiceName()
                + "\nTraceId: " + (event.getTraceId() == null ? "无" : event.getTraceId())
                + "\n" + stackNote
                + "\n" + (event.getDescription() == null ? "" : event.getDescription());
        return new CreateTicketRequest(mapping.getRepositoryId(), mapping.getSnapshotId(), null,
                event.getTitle(), textProcessor.truncate(description, TicketService.DESCRIPTION_MAX_CHARS),
                decision.priority(), decision.bugType(), event.getStackLog(), event.getTraceId(),
                event.getEnvironment(), EventTicketRules.TICKET_REPORTER, null);
    }

    private EventSummaryView summaryView(EventIngest e) {
        return new EventSummaryView(e.getId(), e.getEventId(), e.getServiceName(), e.getSeverity(),
                e.getEventType(), e.getErrorType(), e.getErrorFingerprint(), e.getTraceId(), e.getStatus(),
                e.getDecisionReason(), e.getMergeCount() == null ? 1 : e.getMergeCount(),
                e.getPrimaryEventId(), e.getTicketId(), Boolean.TRUE.equals(e.getRedactionApplied()),
                e.getCreatedAt());
    }

    private EventDetailView detailView(EventIngest e) {
        return new EventDetailView(e.getId(), e.getEventId(), e.getPayloadHash(), e.getServiceName(),
                e.getSeverity(), e.getEventType(), e.getErrorType(), e.getAnomalyCode(),
                e.getErrorFingerprint(), e.getFingerprintSource(), e.getMergeKey(),
                e.getTraceId(), e.getEnvironment(), e.getOccurredAt(), e.getTitle(), e.getDescription(),
                e.getStackLog(), e.getBusinessContextJson(), Boolean.TRUE.equals(e.getRedactionApplied()),
                e.getStatus(), e.getDecisionReason(), e.getPrimaryEventId(), e.getTicketId(),
                e.getMergeCount() == null ? 1 : e.getMergeCount(),
                e.getRetryCount() == null ? 0 : e.getRetryCount(), e.getLastErrorCode(),
                e.getLastErrorMessage(), e.getCreatedAt(), e.getUpdatedAt());
    }

    private EventServiceMappingView mappingView(EventServiceMapping m) {
        RepositoryEntity repo = repositoryMapper.findById(m.getRepositoryId());
        RepositorySnapshot snapshot = m.getSnapshotId() == null ? null : snapshotMapper.findById(m.getSnapshotId());
        return new EventServiceMappingView(m.getId(), m.getServiceName(), m.getRepositoryId(),
                repo == null ? null : repo.getFullName(), m.getSnapshotId(),
                snapshot == null ? null : snapshot.getCommitSha(), Boolean.TRUE.equals(m.getEnabled()),
                m.getCreatedBy(), m.getUpdatedBy(), m.getCreatedAt(), m.getUpdatedAt());
    }

    /**
     * Recursively normalizes businessContext (sorted keys, cleaned strings, masked sensitive keys)
     * so nested maps/lists are sanitized consistently before persistence and hashing.
     */
    private Map<String, Object> canonicalContext(Map<String, Object> context,
                                                 java.util.concurrent.atomic.AtomicBoolean redacted) {
        if (context == null || context.isEmpty()) {
            return null;
        }
        Map<String, Object> sorted = new TreeMap<>();
        for (Map.Entry<String, Object> entry : context.entrySet()) {
            String key = textProcessor.clean(entry.getKey());
            if (key == null || key.isBlank() || key.length() > 100) {
                throw invalid("businessContext 键名不合法或超过 100 字符");
            }
            sorted.put(key, canonicalValue(key, entry.getValue(), redacted));
        }
        return sorted;
    }

    private Object canonicalValue(String key, Object value,
                                  java.util.concurrent.atomic.AtomicBoolean redacted) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> nested = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String childKey = textProcessor.clean(String.valueOf(entry.getKey()));
                if (childKey == null || childKey.isBlank() || childKey.length() > 100) {
                    throw invalid("businessContext 嵌套键名不合法或超过 100 字符");
                }
                nested.put(childKey, canonicalValue(childKey, entry.getValue(), redacted));
            }
            return nested;
        }
        if (value instanceof List<?> list) {
            List<Object> normalized = new ArrayList<>();
            for (Object item : list) {
                normalized.add(canonicalValue(key, item, redacted));
            }
            return normalized;
        }
        if (value instanceof String s) {
            String cleaned = textProcessor.clean(s);
            if (SENSITIVE_CONTEXT_KEY.matcher(key == null ? "" : key).matches()) {
                String masked = SecretScanner.maskValue(cleaned, 120);
                if (!masked.equals(cleaned)) {
                    redacted.set(true);
                }
                return masked;
            }
            return cleaned;
        }
        return value;
    }

    private String writeJson(Object value) {
        try {
            String json = objectMapper.writeValueAsString(value);
            if (json.length() > CONTEXT_MAX) {
                throw invalid("businessContext 序列化后超过 " + CONTEXT_MAX + " 字符");
            }
            return json;
        } catch (JsonProcessingException e) {
            throw invalid("businessContext 无法序列化为 JSON");
        }
    }

    private String payloadHash(IngestEventRequest request, Map<String, Object> canonicalContext) {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("serviceName", textProcessor.clean(request.serviceName()));
        canonical.put("severity", textProcessor.clean(request.severity()));
        canonical.put("eventType", textProcessor.clean(request.eventType()));
        canonical.put("errorType", textProcessor.clean(request.errorType()));
        canonical.put("anomalyCode", textProcessor.clean(request.anomalyCode()));
        canonical.put("traceId", textProcessor.clean(request.traceId()));
        canonical.put("environment", textProcessor.clean(request.environment()));
        canonical.put("title", textProcessor.clean(request.title()));
        canonical.put("message", textProcessor.clean(request.message()));
        canonical.put("stack", textProcessor.clean(request.stack()));
        canonical.put("businessContext", canonicalContext);
        try {
            return rules.sha256Hex(objectMapper.writeValueAsString(canonical));
        } catch (JsonProcessingException e) {
            throw invalid("payload 无法规范化");
        }
    }

    private LocalDateTime parseOccurredAt(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(textProcessor.sanitizeSingleLine(raw, 40));
        } catch (DateTimeParseException e) {
            throw invalid("occurredAt 必须为 ISO 本地时间格式 yyyy-MM-ddTHH:mm:ss");
        }
    }

    private String requirePattern(String raw, String label, Pattern pattern) {
        String value = textProcessor.sanitizeSingleLine(raw, 128);
        if (value == null || !pattern.matcher(value).matches()) {
            throw invalid("参数 " + label + " 不合法或为空");
        }
        return value;
    }

    private String requireEnum(String raw, String label, java.util.Set<String> allowed) {
        String value = textProcessor.sanitizeSingleLine(raw, 32);
        if (value == null || !allowed.contains(value)) {
            throw invalid("参数 " + label + " 必须是 " + allowed + " 之一");
        }
        return value;
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_PARAMETER, message);
    }
}
