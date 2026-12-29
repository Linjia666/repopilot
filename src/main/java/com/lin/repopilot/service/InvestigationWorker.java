package com.lin.repopilot.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.InvestigationStepMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.model.dto.EvidenceRef;
import com.lin.repopilot.model.dto.InvestigationReport;
import com.lin.repopilot.model.dto.InvestigationTaskView;
import com.lin.repopilot.model.dto.ReportEvidenceItem;
import com.lin.repopilot.model.dto.RootCauseHypothesis;
import com.lin.repopilot.model.entity.IndexJob;
import com.lin.repopilot.model.entity.InvestigationStep;
import com.lin.repopilot.model.entity.InvestigationTask;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Investigation agent loop. Code owns the flow, limits and validation; the LLM only chooses tool
 * calls or emits the final report. Steps, counters and evidence are persisted as they happen.
 */
@Component
public class InvestigationWorker {

    private static final Logger log = LoggerFactory.getLogger(InvestigationWorker.class);

    private static final int MAX_THOUGHT_CHARS = 2000;
    private static final int MAX_TOOL_ARGS_CHARS = 2000;
    /** Hard ceiling for persisted step summaries; tool results are first clipped to max-tool-result-chars. */
    private static final int MAX_STEP_SUMMARY_CHARS = 20000;
    private static final int MAX_REPAIR_ROUNDS = 1;
    private static final String BUDGET_EXCEEDED_STATUS = "BUDGET_EXCEEDED";

    private final InvestigationTaskMapper taskMapper;
    private final InvestigationStepMapper stepMapper;
    private final IndexJobMapper indexJobMapper;
    private final InvestigationToolbox toolbox;
    private final InvestigationReportValidator reportValidator;
    private final InvestigationLlmClient llmClient;
    private final AppProperties properties;
    private final ObjectMapper objectMapper;
    private final LongSupplier nanoClock;
    private final List<ToolSpecification> toolSpecifications;

    @Autowired
    public InvestigationWorker(InvestigationTaskMapper taskMapper, InvestigationStepMapper stepMapper,
                               IndexJobMapper indexJobMapper, InvestigationToolbox toolbox,
                               InvestigationReportValidator reportValidator, InvestigationLlmClient llmClient,
                               AppProperties properties, ObjectMapper objectMapper) {
        this(taskMapper, stepMapper, indexJobMapper, toolbox, reportValidator, llmClient, properties,
                objectMapper, System::nanoTime);
    }

    InvestigationWorker(InvestigationTaskMapper taskMapper, InvestigationStepMapper stepMapper,
                        IndexJobMapper indexJobMapper, InvestigationToolbox toolbox,
                        InvestigationReportValidator reportValidator, InvestigationLlmClient llmClient,
                        AppProperties properties, ObjectMapper objectMapper, LongSupplier nanoClock) {
        this.taskMapper = taskMapper;
        this.stepMapper = stepMapper;
        this.indexJobMapper = indexJobMapper;
        this.toolbox = toolbox;
        this.reportValidator = reportValidator;
        this.llmClient = llmClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.nanoClock = nanoClock;
        this.toolSpecifications = toolbox.specifications();
    }

    private static class Counters {
        int stepCount;
        int llmRounds;
        int toolCallCount;
        int duplicateCallCount;
    }

    private static class StepRecorder {
        final Long taskId;
        int nextSeq;

        StepRecorder(Long taskId, int nextSeq) {
            this.taskId = taskId;
            this.nextSeq = nextSeq;
        }
    }

    public void runJob(Long taskId) {
        long startedNanos = nanoClock.getAsLong();
        try {
            executeJob(taskId, startedNanos);
        } catch (RuntimeException e) {
            log.error("Investigation task {} crashed with {}: {}", taskId, e.getClass().getName(), e.getMessage());
            String reason = llmClient.sanitize(e.getMessage());
            if (reason.isBlank()) {
                reason = e.getClass().getSimpleName();
            }
            try {
                int updated = taskMapper.markTerminated(taskId, "FAILED",
                        ErrorCode.INVESTIGATION_FAILED.name(),
                        clip("调查任务执行异常：" + reason, 500),
                        nanosToMs(nanoClock.getAsLong() - startedNanos), LocalDateTime.now());
                if (updated != 1) {
                    log.warn("Investigation task {} was no longer active while recording unexpected failure", taskId);
                }
            } catch (RuntimeException nested) {
                log.error("Failed to mark investigation task {} as FAILED: {}", taskId, nested.getClass().getName());
            }
        }
    }

    private void executeJob(Long taskId, long startedNanos) {
        InvestigationTask task = taskMapper.findById(taskId);
        if (task == null) {
            return;
        }
        LocalDateTime startedAt = LocalDateTime.now();
        if (taskMapper.markInvestigating(taskId, startedAt) != 1) {
            return;
        }
        if (!llmClient.isConfigured()) {
            terminate(taskId, "FAILED", ErrorCode.LLM_NOT_CONFIGURED.name(),
                    "未配置 BIGMODEL_API_KEY 环境变量，调查任务无法调用模型", startedNanos, null);
            return;
        }
        IndexJob indexJob = task.getIndexJobId() == null ? null : indexJobMapper.findById(task.getIndexJobId());
        if (indexJob == null || !"SUCCESS".equals(indexJob.getStatus())
                || !task.getSnapshotId().equals(indexJob.getSnapshotId())) {
            terminate(taskId, "FAILED", ErrorCode.INDEX_NOT_READY.name(),
                    "任务创建时记录的索引版本已不可用（可能已重建索引），无法开展调查", startedNanos, null);
            return;
        }

        AppProperties.Investigation cfg = properties.getInvestigation();
        int maxSteps = task.getMaxSteps() == null ? cfg.getMaxSteps() : task.getMaxSteps();
        int maxDurationSeconds = task.getMaxDurationSeconds() == null
                ? cfg.getMaxDurationSeconds() : task.getMaxDurationSeconds();
        long maxDurationNanos = maxDurationSeconds * 1_000_000_000L;

        Counters counters = new Counters();
        StepRecorder recorder = new StepRecorder(taskId, stepMapper.findMaxSeq(taskId) + 1);
        Set<String> seenFingerprints = new HashSet<>();
        SourceReadTracker readTracker = new SourceReadTracker();
        List<ChatMessage> messages = new ArrayList<>();
        RuntimeReadTracker runtimeReadTracker = new RuntimeReadTracker(objectMapper);
        int repairRoundsUsed = 0;
        try {
        toolbox.withRuntimeReads(runtimeReadTracker);
        boolean runtimeEnabled = toolbox.runtimeToolsEnabled();
        messages.add(SystemMessage.from(InvestigationPrompts.systemPrompt(
                maxSteps, cfg.getMaxToolCallsPerStep(), cfg.getMaxEvidenceItems(), runtimeEnabled)));
        messages.add(UserMessage.from(InvestigationPrompts.userPrompt(
                task.getSnapshotId(), indexJob.getId(), task.getQuestion(), runtimeEnabled)));
        while (true) {
            if (counters.llmRounds >= maxSteps) {
                terminate(taskId, BUDGET_EXCEEDED_STATUS, ErrorCode.BUDGET_EXCEEDED.name(),
                        "达到最大思考轮数预算（max-steps=" + maxSteps + "），已保留 " + counters.stepCount
                                + " 条步骤与已有证据，未生成结论", startedNanos, counters);
                return;
            }
            if (nanoClock.getAsLong() - startedNanos >= maxDurationNanos) {
                terminate(taskId, BUDGET_EXCEEDED_STATUS, ErrorCode.BUDGET_EXCEEDED.name(),
                        "达到任务总时长预算（max-duration-seconds=" + maxDurationSeconds + " 秒），已保留 "
                                + counters.stepCount + " 条步骤与已有证据，未生成结论", startedNanos, counters);
                return;
            }

            // The last allowed LLM round reserves the budget for a forced conclusion: tools are no
            // longer offered and the model must turn the evidence already collected into a report.
            boolean forcedConclusion = counters.llmRounds >= maxSteps - 1;
            if (forcedConclusion) {
                log.info("Investigation task {} entering forced conclusion round: llmRounds={}, maxSteps={}, tools=disabled",
                        taskId, counters.llmRounds, maxSteps);
                messages.add(UserMessage.from(InvestigationPrompts.forcedConclusionPrompt(maxSteps)));
            }
            long llmStart = nanoClock.getAsLong();
            ChatResponse response;
            try {
                ChatRequest.Builder requestBuilder = ChatRequest.builder()
                        .messages(List.copyOf(messages));
                if (!forcedConclusion) {
                    requestBuilder.toolSpecifications(toolSpecifications);
                }
                response = llmClient.chat(requestBuilder.build());
            } catch (RuntimeException e) {
                String reason = llmClient.sanitize(e.getMessage());
                if (reason.isBlank()) {
                    reason = e.getClass().getSimpleName();
                }
                terminate(taskId, "FAILED", ErrorCode.LLM_ERROR.name(),
                        "模型调用失败：" + reason, startedNanos, counters);
                return;
            }
            long llmMs = nanosToMs(nanoClock.getAsLong() - llmStart);
            counters.llmRounds++;
            AiMessage aiMessage = response == null ? null : response.aiMessage();
            if (aiMessage == null) {
                terminate(taskId, "FAILED", ErrorCode.LLM_ERROR.name(),
                        "模型返回为空", startedNanos, counters);
                return;
            }
            boolean hasToolRequests = aiMessage.hasToolExecutionRequests()
                    && aiMessage.toolExecutionRequests() != null && !aiMessage.toolExecutionRequests().isEmpty();
            if (forcedConclusion && hasToolRequests) {
                log.warn("Investigation task {} ignored {} tool request(s) in forced conclusion round",
                        taskId, aiMessage.toolExecutionRequests().size());
            }
            String thoughtText = aiMessage.text() == null ? "" : aiMessage.text().trim();
            boolean forcedReportReturned = forcedConclusion && !thoughtText.isEmpty();
            if (thoughtText.isEmpty()) {
                thoughtText = forcedConclusion
                        ? "模型未输出思考文本（强制收尾轮不提供工具，工具调用请求不执行）"
                        : (hasToolRequests
                                ? "模型未输出思考文本，直接发起工具调用（" + aiMessage.toolExecutionRequests().size() + " 个）"
                                : "模型未输出思考文本，直接给出最终输出");
            }
            appendStep(recorder, counters, "THOUGHT", null, null,
                    clip(thoughtText, MAX_THOUGHT_CHARS), null, null, llmMs);
            touch(taskId, counters);

            long elapsedNanos = nanoClock.getAsLong() - startedNanos;
            if (elapsedNanos >= maxDurationNanos) {
                if (!forcedReportReturned) {
                    terminate(taskId, BUDGET_EXCEEDED_STATUS, ErrorCode.BUDGET_EXCEEDED.name(),
                            "达到任务总时长预算（max-duration-seconds=" + maxDurationSeconds + " 秒），已保留 "
                                    + counters.stepCount + " 条步骤与已有证据，未生成结论", startedNanos, counters);
                    return;
                }
                // A forced-conclusion report text that arrived after the wall-clock budget is still
                // validated: the LLM work is already paid for, so only the check result decides the
                // outcome. The timeout fact is kept in a step and a warning log.
                long elapsedMs = nanosToMs(elapsedNanos);
                log.warn("Investigation task {} forced conclusion report returned after max-duration-seconds={} "
                        + "exceeded (elapsed={}ms); validating report anyway", taskId, maxDurationSeconds, elapsedMs);
                appendStep(recorder, counters, "THOUGHT", null, null,
                        clip("强制收尾轮模型返回时已超过任务总时长预算（max-duration-seconds=" + maxDurationSeconds
                                + "，已用时 " + elapsedMs + "ms）：不再因时长丢弃，继续校验报告文本", MAX_THOUGHT_CHARS),
                        null, null, 0L);
            }

            if (hasToolRequests && !forcedConclusion) {
                messages.add(aiMessage);
                List<ToolExecutionRequest> requests = aiMessage.toolExecutionRequests();
                for (int i = 0; i < requests.size(); i++) {
                    ToolExecutionRequest request = requests.get(i);
                    String toolName = request.name() == null ? "" : request.name();
                    String rawArgs = request.arguments();
                    if (i >= cfg.getMaxToolCallsPerStep()) {
                        String errorJson = errorJson("TOO_MANY_TOOL_CALLS",
                                "单轮工具调用超过上限（max-tool-calls-per-step=" + cfg.getMaxToolCallsPerStep()
                                        + "），该调用未执行");
                        appendStep(recorder, counters, "TOOL_CALL", clip(toolName, 50), clip(rawArgs, MAX_TOOL_ARGS_CHARS),
                                null, null, null, null);
                        appendStep(recorder, counters, "TOOL_RESULT", clip(toolName, 50), null,
                                clip(errorJson, cfg.getMaxToolResultChars()), "TOO_MANY_TOOL_CALLS", null, 0L);
                        messages.add(ToolExecutionResultMessage.from(request, errorJson));
                        continue;
                    }
                    InvestigationToolbox.ParsedToolCall parsed;
                    try {
                        parsed = toolbox.parse(toolName, rawArgs);
                    } catch (InvestigationToolbox.ToolCallException e) {
                        String errorJson = errorJson(e.code(), e.getMessage());
                        appendStep(recorder, counters, "TOOL_CALL", clip(toolName, 50), clip(rawArgs, MAX_TOOL_ARGS_CHARS),
                                null, null, null, null);
                        appendStep(recorder, counters, "TOOL_RESULT", clip(toolName, 50), null,
                                clip(errorJson, cfg.getMaxToolResultChars()), "ERROR", null, 0L);
                        messages.add(ToolExecutionResultMessage.from(request, errorJson));
                        continue;
                    }
                    String fingerprint = parsed.fingerprint();
                    if (!seenFingerprints.add(fingerprint)) {
                        counters.duplicateCallCount++;
                        String errorJson = errorJson("DUPLICATE_CALL",
                                "相同工具与参数的调用已执行过，禁止重复调用：" + parsed.toolName());
                        appendStep(recorder, counters, "TOOL_CALL", clip(parsed.toolName(), 50),
                                clip(toJson(parsed.args()), MAX_TOOL_ARGS_CHARS),
                                null, null, null, null);
                        appendStep(recorder, counters, "TOOL_RESULT", clip(parsed.toolName(), 50), null,
                                clip(errorJson, cfg.getMaxToolResultChars()), "DUPLICATE_CALL", null, 0L);
                        messages.add(ToolExecutionResultMessage.from(request, errorJson));
                        continue;
                    }
                    String argsJson = clip(toJson(parsed.args()), MAX_TOOL_ARGS_CHARS);
                    appendStep(recorder, counters, "TOOL_CALL", clip(parsed.toolName(), 50), argsJson,
                            null, null, null, null);
                    long toolStart = nanoClock.getAsLong();
                    InvestigationToolbox.ToolResult toolResult = toolbox.execute(task.getSnapshotId(), parsed);
                    long toolMs = nanosToMs(nanoClock.getAsLong() - toolStart);
                    counters.toolCallCount++;
                    String resultText = toolResult.resultText() == null ? "" : toolResult.resultText();
                    List<EvidenceRef> refs = toolResult.evidenceRefs() == null
                            ? List.of() : toolResult.evidenceRefs();
                    String stepSummary;
                    String modelText;
                    ShapedResult shaped = null;
                    if (InvestigationToolbox.GET_SOURCE.equals(parsed.toolName())) {
                        shaped = shapeGetSourceResult(resultText, cfg.getMaxToolResultChars(), readTracker);
                    } else if (InvestigationToolbox.SEARCH_CODE_CONTENT.equals(parsed.toolName())) {
                        shaped = shapeSearchResult(resultText, refs, cfg.getMaxToolResultChars(), readTracker);
                    }
                    if (shaped != null) {
                        stepSummary = shaped.text();
                        refs = shaped.refs();
                        modelText = stepSummary;
                    } else {
                        boolean truncated = resultText.length() > cfg.getMaxToolResultChars();
                        stepSummary = clip(resultText, cfg.getMaxToolResultChars());
                        modelText = stepSummary + (truncated ? "\n...[truncated]" : "");
                    }
                    if (InvestigationToolbox.QUERY_LOGS_BY_TRACE.equals(parsed.toolName())
                            || InvestigationToolbox.QUERY_BUSINESS_RECORD.equals(parsed.toolName())) {
                        toolbox.recordRuntimeReads(parsed.toolName(), stepSummary);
                    }
                    appendStep(recorder, counters, "TOOL_RESULT", clip(parsed.toolName(), 50), null,
                            stepSummary, toolResult.resultStatus(), refs, toolMs);
                    messages.add(ToolExecutionResultMessage.from(request, modelText));
                }
                touch(taskId, counters);
                continue;
            }

            // No tool requests: treat the model text as the structured final report.
            long validateStart = nanoClock.getAsLong();
            RuntimeReadTracker runtimeReads = toolbox.runtimeReads();
            InvestigationReportValidator.ValidationOutcome outcome = runtimeReads == null
                    ? reportValidator.validate(aiMessage.text(), task.getSnapshotId(), indexJob.getId(),
                            cfg.getMaxEvidenceItems(), readTracker)
                    : reportValidator.validate(aiMessage.text(), task.getSnapshotId(), indexJob.getId(),
                            cfg.getMaxEvidenceItems(), readTracker, runtimeReads, taskId);
            long validateMs = nanosToMs(nanoClock.getAsLong() - validateStart);
            if (outcome.valid()) {
                InvestigationReport report = outcome.report();
                String reportJson;
                try {
                    reportJson = objectMapper.writeValueAsString(report);
                } catch (Exception e) {
                    terminate(taskId, "FAILED", ErrorCode.REPORT_INVALID.name(),
                            "报告序列化失败", startedNanos, counters);
                    return;
                }
                appendStep(recorder, counters, "CONCLUSION", null, null,
                        conclusionSummary(report), "OK", conclusionEvidenceRefs(report), validateMs);
                touch(taskId, counters);
                long durationMs = nanosToMs(nanoClock.getAsLong() - startedNanos);
                int updated = taskMapper.markConcluded(taskId, reportJson, durationMs, LocalDateTime.now());
                if (updated != 1) {
                    log.warn("Investigation task {} was no longer INVESTIGATING; report not persisted", taskId);
                }
                log.info("Investigation task {} concluded: llmRounds={}, steps={}, toolCalls={}, validEvidence={}",
                        taskId, counters.llmRounds, counters.stepCount, counters.toolCallCount,
                        report.evidence() == null ? 0 : report.evidence().size());
                return;
            }
            if (forcedConclusion) {
                // No LLM round is left for a repair, so an invalid forced-conclusion report falls
                // back to the budget-exhausted termination that keeps the recorded steps.
                appendStep(recorder, counters, "THOUGHT", null, null,
                        clip("强制收尾报告未通过校验：" + outcome.errorMessage(), MAX_THOUGHT_CHARS),
                        null, null, 0L);
                terminate(taskId, BUDGET_EXCEEDED_STATUS, ErrorCode.BUDGET_EXCEEDED.name(),
                        "达到最大思考轮数预算（max-steps=" + maxSteps + "），强制收尾未生成合法报告："
                                + outcome.errorMessage() + "，已保留 " + counters.stepCount
                                + " 条步骤与已有证据，未生成结论", startedNanos, counters);
                return;
            }
            if (repairRoundsUsed < MAX_REPAIR_ROUNDS) {
                repairRoundsUsed++;
                appendStep(recorder, counters, "THOUGHT", null, null,
                        clip("报告结构不合法，要求模型修正后重试：" + outcome.errorMessage(), MAX_THOUGHT_CHARS),
                        null, null, 0L);
                messages.add(aiMessage);
                messages.add(UserMessage.from(InvestigationPrompts.repairPrompt(outcome.errorMessage())));
                touch(taskId, counters);
                continue;
            }
            terminate(taskId, "FAILED", ErrorCode.REPORT_INVALID.name(),
                    "报告结构不合法：" + outcome.errorMessage(), startedNanos, counters);
            return;
        }
        } finally {
            toolbox.clearRuntimeReads();
        }
    }

    private record ShapedResult(String text, List<EvidenceRef> refs) {
    }

    /**
     * Makes get_source truncation transparent: when the serialized SourceView exceeds the result
     * char budget, lines are dropped from the end and the JSON keeps {@code truncated=true},
     * {@code requestedEndLine} and {@code endLine} set to the last line actually returned. The
     * actually returned range is recorded in the read tracker and returned as the step evidence ref.
     * Returns null when the payload is not a readable SourceView JSON (the caller falls back to
     * plain clipping).
     */
    private ShapedResult shapeGetSourceResult(String raw, int maxChars, SourceReadTracker tracker) {
        JsonNode parsed;
        try {
            parsed = objectMapper.readTree(raw);
        } catch (Exception e) {
            return null;
        }
        if (parsed == null || !parsed.isObject() || !parsed.path("lines").isArray()
                || !parsed.hasNonNull("path")) {
            return null;
        }
        ObjectNode node = (ObjectNode) parsed;
        String path = node.path("path").asText(null);
        int startLine = node.path("startLine").asInt(0);
        int endLine = node.path("endLine").asInt(0);
        if (path == null || startLine < 1 || endLine < startLine) {
            return null;
        }
        if (raw.length() <= maxChars) {
            tracker.record(path, startLine, endLine);
            return new ShapedResult(raw, List.of(new EvidenceRef(path, startLine, endLine, null, null)));
        }
        ArrayNode lines = (ArrayNode) node.get("lines");
        node.put("truncated", true);
        node.put("requestedEndLine", endLine);
        int keep = lines.size();
        int keptEnd = startLine - 1;
        String text = null;
        while (keep >= 1) {
            ArrayNode kept = objectMapper.createArrayNode();
            for (int i = 0; i < keep; i++) {
                kept.add(lines.get(i));
            }
            node.set("lines", kept);
            JsonNode last = kept.get(keep - 1);
            keptEnd = last.has("line") ? last.get("line").asInt() : startLine + keep - 1;
            node.put("endLine", keptEnd);
            text = writeNode(node);
            if (text == null) {
                return null;
            }
            if (text.length() <= maxChars) {
                break;
            }
            keep--;
        }
        if (keep < 1) {
            node.set("lines", objectMapper.createArrayNode());
            node.put("endLine", startLine - 1);
            node.put("message", "单行内容超过结果长度上限，未返回任何行，请缩小读取范围");
            text = writeNode(node);
            if (text == null) {
                return null;
            }
            return new ShapedResult(text, List.of());
        }
        tracker.record(path, startLine, keptEnd);
        return new ShapedResult(text, List.of(new EvidenceRef(path, startLine, keptEnd, null, null)));
    }

    /**
     * When the search_code_content result exceeds the result char budget, trailing hits are dropped
     * and the JSON keeps {@code resultTruncated=true} with {@code returned} set to the hits actually
     * included. Only the context ranges of included hits are recorded as read.
     */
    private ShapedResult shapeSearchResult(String raw, List<EvidenceRef> refs, int maxChars,
                                           SourceReadTracker tracker) {
        JsonNode parsed;
        try {
            parsed = objectMapper.readTree(raw);
        } catch (Exception e) {
            return null;
        }
        if (parsed == null || !parsed.isObject() || !parsed.path("hits").isArray()) {
            return null;
        }
        if (raw.length() <= maxChars) {
            for (EvidenceRef ref : refs) {
                tracker.record(ref.file(), ref.startLine(), ref.endLine());
            }
            return new ShapedResult(raw, refs);
        }
        ObjectNode node = (ObjectNode) parsed;
        ArrayNode hits = (ArrayNode) node.get("hits");
        if (hits.isEmpty()) {
            return null;
        }
        int requestedPage = Math.max(1, node.path("page").asInt(1));
        int requestedSize = Math.max(1, node.path("size").asInt(hits.size()));
        node.put("resultTruncated", true);
        int keep = hits.size();
        String text = null;
        while (keep >= 1) {
            ArrayNode kept = objectMapper.createArrayNode();
            for (int i = 0; i < keep; i++) {
                kept.add(hits.get(i));
            }
            node.set("hits", kept);
            node.put("returned", keep);
            int nextPage = ((requestedPage - 1) * requestedSize + keep) / keep + 1;
            node.put("nextPage", nextPage);
            node.put("suggestedSize", keep);
            node.put("notice", "结果超过单次返回长度上限，本页仅返回前 " + keep
                    + " 条命中；请用 page=" + nextPage + "、size=" + keep
                    + " 继续读取本页剩余命中（或改用更具体的关键词重新搜索），不要只看已返回的命中下结论。");
            text = writeNode(node);
            if (text == null) {
                return null;
            }
            if (text.length() <= maxChars) {
                break;
            }
            keep--;
        }
        if (keep < 1 || text == null || text.length() > maxChars) {
            return null;
        }
        int keptCount = Math.min(keep, refs.size());
        List<EvidenceRef> outRefs = List.copyOf(refs.subList(0, keptCount));
        for (EvidenceRef ref : outRefs) {
            tracker.record(ref.file(), ref.startLine(), ref.endLine());
        }
        return new ShapedResult(text, outRefs);
    }

    private String writeNode(JsonNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (Exception e) {
            return null;
        }
    }

    private void touch(Long taskId, Counters counters) {
        taskMapper.updateCounters(taskId, counters.stepCount, counters.llmRounds,
                counters.toolCallCount, counters.duplicateCallCount);
    }

    private void terminate(Long taskId, String status, String errorCode, String message,
                           long startedNanos, Counters counters) {
        long durationMs = nanosToMs(nanoClock.getAsLong() - startedNanos);
        if (counters != null) {
            touch(taskId, counters);
        }
        int updated = taskMapper.markTerminated(taskId, status, errorCode, clip(message, 500), durationMs,
                LocalDateTime.now());
        if (updated != 1) {
            log.warn("Investigation task {} was no longer active when terminating with {}", taskId, status);
        }
        log.warn("Investigation task {} ended with {} ({}): {}", taskId, status, errorCode, clip(message, 200));
    }

    private void appendStep(StepRecorder recorder, Counters counters, String stepType, String toolName,
                            String toolArgs, String summary, String resultStatus, List<EvidenceRef> evidenceRefs,
                            Long durationMs) {
        InvestigationStep step = new InvestigationStep();
        step.setTaskId(recorder.taskId);
        step.setSeq(recorder.nextSeq++);
        step.setStepType(stepType);
        step.setToolName(toolName);
        step.setToolArgs(toolArgs == null ? null : clip(toolArgs, MAX_TOOL_ARGS_CHARS));
        step.setResultSummary(summary == null ? null : clip(summary, MAX_STEP_SUMMARY_CHARS));
        step.setResultStatus(resultStatus);
        if (evidenceRefs != null && !evidenceRefs.isEmpty()) {
            try {
                step.setEvidenceRefs(objectMapper.writeValueAsString(evidenceRefs));
            } catch (Exception e) {
                step.setEvidenceRefs(null);
            }
        }
        step.setDurationMs(durationMs);
        stepMapper.insert(step);
        counters.stepCount++;
    }

    private String errorJson(String code, String message) {
        try {
            return objectMapper.writeValueAsString(java.util.Map.of(
                    "error", java.util.Map.of("code", code, "message", message == null ? code : message)));
        } catch (Exception e) {
            return "{\"error\":{\"code\":\"" + code + "\",\"message\":\"tool error\"}}";
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }

    private String conclusionSummary(InvestigationReport report) {
        StringBuilder sb = new StringBuilder();
        sb.append("结论：").append(report.problemRestatement());
        if (report.rootCauseHypotheses() != null && !report.rootCauseHypotheses().isEmpty()) {
            RootCauseHypothesis first = report.rootCauseHypotheses().get(0);
            sb.append(" | 根因：").append(first.hypothesis());
        }
        sb.append(" | 置信度：").append(report.confidence());
        if (report.evidenceSummary() != null) {
            sb.append(" | 有效证据 ").append(report.evidenceSummary().valid())
                    .append("/").append(report.evidenceSummary().submitted());
        }
        return clip(sb.toString(), MAX_STEP_SUMMARY_CHARS);
    }

    private List<EvidenceRef> conclusionEvidenceRefs(InvestigationReport report) {
        Set<EvidenceRef> refs = new LinkedHashSet<>();
        if (report.evidence() != null) {
            for (ReportEvidenceItem item : report.evidence()) {
                String status = item.callEdge() == null ? null : item.callEdge().resolution();
                String callee = item.callEdge() == null ? null : item.callEdge().callee();
                refs.add(new EvidenceRef(item.file(), item.startLine(), item.endLine(), status, callee));
            }
        }
        return new ArrayList<>(refs);
    }

    private static long nanosToMs(long nanos) {
        return Math.max(0L, nanos / 1_000_000L);
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }
}
