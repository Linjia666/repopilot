package com.lin.repopilot.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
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
import com.lin.repopilot.model.dto.RuntimeEvidenceBundleView;
import com.lin.repopilot.model.dto.RuntimeEvidenceCitationView;
import com.lin.repopilot.model.dto.RuntimeLogInput;
import com.lin.repopilot.model.dto.RuntimeLogView;
import com.lin.repopilot.model.dto.RuntimePullRequest;
import com.lin.repopilot.model.dto.RuntimeQueryResultView;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.RuntimeBusinessRecord;
import com.lin.repopilot.model.entity.RuntimeEvidenceCitation;
import com.lin.repopilot.model.entity.RuntimeLogEntry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Phase 14 runtime evidence center. Ingests sanitized logs and whitelisted business-record snapshots
 * from business services, exposes bounded read-only queries to the investigation agent, and never
 * connects to a business database or executes arbitrary SQL/commands.
 */
@Service
public class RuntimeEvidenceService {

    private static final Logger log = LoggerFactory.getLogger(RuntimeEvidenceService.class);

    public static final String SOURCE_LOGS = "runtime_log_entry";
    public static final String SOURCE_BUSINESS_RECORDS = "runtime_business_record";
    public static final int MAX_BATCH_ENTRIES = 100;
    public static final int MAX_BATCH_CHARS = 256 * 1024;
    public static final int MAX_MESSAGE_CHARS = 4000;
    public static final int MAX_DATA_JSON_CHARS = 8000;
    public static final int MAX_QUERY_LIMIT = 200;
    public static final int MAX_TOOL_LIMIT = 100;
    public static final int MAX_PULL_ROWS = 100;
    public static final Set<String> LEVELS = Set.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR", "FATAL");
    public static final Set<String> RECORD_TYPES = Set.of("ORDER", "PAYMENT", "NOTIFY_RECORD", "LEDGER_ENTRY");
    public static final Pattern ID_PATTERN = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
    public static final Pattern ORDER_ID_PATTERN = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Pattern SENSITIVE_KEY = Pattern.compile(
            "(?i).*(password|passwd|pwd|secret|token|api[_-]?key|access[_-]?key|credential|authorization).*");
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS");
    private static final DateTimeFormatter DISPLAY_TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final RuntimeLogMapper logMapper;
    private final RuntimeBusinessRecordMapper recordMapper;
    private final RuntimeEvidenceCitationMapper citationMapper;
    private final TicketInvestigationMapper ticketInvestigationMapper;
    private final BugTicketMapper ticketMapper;
    private final EventIngestAuth ingestAuth;
    private final TicketTextProcessor textProcessor;
    private final ObjectMapper objectMapper;
    private final int retentionDays;
    private final String pullBaseUrl;
    private final HttpClient httpClient;

    public RuntimeEvidenceService(RuntimeLogMapper logMapper, RuntimeBusinessRecordMapper recordMapper,
                                  RuntimeEvidenceCitationMapper citationMapper,
                                  TicketInvestigationMapper ticketInvestigationMapper,
                                  BugTicketMapper ticketMapper, EventIngestAuth ingestAuth,
                                  TicketTextProcessor textProcessor, ObjectMapper objectMapper,
                                  @Value("${REPOPILOT_RUNTIME_RETENTION_DAYS:7}") int retentionDays,
                                  @Value("${REPOPILOT_RUNTIME_PULL_URL:}") String pullBaseUrl) {
        this.logMapper = logMapper;
        this.recordMapper = recordMapper;
        this.citationMapper = citationMapper;
        this.ticketInvestigationMapper = ticketInvestigationMapper;
        this.ticketMapper = ticketMapper;
        this.ingestAuth = ingestAuth;
        this.textProcessor = textProcessor;
        this.objectMapper = objectMapper;
        this.retentionDays = retentionDays > 0 ? Math.min(retentionDays, 90) : 7;
        String url = pullBaseUrl == null ? "" : pullBaseUrl.trim();
        this.pullBaseUrl = url.isEmpty() ? "http://127.0.0.1:8090" : url;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public BatchIngestResultView ingestLogs(String presentedToken, IngestRuntimeLogRequest request) {
        ingestAuth.require(presentedToken);
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String serviceName = requireServiceName(request.serviceName());
        if (request.entries() == null || request.entries().isEmpty()) {
            throw invalid("entries 不能为空");
        }
        if (request.entries().size() > MAX_BATCH_ENTRIES) {
            throw invalid("单批日志不能超过 " + MAX_BATCH_ENTRIES + " 条");
        }
        checkBatchSize(request);
        int accepted = 0;
        int duplicates = 0;
        int rejected = 0;
        int redacted = 0;
        List<String> errors = new ArrayList<>();
        LocalDateTime retentionUntil = LocalDateTime.now().plusDays(retentionDays);
        for (int i = 0; i < request.entries().size(); i++) {
            RuntimeLogInput input = request.entries().get(i);
            try {
                String logId = requireId(input == null ? null : input.logId(), "logId");
                String traceId = optionalId(input.traceId(), "traceId");
                String level = requireLevel(input.level());
                String eventName = optionalText(input.eventName(), "eventName", 100);
                String rawMessage = input.message() == null ? "" : input.message();
                String cleaned = textProcessor.clean(rawMessage);
                boolean hadSecret = textProcessor.containsRedactableSecret(rawMessage);
                String message = textProcessor.redactStored(cleaned);
                if (message.length() > MAX_MESSAGE_CHARS) {
                    message = message.substring(0, MAX_MESSAGE_CHARS);
                }
                boolean redactionApplied = hadSecret || !message.equals(cleaned);
                String payloadHash = sha256(logId + "|" + serviceName + "|" + traceId + "|" + level + "|"
                        + eventName + "|" + message + "|" + input.occurredAt());
                RuntimeLogEntry entry = new RuntimeLogEntry();
                entry.setLogId(logId);
                entry.setServiceName(serviceName);
                entry.setTraceId(traceId);
                entry.setLevel(level);
                entry.setEventName(eventName);
                entry.setMessage(message);
                entry.setOccurredAt(parseTimestamp(input.occurredAt()));
                entry.setSource("UPLOAD");
                entry.setPayloadHash(payloadHash);
                entry.setRedactionApplied(redactionApplied);
                entry.setRetentionUntil(retentionUntil);
                int inserted = logMapper.insertIgnore(entry);
                if (inserted == 1) {
                    accepted++;
                    if (redactionApplied) {
                        redacted++;
                    }
                } else {
                    duplicates++;
                }
            } catch (BizException e) {
                rejected++;
                if (errors.size() < 10) {
                    errors.add("entries[" + i + "]: " + e.getMessage());
                }
            }
        }
        return new BatchIngestResultView(accepted, duplicates, rejected, redacted, errors);
    }

    public BatchIngestResultView ingestBusinessRecords(String presentedToken,
                                                       IngestRuntimeRecordRequest request) {
        ingestAuth.require(presentedToken);
        return ingestBusinessRecordsInternal(request);
    }

    private BatchIngestResultView ingestBusinessRecordsInternal(IngestRuntimeRecordRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String serviceName = requireServiceName(request.serviceName());
        if (request.records() == null || request.records().isEmpty()) {
            throw invalid("records 不能为空");
        }
        if (request.records().size() > MAX_BATCH_ENTRIES) {
            throw invalid("单批业务记录不能超过 " + MAX_BATCH_ENTRIES + " 条");
        }
        checkBatchSize(request);
        for (RuntimeBusinessRecordInput candidate : request.records()) {
            if (candidate != null) {
                requireRecordType(candidate.recordType());
            }
        }
        int accepted = 0;
        int duplicates = 0;
        int rejected = 0;
        int redacted = 0;
        List<String> errors = new ArrayList<>();
        LocalDateTime retentionUntil = LocalDateTime.now().plusDays(retentionDays);
        for (int i = 0; i < request.records().size(); i++) {
            RuntimeBusinessRecordInput input = request.records().get(i);
            try {
                if (input == null) {
                    throw invalid("记录不能为空");
                }
                String recordType = requireRecordType(input.recordType());
                String recordKey = requireKey(input.recordKey(), "recordKey", 128);
                String traceId = optionalId(input.traceId(), "traceId");
                AtomicBoolean contextRedacted = new AtomicBoolean(false);
                Map<String, Object> canonical = canonicalContext(input.data(), contextRedacted);
                String dataJson = objectMapper.writeValueAsString(canonical == null ? Map.of() : canonical);
                boolean secretInJson = textProcessor.containsRedactableSecret(dataJson);
                dataJson = textProcessor.redactStored(dataJson);
                if (dataJson.length() > MAX_DATA_JSON_CHARS) {
                    dataJson = dataJson.substring(0, MAX_DATA_JSON_CHARS);
                }
                boolean redactionApplied = contextRedacted.get() || secretInJson;
                String payloadHash = sha256(serviceName + "|" + recordType + "|" + recordKey + "|" + traceId + "|" + dataJson);
                RuntimeBusinessRecord record = new RuntimeBusinessRecord();
                record.setServiceName(serviceName);
                record.setRecordType(recordType);
                record.setRecordKey(recordKey);
                record.setTraceId(traceId);
                record.setOccurredAt(parseTimestamp(input.occurredAt()));
                record.setDataJson(dataJson);
                record.setRedactionApplied(redactionApplied);
                record.setPayloadHash(payloadHash);
                record.setRetentionUntil(retentionUntil);
                int inserted = recordMapper.insertIgnore(record);
                if (inserted == 1) {
                    accepted++;
                    if (redactionApplied) {
                        redacted++;
                    }
                } else {
                    duplicates++;
                }
            } catch (BizException | com.fasterxml.jackson.core.JsonProcessingException e) {
                rejected++;
                if (errors.size() < 10) {
                    errors.add("records[" + i + "]: " + e.getMessage());
                }
            }
        }
        return new BatchIngestResultView(accepted, duplicates, rejected, redacted, errors);
    }

    /** Whitelisted deterministic GET templates against a configured service; never arbitrary SQL. */
    public BatchIngestResultView pullOrderSnapshot(String presentedToken, RuntimePullRequest request) {
        ingestAuth.require(presentedToken);
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String serviceName = requireServiceName(request.serviceName());
        String orderId = request.orderId() == null ? "" : request.orderId().trim();
        if (!ORDER_ID_PATTERN.matcher(orderId).matches() || orderId.contains("..")) {
            throw new BizException(ErrorCode.RUNTIME_QUERY_NOT_ALLOWED, "orderId 只允许 [A-Za-z0-9._-]{1,64}");
        }
        String base = pullBaseUrl.replaceAll("/+$", "");
        List<RuntimeBusinessRecordInput> collected = new ArrayList<>();
        collected.add(fetchRecord(base + "/api/orders/" + orderId, "ORDER", orderId));
        collected.addAll(fetchList(base + "/api/orders/" + orderId + "/payments", "PAYMENT", "orderId", orderId));
        collected.addAll(fetchList(base + "/api/notifies?orderId=" + orderId, "NOTIFY_RECORD", "orderId", orderId));
        collected.addAll(fetchList(base + "/api/accounts/ledger?orderId=" + orderId,
                "LEDGER_ENTRY", "orderId", orderId));
        return ingestBusinessRecordsInternal(new IngestRuntimeRecordRequest(serviceName, collected));
    }

    public RuntimeQueryResultView<RuntimeLogView> queryLogs(String traceId, String serviceName, String level,
                                                            String from, String to, Integer limit) {
        int effectiveLimit = boundedLimit(limit, MAX_QUERY_LIMIT);
        String safeTrace = optionalId(traceId, "traceId");
        String safeService = optionalText(serviceName, "serviceName", 100);
        String safeLevel = level == null || level.isBlank() ? null
                : level.trim().toUpperCase(Locale.ROOT);
        if (safeLevel != null && !LEVELS.contains(safeLevel)) {
            throw new BizException(ErrorCode.RUNTIME_QUERY_NOT_ALLOWED, "不支持的日志级别：" + safeLevel);
        }
        LocalDateTime fromTs = parseTimestamp(from);
        LocalDateTime toTs = parseTimestamp(to);
        List<RuntimeLogEntry> rows = logMapper.query(safeTrace, safeService, safeLevel, fromTs, toTs,
                effectiveLimit + 1);
        boolean truncated = rows.size() > effectiveLimit;
        List<RuntimeLogEntry> items = truncated ? rows.subList(0, effectiveLimit) : rows;
        String queriedAt = nowText();
        List<RuntimeLogView> views = new ArrayList<>();
        for (RuntimeLogEntry row : items) {
            views.add(new RuntimeLogView(row.getLogId(), row.getServiceName(), row.getTraceId(), row.getLevel(),
                    row.getEventName(), row.getMessage(), fmt(row.getOccurredAt()), fmt(row.getReceivedAt()),
                    row.getSource(), Boolean.TRUE.equals(row.getRedactionApplied()), queriedAt));
        }
        return new RuntimeQueryResultView<>(SOURCE_LOGS, effectiveLimit, truncated, queriedAt, views);
    }

    public RuntimeQueryResultView<RuntimeBusinessRecordView> queryBusinessRecords(String serviceName,
                                                                                  String recordType,
                                                                                  String recordKey,
                                                                                  String traceId,
                                                                                  Integer limit) {
        int effectiveLimit = boundedLimit(limit, MAX_QUERY_LIMIT);
        String safeService = optionalText(serviceName, "serviceName", 100);
        String safeType = recordType == null || recordType.isBlank() ? null : requireRecordType(recordType);
        String safeKey = optionalKey(recordKey, "recordKey", 128);
        String safeTrace = optionalId(traceId, "traceId");
        List<RuntimeBusinessRecord> rows = recordMapper.query(safeService, safeType, safeKey, safeTrace,
                effectiveLimit + 1);
        boolean truncated = rows.size() > effectiveLimit;
        List<RuntimeBusinessRecord> items = truncated ? rows.subList(0, effectiveLimit) : rows;
        String queriedAt = nowText();
        List<RuntimeBusinessRecordView> views = new ArrayList<>();
        for (RuntimeBusinessRecord row : items) {
            views.add(new RuntimeBusinessRecordView(row.getId(), row.getServiceName(), row.getRecordType(),
                    row.getRecordKey(), row.getTraceId(), fmt(row.getOccurredAt()), fmt(row.getCapturedAt()),
                    row.getDataJson(), Boolean.TRUE.equals(row.getRedactionApplied()), queriedAt));
        }
        return new RuntimeQueryResultView<>(SOURCE_BUSINESS_RECORDS, effectiveLimit, truncated, queriedAt, views);
    }

    /** Tool entry point: strictly bounded, trace-scoped, visible source and query timestamp. */
    public String toolQueryLogs(Map<String, Object> args) {
        String traceId = requireToolString(args, "traceId", 128);
        String serviceName = optionalToolString(args, "serviceName", 100);
        String level = optionalToolString(args, "level", 16);
        String from = optionalToolString(args, "from", 40);
        String to = optionalToolString(args, "to", 40);
        int limit = optionalToolInt(args, "limit", 50);
        if (limit < 1 || limit > MAX_TOOL_LIMIT) {
            throw invalid("limit 必须在 1-" + MAX_TOOL_LIMIT + " 之间");
        }
        return writeJson(queryLogs(traceId, serviceName, level, from, to, limit));
    }

    /** Tool entry point: whitelisted record types, optional exact key or trace-scoped lookup. */
    public String toolQueryBusinessRecord(Map<String, Object> args) {
        String recordType = optionalToolString(args, "recordType", 32);
        String recordKey = optionalToolString(args, "recordKey", 128);
        String serviceName = optionalToolString(args, "serviceName", 100);
        String traceId = optionalToolString(args, "traceId", 128);
        if (recordKey == null && traceId == null) {
            throw invalid("traceId 与 recordKey 至少提供一个");
        }
        int limit = optionalToolInt(args, "limit", 50);
        if (limit < 1 || limit > MAX_TOOL_LIMIT) {
            throw invalid("limit 必须在 1-" + MAX_TOOL_LIMIT + " 之间");
        }
        return writeJson(queryBusinessRecords(serviceName, recordType, recordKey, traceId, limit));
    }

    public RuntimeLogEntry findLogByLogId(String logId) {
        return logId == null || logId.isBlank() ? null : logMapper.findByLogId(logId.trim());
    }

    public RuntimeBusinessRecord findRecordById(Long id) {
        return id == null ? null : recordMapper.findById(id);
    }

    public RuntimeEvidenceBundleView getRuntimeEvidenceForTask(Long taskId) {
        if (taskId == null) {
            throw new BizException(ErrorCode.RUNTIME_EVIDENCE_NOT_FOUND, "任务不存在");
        }
        List<RuntimeEvidenceCitation> citations = citationMapper.findByTaskId(taskId);
        return buildBundle(taskId, null, citations);
    }

    public RuntimeEvidenceBundleView getRuntimeEvidenceForTicket(Long ticketId) {
        BugTicket ticket = ticketMapper.findById(ticketId);
        Long taskId = ticketInvestigationMapper.findLatestByTicketId(ticketId) == null
                ? null : ticketInvestigationMapper.findLatestByTicketId(ticketId).getInvestigationTaskId();
        List<RuntimeEvidenceCitation> citations = taskId == null
                ? List.of() : citationMapper.findByTaskId(taskId);
        String traceId = ticket == null ? null : ticket.getTraceId();
        RuntimeEvidenceBundleView bundle = buildBundle(taskId, ticketId, citations);
        if (traceId != null && bundle.logs().isEmpty() && bundle.records().isEmpty()) {
            List<RuntimeLogView> logs = queryLogs(traceId, null, null, null, null, 50).items();
            return new RuntimeEvidenceBundleView(bundle.taskId(), ticketId, traceId, bundle.accepted(),
                    bundle.rejected(), logs, bundle.records(), bundle.queriedAt());
        }
        return bundle;
    }

    @Scheduled(fixedDelayString = "${repopilot.runtime.cleanup-interval-ms:600000}")
    public void cleanupExpired() {
        int deletedLogs = logMapper.deleteExpired(LocalDateTime.now(), 200);
        int deletedRecords = recordMapper.deleteExpired(LocalDateTime.now(), 200);
        if (deletedLogs + deletedRecords > 0) {
            log.info("Runtime evidence retention cleanup removed logs={} records={} (retentionDays={})",
                    deletedLogs, deletedRecords, retentionDays);
        }
    }

    private RuntimeEvidenceBundleView buildBundle(Long taskId, Long ticketId,
                                                   List<RuntimeEvidenceCitation> citations) {
        List<RuntimeEvidenceCitationView> accepted = new ArrayList<>();
        List<RuntimeEvidenceCitationView> rejected = new ArrayList<>();
        List<RuntimeLogView> logs = new ArrayList<>();
        List<RuntimeBusinessRecordView> records = new ArrayList<>();
        String queriedAt = nowText();
        String traceId = null;
        for (RuntimeEvidenceCitation c : citations) {
            RuntimeEvidenceCitationView view = new RuntimeEvidenceCitationView(c.getId(), c.getTaskId(),
                    c.getCitationType(), c.getSourceId(), c.getTraceId(), c.getRecordKey(), c.getNote(),
                    fmt(c.getQueriedAt()), fmt(c.getVerifiedAt()), c.getStatus(), c.getRejectReason());
            if ("ACCEPTED".equals(c.getStatus())) {
                accepted.add(view);
                if (traceId == null && c.getTraceId() != null) {
                    traceId = c.getTraceId();
                }
                if ("LOG".equals(c.getCitationType())) {
                    RuntimeLogEntry entry = findLogByLogId(c.getSourceId());
                    if (entry != null) {
                        logs.add(new RuntimeLogView(entry.getLogId(), entry.getServiceName(), entry.getTraceId(),
                                entry.getLevel(), entry.getEventName(), entry.getMessage(), fmt(entry.getOccurredAt()),
                                fmt(entry.getReceivedAt()), entry.getSource(),
                                Boolean.TRUE.equals(entry.getRedactionApplied()), queriedAt));
                    }
                } else {
                    RuntimeBusinessRecord record = findRecordById(parseLongOrNull(c.getSourceId()));
                    if (record != null) {
                        records.add(new RuntimeBusinessRecordView(record.getId(), record.getServiceName(),
                                record.getRecordType(), record.getRecordKey(), record.getTraceId(),
                                fmt(record.getOccurredAt()), fmt(record.getCapturedAt()), record.getDataJson(),
                                Boolean.TRUE.equals(record.getRedactionApplied()), queriedAt));
                    }
                }
            } else {
                rejected.add(view);
            }
        }
        return new RuntimeEvidenceBundleView(taskId, ticketId, traceId, accepted, rejected, logs, records, queriedAt);
    }

    private RuntimeBusinessRecordInput fetchRecord(String url, String type, String recordKey) {
        String body = httpGet(url);
        JsonNode envelope = readTree(body);
        JsonNode node = envelope.has("data") && envelope.get("data").isObject()
                ? envelope.get("data") : envelope;
        Map<String, Object> data = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            data.put(entry.getKey(), scalar(entry.getValue()));
        }
        String traceId = data.get("traceId") == null ? null : String.valueOf(data.get("traceId"));
        return new RuntimeBusinessRecordInput(type, recordKey, traceId, null, data);
    }

    private List<RuntimeBusinessRecordInput> fetchList(String url, String type, String keyField, String orderScope) {
        String body = httpGet(url);
        JsonNode node = readTree(body);
        JsonNode array = node.isArray() ? node
                : (node.path("items").isArray() ? node.path("items") : node.path("data"));
        if (!array.isArray()) {
            return List.of();
        }
        int limit = Math.min(array.size(), MAX_PULL_ROWS);
        List<RuntimeBusinessRecordInput> result = new ArrayList<>();
        for (int i = 0; i < limit; i++) {
            JsonNode item = array.get(i);
            if (!item.isObject()) {
                continue;
            }
            // The example service may ignore query filters; never attribute another order's rows.
            if (item.hasNonNull("orderId") && !orderScope.equals(item.get("orderId").asText())) {
                continue;
            }
            Map<String, Object> data = new LinkedHashMap<>();
            Iterator<Map.Entry<String, JsonNode>> fields = item.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                data.put(entry.getKey(), scalar(entry.getValue()));
            }
            String idKey = item.hasNonNull("id") ? String.valueOf(item.get("id").asText())
                    : (item.hasNonNull("notifyId") ? item.get("notifyId").asText() : orderScope + "#" + (i + 1));
            String recordKey = keyField + ":" + orderScope + ":" + idKey;
            String traceId = data.get("traceId") == null ? null : String.valueOf(data.get("traceId"));
            result.add(new RuntimeBusinessRecordInput(type, recordKey, traceId, null, data));
        }
        return result;
    }

    private String httpGet(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .GET()
                    .timeout(Duration.ofSeconds(2))
                    .header("Accept", "application/json")
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(
                    StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new BizException(ErrorCode.RUNTIME_QUERY_NOT_ALLOWED,
                        "只读拉取返回 HTTP " + response.statusCode());
            }
            return response.body();
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.RUNTIME_QUERY_NOT_ALLOWED, "只读拉取失败：" + e.getClass().getSimpleName());
        }
    }

    private JsonNode readTree(String body) {
        try {
            return objectMapper.readTree(body == null ? "{}" : body);
        } catch (Exception e) {
            throw invalid("只读拉取返回内容不是合法 JSON");
        }
    }

    private static Object scalar(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            return node.asText();
        }
        if (node.isNumber()) {
            return node.numberValue();
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        return node.toString();
    }

    private Map<String, Object> canonicalContext(Map<String, Object> context, AtomicBoolean redacted) {
        if (context == null || context.isEmpty()) {
            return null;
        }
        Map<String, Object> sorted = new TreeMap<>();
        for (Map.Entry<String, Object> entry : context.entrySet()) {
            String key = textProcessor.clean(entry.getKey());
            if (key == null || key.isBlank() || key.length() > 100) {
                throw invalid("业务数据键名不合法或超过 100 字符");
            }
            sorted.put(key, canonicalValue(key, entry.getValue(), redacted));
        }
        return sorted;
    }

    private Object canonicalValue(String key, Object value, AtomicBoolean redacted) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> nested = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String childKey = textProcessor.clean(String.valueOf(entry.getKey()));
                if (childKey == null || childKey.isBlank() || childKey.length() > 100) {
                    throw invalid("业务数据嵌套键名不合法或超过 100 字符");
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
            if (SENSITIVE_KEY.matcher(key == null ? "" : key).matches()) {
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

    private void checkBatchSize(Object request) {
        try {
            if (objectMapper.writeValueAsString(request).length() > MAX_BATCH_CHARS) {
                throw invalid("单批上报大小不能超过 " + MAX_BATCH_CHARS + " 字符");
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw invalid("请求体无法序列化");
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize runtime evidence", e);
        }
    }

    private static String requireServiceName(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (!ID_PATTERN.matcher(value).matches() || value.length() > 100) {
            throw invalid("serviceName 只允许 [A-Za-z0-9._:-]{1,100}");
        }
        return value;
    }

    private static String requireId(String raw, String field) {
        String value = raw == null ? "" : raw.trim();
        if (!ID_PATTERN.matcher(value).matches()) {
            throw invalid(field + " 只允许 [A-Za-z0-9._:-]{1,128}");
        }
        return value;
    }

    private static String optionalId(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return requireId(raw, field);
    }

    private static String requireKey(String raw, String field, int max) {
        String value = optionalKey(raw, field, max);
        if (value == null) {
            throw invalid(field + " 不能为空");
        }
        return value;
    }

    private static String optionalKey(String raw, String field, int max) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        if (value.length() > max || value.contains("..") || !value.matches("[A-Za-z0-9._:&#@/-]+")) {
            throw invalid(field + " 含非法字符或超过 " + max + " 字符");
        }
        return value;
    }

    private static String optionalText(String raw, String field, int max) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        if (value.length() > max) {
            throw invalid(field + " 超过 " + max + " 字符");
        }
        return value;
    }

    private static String requireLevel(String raw) {
        String value = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        if (!LEVELS.contains(value)) {
            throw invalid("level 必须是 " + String.join("/", LEVELS) + " 之一");
        }
        return value;
    }

    private static String requireRecordType(String raw) {
        String value = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        if (!RECORD_TYPES.contains(value)) {
            throw new BizException(ErrorCode.RUNTIME_QUERY_NOT_ALLOWED,
                    "recordType 不在白名单中：" + String.join("/", RECORD_TYPES));
        }
        return value;
    }

    private static int boundedLimit(Integer limit, int max) {
        int value = limit == null ? 50 : limit;
        if (value < 1 || value > max) {
            throw invalid("limit 必须在 1-" + max + " 之间");
        }
        return value;
    }

    private static String requireToolString(Map<String, Object> args, String field, int max) {
        Object value = args.get(field);
        if (!(value instanceof String s) || s.isBlank() || s.trim().length() > max) {
            throw invalid("缺少必填参数或参数过长：" + field);
        }
        return s.trim();
    }

    private static String optionalToolString(Map<String, Object> args, String field, int max) {
        Object value = args.get(field);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String s) || s.trim().length() > max) {
            throw invalid("参数格式不合法：" + field);
        }
        return s.isBlank() ? null : s.trim();
    }

    private static int optionalToolInt(Map<String, Object> args, String field, int defaultValue) {
        Object value = args.get(field);
        if (value == null) {
            return defaultValue;
        }
        if (!(value instanceof Integer i)) {
            throw invalid("参数必须是整数：" + field);
        }
        return i;
    }

    private static LocalDateTime parseTimestamp(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim().replace(' ', 'T');
        try {
            return LocalDateTime.parse(value, TS);
        } catch (DateTimeParseException ignored) {
            try {
                return LocalDateTime.parse(value);
            } catch (DateTimeParseException e) {
                throw invalid("时间格式不合法：" + raw);
            }
        }
    }

    private static Long parseLongOrNull(String raw) {
        try {
            return raw == null ? null : Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String fmt(LocalDateTime value) {
        return value == null ? null : value.format(DISPLAY_TS);
    }

    private static String nowText() {
        return LocalDateTime.now().format(DISPLAY_TS);
    }

    private static String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.RUNTIME_EVIDENCE_INVALID, message);
    }
}
