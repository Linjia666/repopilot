package com.lin.repopilot.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.CallEdgeMapper;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.mapper.RuntimeEvidenceCitationMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.RuntimeBusinessRecord;
import com.lin.repopilot.model.entity.RuntimeEvidenceCitation;
import com.lin.repopilot.model.entity.RuntimeLogEntry;
import java.time.LocalDateTime;
import com.lin.repopilot.model.dto.CallEdgeLineView;
import com.lin.repopilot.model.dto.EvidenceSummary;
import com.lin.repopilot.model.dto.InvestigationReport;
import com.lin.repopilot.model.dto.RejectedEvidenceItem;
import com.lin.repopilot.model.dto.ReportCallEdge;
import com.lin.repopilot.model.dto.ReportEvidenceItem;
import com.lin.repopilot.model.dto.RootCauseHypothesis;
import com.lin.repopilot.model.dto.SourceLineView;
import com.lin.repopilot.model.dto.SourceView;
import com.lin.repopilot.model.dto.UnresolvedCallEdge;
import com.lin.repopilot.model.entity.IndexedFile;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Validates the model's structured report in code: required fields and value ranges, then every
 * evidence item against the latest SUCCESS index plus the real Git blob through SourceService.
 * Invalid evidence is removed and listed in rejectedEvidence; UNRESOLVED call edges may only be
 * cited when explicitly labelled UNRESOLVED. Evidence must also fall inside line ranges actually
 * returned to the model during the task (see {@link SourceReadTracker}); otherwise it is rejected
 * as not actually read. Zero valid evidence forces confidence LOW; valid evidence made up only of
 * comment or blank lines caps confidence at MEDIUM.
 */
@Component
public class InvestigationReportValidator {

    public static final String UNRESOLVED = "UNRESOLVED";
    public static final String RESOLVED = "RESOLVED";

    private static final Set<String> CONFIDENCES = Set.of("HIGH", "MEDIUM", "LOW");
    private static final int MAX_TEXT = 4000;
    private static final int MAX_SHORT_TEXT = 1000;
    private static final int MAX_LIST_ITEMS = 20;

    private static final Set<String> RUNTIME_KINDS = Set.of("LOG", "BUSINESS_RECORD");
    private static final int MAX_RUNTIME_CITATIONS = 12;

    private final ObjectMapper objectMapper;
    private final IndexedFileMapper indexedFileMapper;
    private final CallEdgeMapper callEdgeMapper;
    private final SourceService sourceService;
    private final RuntimeEvidenceService runtimeEvidenceService;
    private final RuntimeEvidenceCitationMapper citationMapper;
    private final TicketInvestigationMapper ticketInvestigationMapper;
    private final BugTicketMapper bugTicketMapper;

    public InvestigationReportValidator(ObjectMapper objectMapper, IndexedFileMapper indexedFileMapper,
                                        CallEdgeMapper callEdgeMapper, SourceService sourceService) {
        this(objectMapper, indexedFileMapper, callEdgeMapper, sourceService, null, null, null, null);
    }

    @Autowired
    public InvestigationReportValidator(ObjectMapper objectMapper, IndexedFileMapper indexedFileMapper,
                                        CallEdgeMapper callEdgeMapper, SourceService sourceService,
                                        RuntimeEvidenceService runtimeEvidenceService,
                                        RuntimeEvidenceCitationMapper citationMapper,
                                        TicketInvestigationMapper ticketInvestigationMapper,
                                        BugTicketMapper bugTicketMapper) {
        this.objectMapper = objectMapper;
        this.indexedFileMapper = indexedFileMapper;
        this.callEdgeMapper = callEdgeMapper;
        this.sourceService = sourceService;
        this.runtimeEvidenceService = runtimeEvidenceService;
        this.citationMapper = citationMapper;
        this.ticketInvestigationMapper = ticketInvestigationMapper;
        this.bugTicketMapper = bugTicketMapper;
    }

    public record ValidationOutcome(boolean valid, String errorMessage, InvestigationReport report) {
    }

    private static class ReportFormatException extends RuntimeException {
        ReportFormatException(String message) {
            super(message);
        }
    }

    /**
     * Validates raw model text as the structured investigation report.
     *
     * @param rawText        model final output (a JSON object, optionally wrapped in prose/code fences)
     * @param snapshotId     snapshot under investigation
     * @param jobId          latest SUCCESS index job id used as the evidence source of truth
     * @param maxEvidenceItems maximum number of accepted evidence items
     * @param reads          line ranges actually returned to the model by tools in this task
     */
    public ValidationOutcome validate(String rawText, Long snapshotId, Long jobId, int maxEvidenceItems,
                                      SourceReadTracker reads) {
        return validate(rawText, snapshotId, jobId, maxEvidenceItems, reads, null, null);
    }

    /**
     * Extended validation with Phase 14 runtime evidence. The InvestigationReport record is
     * intentionally unchanged for backward compatibility; runtime citations are persisted in
     * runtime_evidence_citation and exposed through the runtime evidence API.
     */
    public ValidationOutcome validate(String rawText, Long snapshotId, Long jobId, int maxEvidenceItems,
                                      SourceReadTracker reads, RuntimeReadTracker runtimeReads, Long taskId) {
        JsonNode root;
        try {
            root = parseJsonObject(rawText);
        } catch (ReportFormatException e) {
            return new ValidationOutcome(false, e.getMessage(), null);
        }
        List<String> warnings = new ArrayList<>();
        String problemRestatement;
        List<RootCauseHypothesis> hypotheses;
        List<RawEvidence> rawEvidence;
        List<RawRuntimeEvidence> rawRuntimeEvidence;
        String impactScope;
        List<String> fixSuggestions;
        String confidence;
        List<String> uncertainties;
        try {
            problemRestatement = requiredText(root, "problemRestatement", MAX_TEXT);
            hypotheses = parseHypotheses(root.get("rootCauseHypotheses"));
            rawEvidence = parseEvidence(root.get("evidence"));
            rawRuntimeEvidence = parseRuntimeEvidence(root.get("runtimeEvidence"));
            impactScope = requiredText(root, "impactScope", MAX_TEXT);
            fixSuggestions = parseStringList(root.get("fixSuggestions"), "fixSuggestions", true);
            confidence = parseConfidence(root.get("confidence"), "confidence");
            uncertainties = parseStringList(root.get("uncertainties"), "uncertainties", false);
        } catch (ReportFormatException e) {
            return new ValidationOutcome(false, e.getMessage(), null);
        }

        List<ReportEvidenceItem> accepted = new ArrayList<>();
        List<RejectedEvidenceItem> rejected = new ArrayList<>();
        int unresolvedEvidenceCount = 0;
        int codeEvidenceCount = 0;
        int limit = Math.max(1, maxEvidenceItems);
        for (int i = 0; i < rawEvidence.size(); i++) {
            RawEvidence raw = rawEvidence.get(i);
            if (i >= limit) {
                rejected.add(raw.reject(List.of("EVIDENCE_LIMIT_EXCEEDED: 证据条数超过上限 " + limit + "，超出部分被丢弃")));
                continue;
            }
            ItemResult result = validateEvidence(raw, snapshotId, jobId, reads, warnings);
            if (result.rejected != null) {
                rejected.add(result.rejected);
            } else {
                accepted.add(result.item);
                if (result.unresolved) {
                    unresolvedEvidenceCount++;
                }
                if (!result.commentOnly) {
                    codeEvidenceCount++;
                }
            }
        }
        if (rawEvidence.size() > limit) {
            warnings.add("证据条数超过上限 " + limit + "，超出部分已移入 rejectedEvidence");
        }

        int runtimeAccepted = 0;
        int runtimeRejected = 0;
        if (!rawRuntimeEvidence.isEmpty()) {
            if (runtimeEvidenceService == null || citationMapper == null) {
                for (RawRuntimeEvidence raw : rawRuntimeEvidence) {
                    persistCitation(taskId, raw, "REJECTED", "运行时证据通道未启用", warnings);
                    runtimeRejected++;
                }
            } else {
                String ticketTraceId = resolveTicketTraceId(taskId);
                for (int i = 0; i < rawRuntimeEvidence.size(); i++) {
                    RawRuntimeEvidence raw = rawRuntimeEvidence.get(i);
                    if (i >= MAX_RUNTIME_CITATIONS) {
                        persistCitation(taskId, raw, "REJECTED", "运行时证据条数超过上限 " + MAX_RUNTIME_CITATIONS,
                                warnings);
                        runtimeRejected++;
                        continue;
                    }
                    List<String> reasons = validateRuntimeEvidence(raw, runtimeReads, ticketTraceId);
                    if (reasons.isEmpty()) {
                        persistCitation(taskId, raw, "ACCEPTED", null, warnings);
                        runtimeAccepted++;
                    } else {
                        String reason = String.join("；", reasons);
                        persistCitation(taskId, raw, "REJECTED", reason, warnings);
                        runtimeRejected++;
                    }
                }
            }
            if (runtimeAccepted + runtimeRejected > 0) {
                warnings.add("运行时证据：有效 " + runtimeAccepted + " 条，拒绝 " + runtimeRejected + " 条");
            }
        }

        boolean confidenceAdjusted = false;
        if (accepted.isEmpty() && runtimeAccepted == 0) {
            confidence = "LOW";
            confidenceAdjusted = true;
            hypotheses = mapHypotheses(hypotheses, "LOW");
            warnings.add("所有证据校验未通过（或无证据），置信度已降为 LOW");
        } else if (codeEvidenceCount == 0 && !accepted.isEmpty()) {
            warnings.add("所有有效代码证据引用的行均为注释或空行，缺少可执行代码证据，置信度上限为 MEDIUM");
            if ("HIGH".equals(confidence)) {
                confidence = "MEDIUM";
                confidenceAdjusted = true;
                hypotheses = mapHypotheses(hypotheses, "MEDIUM");
            }
        } else if (accepted.isEmpty()) {
            warnings.add("仅有运行时证据、无有效可执行代码证据，置信度上限为 MEDIUM（HIGH 仍需代码证据）");
            if ("HIGH".equals(confidence)) {
                confidence = "MEDIUM";
                confidenceAdjusted = true;
                hypotheses = mapHypotheses(hypotheses, "MEDIUM");
            }
        }

        EvidenceSummary summary = new EvidenceSummary(rawEvidence.size(), accepted.size(), rejected.size());
        InvestigationReport report = new InvestigationReport(problemRestatement, hypotheses, accepted, impactScope,
                fixSuggestions, confidence, uncertainties, summary, rejected, warnings, confidenceAdjusted,
                unresolvedEvidenceCount);
        return new ValidationOutcome(true, null, report);
    }

    private record RawEvidence(String file, Integer startLine, Integer endLine, String note,
                               ReportCallEdge callEdge, boolean callEdgeProvided) {
        RejectedEvidenceItem reject(List<String> reasons) {
            return new RejectedEvidenceItem(file, startLine, endLine, note, callEdge, reasons);
        }
    }

    private record ItemResult(ReportEvidenceItem item, RejectedEvidenceItem rejected, boolean unresolved,
                              boolean commentOnly) {
    }

    private record RawRuntimeEvidence(String kind, String sourceId, String traceId, String recordKey, String note) {
    }

    private List<RawRuntimeEvidence> parseRuntimeEvidence(JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new ReportFormatException("runtimeEvidence 必须是数组");
        }
        List<RawRuntimeEvidence> list = new ArrayList<>();
        for (int i = 0; i < node.size(); i++) {
            JsonNode item = node.get(i);
            String prefix = "runtimeEvidence[" + i + "]";
            if (item == null || !item.isObject()) {
                throw new ReportFormatException(prefix + " 必须是对象");
            }
            String kind = textField(item, "kind", prefix + ".kind").trim().toUpperCase(Locale.ROOT);
            if (!RUNTIME_KINDS.contains(kind)) {
                throw new ReportFormatException(prefix + ".kind 只能是 LOG 或 BUSINESS_RECORD");
            }
            String sourceId = textField(item, "sourceId", prefix + ".sourceId").trim();
            if (sourceId.isEmpty() || sourceId.length() > 128) {
                throw new ReportFormatException(prefix + ".sourceId 不能为空且不超过 128 字符");
            }
            String traceId = optionalTextField(item, "traceId", prefix + ".traceId");
            String recordKey = optionalTextField(item, "recordKey", prefix + ".recordKey");
            String note = textField(item, "note", prefix + ".note").trim();
            if (note.isEmpty()) {
                throw new ReportFormatException(prefix + ".note 不能为空");
            }
            if (note.length() > MAX_SHORT_TEXT) {
                note = note.substring(0, MAX_SHORT_TEXT);
            }
            list.add(new RawRuntimeEvidence(kind, sourceId,
                    traceId == null || traceId.isBlank() ? null : traceId.trim(),
                    recordKey == null || recordKey.isBlank() ? null : recordKey.trim(), note));
        }
        return list;
    }

    private List<String> validateRuntimeEvidence(RawRuntimeEvidence raw, RuntimeReadTracker runtimeReads,
                                                 String ticketTraceId) {
        List<String> reasons = new ArrayList<>();
        if (runtimeReads == null) {
            reasons.add("本任务未查询运行时证据，不得直接引用");
            return reasons;
        }
        String actualTraceId;
        String actualRecordKey;
        String queriedAt;
        if ("LOG".equals(raw.kind())) {
            if (!runtimeReads.coversLog(raw.sourceId())) {
                reasons.add("未实际查询：该 logId 不在本任务工具实际返回结果中");
            }
            RuntimeLogEntry entry = runtimeEvidenceService.findLogByLogId(raw.sourceId());
            if (entry == null) {
                reasons.add("运行时日志在证据库中不存在");
                return reasons;
            }
            actualTraceId = entry.getTraceId();
            actualRecordKey = null;
            queriedAt = entry.getReceivedAt() == null ? null : entry.getReceivedAt().toString();
        } else {
            Long recordId = parseLongOrNull(raw.sourceId());
            if (recordId == null || !runtimeReads.coversRecord(raw.sourceId())) {
                reasons.add("未实际查询：该业务记录 id 不在本任务工具实际返回结果中");
            }
            RuntimeBusinessRecord record = runtimeEvidenceService.findRecordById(recordId);
            if (record == null) {
                reasons.add("运行时业务记录在证据库中不存在");
                return reasons;
            }
            actualTraceId = record.getTraceId();
            actualRecordKey = record.getRecordKey();
            queriedAt = record.getCapturedAt() == null ? null : record.getCapturedAt().toString();
        }
        if (raw.traceId() != null && actualTraceId != null && !raw.traceId().equals(actualTraceId)) {
            reasons.add("TraceId 与实际运行时记录不一致（实际=" + actualTraceId + "）");
        }
        String effectiveTraceId = raw.traceId() != null ? raw.traceId() : actualTraceId;
        if (ticketTraceId != null && !ticketTraceId.isBlank()
                && effectiveTraceId != null && !ticketTraceId.equals(effectiveTraceId)
                && !raw.note().contains("跨链路")) {
            reasons.add("TraceId 与来源工单链路不一致，且未在 note 中标注跨链路");
        }
        if ("BUSINESS_RECORD".equals(raw.kind()) && raw.recordKey() != null
                && actualRecordKey != null && !raw.recordKey().equals(actualRecordKey)) {
            reasons.add("recordKey 与实际运行时记录不一致（实际=" + actualRecordKey + "）");
        }
        if (reasons.isEmpty() && queriedAt == null) {
            reasons.add("运行时记录缺少可追溯查询时间");
        }
        return reasons;
    }

    private void persistCitation(Long taskId, RawRuntimeEvidence raw, String status, String rejectReason,
                                 List<String> warnings) {
        if (taskId == null || citationMapper == null) {
            return;
        }
        try {
            RuntimeEvidenceCitation citation = new RuntimeEvidenceCitation();
            citation.setTaskId(taskId);
            citation.setCitationType(raw.kind());
            citation.setSourceId(raw.sourceId());
            citation.setTraceId(raw.traceId());
            citation.setRecordKey(raw.recordKey());
            citation.setNote(raw.note());
            citation.setQueriedAt(LocalDateTime.now());
            citation.setVerifiedAt(LocalDateTime.now());
            citation.setStatus(status);
            citation.setRejectReason(rejectReason == null ? null : clip(rejectReason, 500));
            citationMapper.insert(citation);
        } catch (RuntimeException e) {
            warnings.add("运行时证据引用留痕失败：" + e.getClass().getSimpleName());
        }
    }

    private String resolveTicketTraceId(Long taskId) {
        if (taskId == null || ticketInvestigationMapper == null || bugTicketMapper == null) {
            return null;
        }
        Long ticketId = ticketInvestigationMapper.findTicketIdByTaskId(taskId);
        if (ticketId == null) {
            return null;
        }
        BugTicket ticket = bugTicketMapper.findById(ticketId);
        return ticket == null ? null : ticket.getTraceId();
    }

    private static Long parseLongOrNull(String raw) {
        try {
            return raw == null ? null : Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String clip(String text, int max) {
        return text.length() > max ? text.substring(0, max) : text;
    }

    private static List<RootCauseHypothesis> mapHypotheses(List<RootCauseHypothesis> hypotheses, String confidence) {
        List<RootCauseHypothesis> mapped = new ArrayList<>();
        for (RootCauseHypothesis h : hypotheses) {
            String target = "MEDIUM".equals(confidence) && !"HIGH".equals(h.confidence()) ? h.confidence() : confidence;
            mapped.add(new RootCauseHypothesis(h.hypothesis(), target));
        }
        return mapped;
    }

    private ItemResult validateEvidence(RawEvidence raw, Long snapshotId, Long jobId, SourceReadTracker reads,
                                        List<String> warnings) {
        List<String> reasons = new ArrayList<>();
        String path = null;
        Long fileId = null;
        if (raw.file() == null || raw.file().isBlank()) {
            reasons.add("证据缺少文件路径");
        } else {
            try {
                path = FileTreeService.normalizePath(raw.file().trim());
            } catch (BizException e) {
                reasons.add("路径不合法：" + e.getMessage());
            }
        }
        if (path != null) {
            String fileName = path.substring(path.lastIndexOf('/') + 1);
            if (SensitiveRules.isSensitive(fileName)) {
                reasons.add("敏感文件不可作为证据");
            } else {
                IndexedFile indexed = jobId == null ? null : indexedFileMapper.findByJobIdAndPath(jobId, path);
                if (indexed == null) {
                    reasons.add("文件不在该快照当前索引中");
                } else {
                    fileId = indexed.getId();
                }
            }
        }
        Integer start = raw.startLine();
        Integer end = raw.endLine();
        if (start == null || end == null) {
            reasons.add("证据缺少行号范围");
        } else if (start < 1 || end < start) {
            reasons.add("行号范围不合法：startLine 必须 >= 1 且 endLine >= startLine");
        } else if ((long) end - start + 1 > SourceService.MAX_LINES) {
            reasons.add("行号范围超过 " + SourceService.MAX_LINES + " 行上限");
        }
        SourceView sourceView = null;
        if (reasons.isEmpty()) {
            try {
                sourceView = sourceService.getSource(snapshotId, path, start, end);
                if (sourceView != null && end > sourceView.totalLines()) {
                    reasons.add("行号范围超出文件总行数（totalLines=" + sourceView.totalLines() + "）");
                }
            } catch (BizException e) {
                reasons.add("源码读取校验失败：" + e.getMessage());
            } catch (RuntimeException e) {
                reasons.add("源码读取校验失败");
            }
        }
        if (reasons.isEmpty() && (reads == null || !reads.covers(path, start, end))) {
            reasons.add("未实际读取：该行范围未包含在本任务工具实际返回的行范围内"
                    + "（引用前必须先用 get_source 读取覆盖该行号范围）");
        }
        if (!reasons.isEmpty()) {
            return new ItemResult(null, raw.reject(reasons), false, false);
        }

        List<CallEdgeLineView> rangeEdges = callEdgeMapper.findByFileAndLineRange(
                jobId, fileId, start, end);
        if (rangeEdges == null) {
            rangeEdges = List.of();
        }
        List<UnresolvedCallEdge> unresolvedEdges = new ArrayList<>();
        for (CallEdgeLineView edge : rangeEdges) {
            if (UNRESOLVED.equals(edge.resolutionStatus())) {
                unresolvedEdges.add(new UnresolvedCallEdge(edge.callLine(), edge.calleeName()));
            }
        }

        ReportCallEdge effectiveEdge = null;
        boolean itemUnresolved = false;
        if (raw.callEdgeProvided()) {
            ReportCallEdge declared = raw.callEdge();
            CallEdgeLineView actual = null;
            for (CallEdgeLineView edge : rangeEdges) {
                if (edge.callLine() == declared.callLine()
                        && calleeMatches(edge.calleeName(), declared.callee())) {
                    actual = edge;
                    break;
                }
            }
            if (actual == null) {
                return new ItemResult(null, raw.reject(List.of(
                        "引用的调用边不存在（callLine=" + declared.callLine() + "，callee=" + declared.callee() + "）")),
                        false, false);
            }
            String actualStatus = actual.resolutionStatus();
            String declaredResolution = declared.resolution() == null
                    ? null : declared.resolution().toUpperCase(Locale.ROOT);
            if (UNRESOLVED.equals(actualStatus)) {
                if (!UNRESOLVED.equals(declaredResolution)) {
                    return new ItemResult(null, raw.reject(List.of(
                            "调用边未解析（UNRESOLVED），不得作为确定调用关系证据")), false, false);
                }
                itemUnresolved = true;
                warnings.add("证据 " + path + ":" + start + "-" + end + " 第 " + actual.callLine()
                        + " 行引用的调用边（" + actual.calleeName() + "）未解析（UNRESOLVED），不能作为确定调用关系");
                effectiveEdge = new ReportCallEdge(declared.callLine(), declared.caller(), declared.callee(), UNRESOLVED);
            } else {
                if (declaredResolution == null) {
                    warnings.add("证据 " + path + ":" + start + "-" + end + " 第 " + actual.callLine()
                            + " 行调用边未声明解析状态，已按索引实际状态标注为 " + actualStatus);
                } else if (UNRESOLVED.equals(declaredResolution) && RESOLVED.equals(actualStatus)) {
                    warnings.add("证据 " + path + ":" + start + "-" + end + " 第 " + actual.callLine()
                            + " 行调用边已解析，模型标注为 UNRESOLVED，已按索引实际状态纠正为 RESOLVED");
                }
                effectiveEdge = new ReportCallEdge(declared.callLine(), declared.caller(), declared.callee(), actualStatus);
                if (!unresolvedEdges.isEmpty()) {
                    itemUnresolved = true;
                    warnings.add("证据 " + path + ":" + start + "-" + end + " 行范围内还存在未解析调用边："
                            + describeUnresolvedEdges(unresolvedEdges) + "，不能作为确定调用关系依据");
                }
            }
        } else if (!unresolvedEdges.isEmpty()) {
            itemUnresolved = true;
            warnings.add("证据 " + path + ":" + start + "-" + end + " 行范围内存在未解析调用边："
                    + describeUnresolvedEdges(unresolvedEdges) + "，不能作为确定调用关系依据");
        }

        ReportEvidenceItem item = new ReportEvidenceItem(path, start, end, raw.note(), effectiveEdge,
                itemUnresolved, unresolvedEdges.isEmpty() ? List.of() : unresolvedEdges);
        boolean commentOnly = sourceView != null && isCommentOrBlankOnly(sourceView.lines());
        return new ItemResult(item, null, itemUnresolved || !unresolvedEdges.isEmpty(), commentOnly);
    }

    /**
     * True when every line of the cited range is blank or comment-only. Approximation: line
     * comments ({@code //}), block comments ({@code /* ... *&#47;}) tracked across the range, javadoc
     * continuation lines starting with {@code *}, and {@code #} comment lines (non-Java config or
     * scripts). An empty line list is treated as unknown (false) so callers that do not load
     * source lines are not affected.
     */
    static boolean isCommentOrBlankOnly(List<SourceLineView> lines) {
        if (lines == null || lines.isEmpty()) {
            return false;
        }
        boolean inBlock = false;
        for (SourceLineView sourceLine : lines) {
            String text = sourceLine.text() == null ? "" : sourceLine.text();
            String trimmed = text.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (inBlock) {
                int end = trimmed.indexOf("*/");
                if (end < 0) {
                    continue;
                }
                inBlock = false;
                String rest = trimmed.substring(end + 2).trim();
                if (isTrailingCommentOnly(rest)) {
                    if (rest.startsWith("/*") && rest.indexOf("*/", 2) < 0) {
                        inBlock = true;
                    }
                    continue;
                }
                return false;
            }
            if (trimmed.startsWith("//") || trimmed.startsWith("#")) {
                continue;
            }
            if (trimmed.startsWith("/*")) {
                int end = trimmed.indexOf("*/", 2);
                if (end < 0) {
                    inBlock = true;
                    continue;
                }
                String rest = trimmed.substring(end + 2).trim();
                if (isTrailingCommentOnly(rest)) {
                    if (rest.startsWith("/*") && rest.indexOf("*/", 2) < 0) {
                        inBlock = true;
                    }
                    continue;
                }
                return false;
            }
            if (trimmed.startsWith("*")) {
                continue;
            }
            return false;
        }
        return true;
    }

    private static boolean isTrailingCommentOnly(String rest) {
        return rest.isEmpty() || rest.startsWith("//") || rest.startsWith("/*");
    }

    private static String describeUnresolvedEdges(List<UnresolvedCallEdge> edges) {
        StringBuilder labels = new StringBuilder();
        for (UnresolvedCallEdge edge : edges) {
            if (labels.length() > 0) {
                labels.append("、");
            }
            labels.append(edge.calleeName()).append("(第 ").append(edge.callLine()).append(" 行)");
        }
        return labels.toString();
    }

    /**
     * The index stores the simple callee name; the model may cite it with a qualifier
     * (for example A.foo or pkg.A.foo). Both resolve to the same actual edge.
     */
    private static boolean calleeMatches(String actualName, String declaredName) {
        if (actualName == null || declaredName == null) {
            return false;
        }
        String declared = declaredName.trim();
        return actualName.equals(declared) || declared.endsWith("." + actualName);
    }

    private JsonNode parseJsonObject(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            throw new ReportFormatException("报告内容为空");
        }
        String text = rawText.trim();
        int first = text.indexOf('{');
        int last = text.lastIndexOf('}');
        if (first < 0 || last <= first) {
            throw new ReportFormatException("报告不是 JSON 对象");
        }
        text = text.substring(first, last + 1);
        try {
            JsonNode root = objectMapper.readTree(text);
            if (root == null || !root.isObject()) {
                throw new ReportFormatException("报告不是 JSON 对象");
            }
            return root;
        } catch (ReportFormatException e) {
            throw e;
        } catch (Exception e) {
            String message = e.getMessage() == null ? "格式错误" : e.getMessage().replaceAll("[\\r\\n]+", " ");
            if (message.length() > 200) {
                message = message.substring(0, 200);
            }
            throw new ReportFormatException("报告不是合法 JSON：" + message);
        }
    }

    private List<RootCauseHypothesis> parseHypotheses(JsonNode node) {
        if (node == null || !node.isArray()) {
            throw new ReportFormatException("rootCauseHypotheses 必须是数组");
        }
        if (node.isEmpty()) {
            throw new ReportFormatException("rootCauseHypotheses 至少需要 1 条根因假设");
        }
        List<RootCauseHypothesis> list = new ArrayList<>();
        int count = Math.min(node.size(), MAX_LIST_ITEMS);
        for (int i = 0; i < count; i++) {
            JsonNode item = node.get(i);
            if (item == null || !item.isObject()) {
                throw new ReportFormatException("rootCauseHypotheses[" + i + "] 必须是对象");
            }
            String hypothesis = requiredText(item, "hypothesis", MAX_SHORT_TEXT);
            String confidence = parseConfidence(item.get("confidence"), "rootCauseHypotheses[" + i + "].confidence");
            list.add(new RootCauseHypothesis(hypothesis, confidence));
        }
        return list;
    }

    private List<RawEvidence> parseEvidence(JsonNode node) {
        if (node == null || !node.isArray()) {
            throw new ReportFormatException("evidence 必须是数组");
        }
        List<RawEvidence> list = new ArrayList<>();
        for (int i = 0; i < node.size(); i++) {
            JsonNode item = node.get(i);
            String prefix = "evidence[" + i + "]";
            if (item == null || !item.isObject()) {
                throw new ReportFormatException(prefix + " 必须是对象");
            }
            String file = textField(item, "file", prefix + ".file");
            Integer start = intField(item, "startLine", prefix + ".startLine");
            Integer end = intField(item, "endLine", prefix + ".endLine");
            String note = textField(item, "note", prefix + ".note");
            if (file.isBlank()) {
                throw new ReportFormatException(prefix + ".file 不能为空");
            }
            if (note.isBlank()) {
                throw new ReportFormatException(prefix + ".note 不能为空");
            }
            if (note.length() > MAX_SHORT_TEXT) {
                note = note.substring(0, MAX_SHORT_TEXT);
            }
            if (file.length() > 700) {
                throw new ReportFormatException(prefix + ".file 过长");
            }
            JsonNode edgeNode = item.get("callEdge");
            ReportCallEdge callEdge = null;
            boolean provided = false;
            if (edgeNode != null && !edgeNode.isNull()) {
                if (!edgeNode.isObject()) {
                    throw new ReportFormatException(prefix + ".callEdge 必须是对象");
                }
                Integer callLine = intField(edgeNode, "callLine", prefix + ".callEdge.callLine");
                String callee = textField(edgeNode, "callee", prefix + ".callEdge.callee");
                String caller = optionalTextField(edgeNode, "caller", prefix + ".callEdge.caller");
                if (callee.isBlank()) {
                    throw new ReportFormatException(prefix + ".callEdge.callee 不能为空");
                }
                String resolution = optionalTextField(edgeNode, "resolution", prefix + ".callEdge.resolution");
                if (resolution != null && !resolution.isBlank()) {
                    resolution = resolution.trim().toUpperCase(Locale.ROOT);
                    if (!RESOLVED.equals(resolution) && !UNRESOLVED.equals(resolution)) {
                        throw new ReportFormatException(prefix + ".callEdge.resolution 只能是 RESOLVED 或 UNRESOLVED");
                    }
                } else {
                    resolution = null;
                }
                callEdge = new ReportCallEdge(callLine, caller, callee, resolution);
                provided = true;
            }
            list.add(new RawEvidence(file.trim(), start, end, note, callEdge, provided));
        }
        return list;
    }

    private List<String> parseStringList(JsonNode node, String field, boolean requireNonEmpty) {
        if (node == null || !node.isArray()) {
            throw new ReportFormatException(field + " 必须是数组");
        }
        List<String> list = new ArrayList<>();
        for (int i = 0; i < node.size(); i++) {
            JsonNode item = node.get(i);
            if (item == null || !item.isTextual()) {
                throw new ReportFormatException(field + "[" + i + "] 必须是字符串");
            }
            String value = item.asText().trim();
            if (value.isEmpty()) {
                continue;
            }
            if (value.length() > MAX_SHORT_TEXT) {
                value = value.substring(0, MAX_SHORT_TEXT);
            }
            if (list.size() < MAX_LIST_ITEMS) {
                list.add(value);
            }
        }
        if (requireNonEmpty && list.isEmpty()) {
            throw new ReportFormatException(field + " 至少需要 1 条内容");
        }
        return list;
    }

    private static String parseConfidence(JsonNode node, String field) {
        if (node == null || !node.isTextual()) {
            throw new ReportFormatException(field + " 必须是 HIGH/MEDIUM/LOW 之一");
        }
        String value = node.asText().trim().toUpperCase(Locale.ROOT);
        if (!CONFIDENCES.contains(value)) {
            throw new ReportFormatException(field + " 必须是 HIGH/MEDIUM/LOW 之一");
        }
        return value;
    }

    private static String requiredText(JsonNode root, String field, int maxLength) {
        JsonNode node = root.get(field);
        if (node == null || !node.isTextual() || node.asText().isBlank()) {
            throw new ReportFormatException(field + " 必须是非空字符串");
        }
        String value = node.asText().trim();
        return value.length() > maxLength ? value.substring(0, maxLength) : value;
    }

    private static String textField(JsonNode root, String field, String path) {
        JsonNode node = root.get(field);
        if (node == null || !node.isTextual()) {
            throw new ReportFormatException(path + " 必须是字符串");
        }
        return node.asText();
    }

    private static String optionalTextField(JsonNode root, String field, String path) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw new ReportFormatException(path + " 必须是字符串");
        }
        return node.asText();
    }

    private static Integer intField(JsonNode root, String field, String path) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            throw new ReportFormatException(path + " 必须是整数");
        }
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            throw new ReportFormatException(path + " 必须是整数");
        }
        return node.asInt();
    }
}
