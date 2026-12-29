package com.lin.repopilot.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.PatchRepairLoopMapper;
import com.lin.repopilot.mapper.PatchRepairRoundMapper;
import com.lin.repopilot.mapper.PatchSuggestionMapper;
import com.lin.repopilot.mapper.PatchValidationMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.model.dto.PatchRepairFeedback;
import com.lin.repopilot.model.dto.PatchRepairLoopView;
import com.lin.repopilot.model.dto.PatchRepairRoundView;
import com.lin.repopilot.model.dto.PatchRepairTestQualityView;
import com.lin.repopilot.model.dto.PatchRepairTrajectoryView;
import com.lin.repopilot.model.dto.SandboxValidationView;
import com.lin.repopilot.model.dto.TestQualitySummaryView;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.InvestigationTask;
import com.lin.repopilot.model.entity.PatchRepairLoop;
import com.lin.repopilot.model.entity.PatchRepairRound;
import com.lin.repopilot.model.entity.PatchSuggestion;
import com.lin.repopilot.model.entity.PatchValidation;
import com.lin.repopilot.model.entity.TicketInvestigation;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

/**
 * Phase 15 automatic patch repair loop. Only a model-generated latest patch on a FIXING ticket
 * whose failure is retryable (COMPILE_FAILED / TEST_FAILED, or generation-stage NO_VALID_EDITS /
 * PATCH_INVALID) may enter the loop. Each round builds structured feedback from the previous
 * failure, generates a new patch version synchronously with at most two chat() calls, then runs the
 * existing Docker sandbox validation synchronously. The loop itself writes only its own two tables
 * (patch_repair_loop / patch_repair_round); per-round patch, validation and test-quality rows go
 * through the existing generation/validation/test-quality services. It never changes ticket
 * status/lock_version, never writes ticket_audit and never calls G2/G3.
 * Rounds are capped by deterministic code (maxAutoRepairRounds, default 3); sandbox unavailability
 * stops the loop before any LLM call and never falls back to host execution.
 */
@Service
public class PatchRepairService {

    private static final Logger log = LoggerFactory.getLogger(PatchRepairService.class);

    public static final String LOOP_PENDING = "PENDING";
    public static final String LOOP_RUNNING = "RUNNING";
    public static final String LOOP_PASSED = "PASSED";
    public static final String LOOP_EXHAUSTED = "EXHAUSTED";
    public static final String LOOP_FAILED = "FAILED";

    public static final String ROUND_PENDING = "PENDING";
    public static final String ROUND_GENERATING = "GENERATING";
    public static final String ROUND_PASSED = "PASSED";
    public static final String ROUND_FAILED = "FAILED";

    public static final String STAGE_GENERATION = "GENERATION";
    public static final String STAGE_VALIDATION = "VALIDATION";

    public static final String ERR_REPAIR_ROUNDS_EXHAUSTED = "REPAIR_ROUNDS_EXHAUSTED";
    public static final String ERR_LLM_BUDGET_EXCEEDED = "LLM_BUDGET_EXCEEDED";
    public static final String ERR_SANDBOX_UNAVAILABLE = "SANDBOX_UNAVAILABLE";
    public static final String ERR_TICKET_STATE_CHANGED = "TICKET_STATE_CHANGED";
    public static final String ERR_REPAIR_INTERRUPTED = "REPAIR_INTERRUPTED";
    public static final String ERR_PATCH_REPAIR_ERROR = "PATCH_REPAIR_ERROR";
    public static final String ERR_REPAIR_QUEUE_FULL = "REPAIR_QUEUE_FULL";

    private static final int MAX_ERROR_CHARS = 500;
    private static final int MAX_SUMMARY_CHARS = 500;
    private static final int LLM_CALLS_PER_ROUND = 2;

    private final TicketService ticketService;
    private final BugTicketMapper ticketMapper;
    private final TicketInvestigationMapper ticketInvestigationMapper;
    private final InvestigationTaskMapper taskMapper;
    private final PatchSuggestionMapper patchMapper;
    private final PatchValidationMapper validationMapper;
    private final PatchRepairLoopMapper loopMapper;
    private final PatchRepairRoundMapper roundMapper;
    private final TestQualityService testQualityService;
    private final PatchGenerationService generationService;
    private final PatchValidationService validationService;
    private final PatchRepairFeedbackBuilder feedbackBuilder;
    private final SandboxRunner sandboxRunner;
    private final AppProperties properties;
    private final ThreadPoolTaskExecutor patchExecutor;
    private final RepositoryMutationLock mutationLock;
    private final ObjectMapper objectMapper;

    @Autowired
    public PatchRepairService(TicketService ticketService, BugTicketMapper ticketMapper,
                              TicketInvestigationMapper ticketInvestigationMapper,
                              InvestigationTaskMapper taskMapper, PatchSuggestionMapper patchMapper,
                              PatchValidationMapper validationMapper, PatchRepairLoopMapper loopMapper,
                              PatchRepairRoundMapper roundMapper, TestQualityService testQualityService,
                              PatchGenerationService generationService, PatchValidationService validationService,
                              PatchRepairFeedbackBuilder feedbackBuilder, SandboxRunner sandboxRunner,
                              AppProperties properties,
                              @Qualifier("patchExecutor") ThreadPoolTaskExecutor patchExecutor,
                              RepositoryMutationLock mutationLock, ObjectMapper objectMapper) {
        this.ticketService = ticketService;
        this.ticketMapper = ticketMapper;
        this.ticketInvestigationMapper = ticketInvestigationMapper;
        this.taskMapper = taskMapper;
        this.patchMapper = patchMapper;
        this.validationMapper = validationMapper;
        this.loopMapper = loopMapper;
        this.roundMapper = roundMapper;
        this.testQualityService = testQualityService;
        this.generationService = generationService;
        this.validationService = validationService;
        this.feedbackBuilder = feedbackBuilder;
        this.sandboxRunner = sandboxRunner;
        this.properties = properties;
        this.patchExecutor = patchExecutor;
        this.mutationLock = mutationLock;
        this.objectMapper = objectMapper.copy()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    public PatchRepairTrajectoryView startRepair(Long ticketId) {
        synchronized (mutationLock) {
            BugTicket ticket = ticketService.requireActive(ticketId);
            Resolved resolved = resolve(ticket);
            if (resolved.task() != null && resolved.patch() != null) {
                PatchRepairLoop existing = loopMapper.findByInitialPatch(ticketId, resolved.task().getId(),
                        resolved.patch().getId());
                if (existing != null) {
                    return trajectory(ticket, resolved, existing);
                }
                PatchRepairLoop latest = loopMapper.findLatestByTicketAndTask(ticketId, resolved.task().getId());
                if (latest != null && (LOOP_PENDING.equals(latest.getStatus())
                        || LOOP_RUNNING.equals(latest.getStatus()))) {
                    return trajectory(ticket, resolved, latest);
                }
                if (latest != null && LOOP_EXHAUSTED.equals(latest.getStatus())) {
                    throw new BizException(ErrorCode.PATCH_REPAIR_NOT_ALLOWED,
                            "该调查任务自动修复已达最大轮次（EXHAUSTED），不会再次自动重试");
                }
            }
            Trigger trigger = evaluateTrigger(ticket, resolved);
            if (!trigger.startable()) {
                throw new BizException(ErrorCode.PATCH_REPAIR_NOT_ALLOWED, trigger.reason());
            }
            int maxRounds = properties.getPatch().getMaxAutoRepairRounds();
            if (maxRounds < 1) {
                throw new BizException(ErrorCode.PATCH_REPAIR_NOT_ALLOWED,
                        "自动修复轮次上限为 0（repopilot.patch.max-auto-repair-rounds），拒绝启动");
            }
            PatchRepairLoop loop = new PatchRepairLoop();
            loop.setTicketId(ticketId);
            loop.setInvestigationTaskId(resolved.task().getId());
            loop.setInitialPatchSuggestionId(resolved.patch().getId());
            loop.setInitialPatchVersion(nvl(resolved.patch().getVersion()));
            loop.setInitialValidationId(trigger.initialValidationId());
            loop.setStatus(LOOP_PENDING);
            loop.setMaxRounds(maxRounds);
            loop.setRoundsUsed(0);
            try {
                loopMapper.insert(loop);
            } catch (DuplicateKeyException e) {
                // Another instance won the race on UNIQUE (ticket_id, task_id, initial_patch_id):
                // stay idempotent instead of returning 500.
                PatchRepairLoop concurrent = loopMapper.findByInitialPatch(ticketId,
                        resolved.task().getId(), resolved.patch().getId());
                if (concurrent == null) {
                    concurrent = loopMapper.findLatestByTicketAndTask(ticketId, resolved.task().getId());
                }
                if (concurrent != null) {
                    return trajectory(ticket, resolved, concurrent);
                }
                throw new BizException(ErrorCode.PATCH_REPAIR_NOT_ALLOWED,
                        "自动修复循环已由其他实例创建，请稍后查询轨迹");
            }
            Long loopId = loop.getId();
            try {
                patchExecutor.execute(() -> runLoop(loopId));
            } catch (RejectedExecutionException e) {
                finishLoop(loop, LOOP_FAILED, 0, resolved.patch(), trigger.initialValidationId(),
                        ERR_REPAIR_QUEUE_FULL,
                        "自动修复队列已满（队列容量 " + properties.getPatch().getQueueCapacity() + "），任务被拒绝执行",
                        LocalDateTime.now());
            }
            return trajectory(ticketService.requireActive(ticketId), resolve(ticketService.requireActive(ticketId)),
                    loopMapper.findById(loopId));
        }
    }

    public PatchRepairTrajectoryView getTrajectory(Long ticketId) {
        BugTicket ticket = ticketService.requireActive(ticketId);
        Resolved resolved = resolve(ticket);
        PatchRepairLoop loop = loopMapper.findLatestByTicketId(ticketId);
        return trajectory(ticket, resolved, loop);
    }

    /**
     * Runs one repair loop to a terminal state. Public for the executor lambda and unit tests.
     */
    public void runLoop(Long loopId) {
        PatchRepairLoop loop = loopMapper.findById(loopId);
        if (loop == null) {
            log.warn("Patch repair loop {} not found", loopId);
            return;
        }
        int marked = loopMapper.markRunning(loopId, LocalDateTime.now());
        if (marked != 1) {
            log.info("Patch repair loop {} was no longer PENDING; skipped", loopId);
            return;
        }
        int roundsUsed = 0;
        int totalLlmCalls = 0;
        PatchSuggestion sourcePatch = patchMapper.findById(loop.getInitialPatchSuggestionId());
        Long sourceValidationId = loop.getInitialValidationId();
        try {
            for (int roundNo = 1; roundNo <= loop.getMaxRounds(); roundNo++) {
                BugTicket ticket = ticketMapper.findById(loop.getTicketId());
                if (ticket == null || ticket.getDeletedAt() != null) {
                    finishLoop(loop, LOOP_FAILED, roundsUsed, sourcePatch, sourceValidationId,
                            "TICKET_NOT_FOUND", "工单不存在或已删除，自动修复循环停止", LocalDateTime.now());
                    return;
                }
                if (!"FIXING".equals(ticket.getStatus())) {
                    finishLoop(loop, LOOP_FAILED, roundsUsed, sourcePatch, sourceValidationId,
                            ERR_TICKET_STATE_CHANGED,
                            "工单状态已变更为 " + ticket.getStatus() + "，自动修复循环停止", LocalDateTime.now());
                    return;
                }
                if (sourcePatch == null) {
                    finishLoop(loop, LOOP_FAILED, roundsUsed, null, sourceValidationId,
                            "PATCH_NOT_FOUND", "上一轮补丁不存在，自动修复循环停止", LocalDateTime.now());
                    return;
                }
                String preflightError = sandboxRunner.preflight(properties.getSandbox());
                if (preflightError != null) {
                    finishLoop(loop, LOOP_FAILED, roundsUsed, sourcePatch, sourceValidationId,
                            ERR_SANDBOX_UNAVAILABLE,
                            clip("沙箱不可用，已拒绝执行（0 次 LLM 调用，不会在宿主机执行）：" + preflightError, 400),
                            LocalDateTime.now());
                    return;
                }
                if (totalLlmCalls >= maxLlmCalls(loop)) {
                    finishLoop(loop, LOOP_FAILED, roundsUsed, sourcePatch, sourceValidationId,
                            ERR_LLM_BUDGET_EXCEEDED,
                            clip("自动修复 LLM 调用达到上限（最多 " + loop.getMaxRounds() + " 轮 × 每轮 2 次 chat()）",
                                    400),
                            LocalDateTime.now());
                    return;
                }
                PatchValidation sourceValidation = sourceValidationId == null ? null
                        : validationMapper.findById(sourceValidationId);
                TestQualitySummaryView quality = sourceValidation == null ? null
                        : safeQuality(sourceValidation.getId());
                PatchRepairFeedback feedback = feedbackBuilder.build(roundNo, sourcePatch, sourceValidation,
                        quality, sourceValidation == null ? null : sourceValidation.getLogText());
                String feedbackJson = writeJson(feedback);
                String summary = clip(feedbackBuilder.summary(feedback), MAX_SUMMARY_CHARS);
                PatchRepairRound round = new PatchRepairRound();
                round.setLoopId(loopId);
                round.setTicketId(loop.getTicketId());
                round.setInvestigationTaskId(loop.getInvestigationTaskId());
                round.setRoundNo(roundNo);
                round.setStatus(ROUND_PENDING);
                round.setSourcePatchSuggestionId(sourcePatch.getId());
                round.setSourcePatchVersion(nvl(sourcePatch.getVersion()));
                round.setSourceValidationId(sourceValidationId);
                round.setFeedbackSummary(summary);
                round.setFeedbackJson(feedbackJson);
                roundMapper.insert(round);
                Long roundId = round.getId();
                roundMapper.markGenerating(roundId, LocalDateTime.now());

                PatchGenerationService.GenerationOutcome outcome;
                try {
                    outcome = generationService.generateRepairVersion(loop.getInvestigationTaskId(),
                            new PatchPromptBuilder.RepairContext(roundNo, summary, feedback,
                                    sourcePatch.getDiffText()));
                } catch (RuntimeException e) {
                    String generationError = safeMessage("修复补丁生成异常：" + failureText(e));
                    roundMapper.markFinished(roundId, ROUND_FAILED, STAGE_GENERATION, null, null, null,
                            null, null, null, null, null, 0, ERR_PATCH_REPAIR_ERROR,
                            generationError, LocalDateTime.now());
                    finishLoop(loop, LOOP_FAILED, roundsUsed, sourcePatch, sourceValidationId,
                            ERR_PATCH_REPAIR_ERROR, generationError, LocalDateTime.now());
                    return;
                }
                int calls = Math.max(0, outcome.llmCalls());
                totalLlmCalls += calls;
                PatchSuggestion generated = outcome.patch();
                Long generatedId = generated == null ? null : generated.getId();
                Integer generatedVersion = generated == null ? null : generated.getVersion();
                String modelName = generated == null ? null : generated.getModelName();
                if (calls > LLM_CALLS_PER_ROUND || totalLlmCalls > maxLlmCalls(loop)) {
                    // Deterministic budget guard: at most 2 chat() calls per round and 2 * maxRounds
                    // overall. If a generation ever exceeds this, stop immediately without validation.
                    roundMapper.markFinished(roundId, ROUND_FAILED, STAGE_GENERATION, generatedId, generatedVersion,
                            modelName, null, null, null, null, null, calls, ERR_LLM_BUDGET_EXCEEDED,
                            "本轮 chat() 调用超过 2 次上限，停止自动修复", LocalDateTime.now());
                    roundsUsed = roundNo;
                    loopMapper.updateRoundsUsed(loopId, roundsUsed);
                    finishLoop(loop, LOOP_FAILED, roundsUsed, generated, null, ERR_LLM_BUDGET_EXCEEDED,
                            clip("自动修复 LLM 调用超过上限（最多 " + loop.getMaxRounds()
                                    + " 轮 × 每轮 2 次 chat()），已停止", MAX_ERROR_CHARS), LocalDateTime.now());
                    return;
                }

                if (generated == null || !"READY".equals(generated.getStatus())) {
                    String errorCode = generated == null ? "PATCH_FAILED" : generated.getErrorCode();
                    String errorMessage = generated == null ? "修复补丁生成结果缺失" : generated.getErrorMessage();
                    roundMapper.markFinished(roundId, ROUND_FAILED, STAGE_GENERATION, generatedId, generatedVersion,
                            modelName, null, null, null, null, null, calls, safeCode(errorCode),
                            safeMessage(errorMessage), LocalDateTime.now());
                    roundsUsed = roundNo;
                    loopMapper.updateRoundsUsed(loopId, roundsUsed);
                    boolean retryable = isRetryableGenerationError(errorCode);
                    if (retryable && roundNo < loop.getMaxRounds()
                            && totalLlmCalls < maxLlmCalls(loop)) {
                        sourcePatch = generated;
                        sourceValidationId = null;
                        continue;
                    }
                    if (retryable) {
                        finishLoop(loop, LOOP_EXHAUSTED, roundsUsed, generated, null,
                                ERR_REPAIR_ROUNDS_EXHAUSTED,
                                safeMessage("已达最大自动修复轮次 " + loop.getMaxRounds() + "，最终生成失败："
                                        + errorCode), LocalDateTime.now());
                    } else {
                        finishLoop(loop, LOOP_FAILED, roundsUsed, generated, null,
                                errorCode == null || errorCode.isBlank() ? "PATCH_REPAIR_FAILED" : errorCode,
                                safeMessage(errorMessage), LocalDateTime.now());
                    }
                    return;
                }
                // Generation succeeded: persist the generated patch/version/model/call count and
                // move the round to VALIDATING before the sandbox validation starts.
                int validating = roundMapper.markGenerated(roundId, generatedId, generatedVersion, modelName, calls);
                if (validating != 1) {
                    log.warn("Patch repair round {} was not marked VALIDATING (updated={})", roundId, validating);
                }

                SandboxValidationView validation;
                try {
                    validation = validationService.validateForRepair(generated.getId());
                } catch (BizException e) {
                    String code = e.errorCode() == null ? ERR_SANDBOX_UNAVAILABLE : e.errorCode().name();
                    String message = safeMessage(e.getMessage());
                    roundMapper.markFinished(roundId, ROUND_FAILED, STAGE_VALIDATION, generatedId, generatedVersion,
                            modelName, null, null, null, null, null, calls, safeCode(code),
                            message, LocalDateTime.now());
                    roundsUsed = roundNo;
                    loopMapper.updateRoundsUsed(loopId, roundsUsed);
                    finishLoop(loop, LOOP_FAILED, roundsUsed, generated, null, code,
                            message, LocalDateTime.now());
                    return;
                } catch (RuntimeException e) {
                    String message = safeMessage("沙箱验证异常：" + failureText(e));
                    roundMapper.markFinished(roundId, ROUND_FAILED, STAGE_VALIDATION, generatedId, generatedVersion,
                            modelName, null, null, null, null, null, calls, "SANDBOX_ERROR",
                            message, LocalDateTime.now());
                    roundsUsed = roundNo;
                    loopMapper.updateRoundsUsed(loopId, roundsUsed);
                    finishLoop(loop, LOOP_FAILED, roundsUsed, generated, null, "SANDBOX_ERROR",
                            message, LocalDateTime.now());
                    return;
                }
                TestQualitySummaryView qualityAfter = safeQuality(validation.id());
                Long qualityId = qualityAfter == null ? null : qualityAfter.id();
                String validationStatus = validation.status();
                boolean passed = "PASSED".equals(validationStatus);
                boolean retryable = "COMPILE_FAILED".equals(validationStatus)
                        || "TEST_FAILED".equals(validationStatus);
                String roundStatus = passed ? ROUND_PASSED : ROUND_FAILED;
                String failureStage = passed ? null : STAGE_VALIDATION;
                String validationErrorCode = validation.errorCode();
                String validationErrorMessage = validation.errorMessage();
                String safeValidationErrorCode = safeCode(validationErrorCode);
                String safeValidationErrorMessage = safeMessage(validationErrorMessage);
                roundMapper.markFinished(roundId, roundStatus, failureStage, generatedId, generatedVersion,
                        modelName, validation.id(), validationStatus, safeValidationErrorCode,
                        safeValidationErrorMessage, qualityId, calls,
                        passed ? null : (validationErrorCode == null || validationErrorCode.isBlank()
                                ? validationStatus : safeValidationErrorCode),
                        passed ? null : safeValidationErrorMessage, LocalDateTime.now());
                roundsUsed = roundNo;
                loopMapper.updateRoundsUsed(loopId, roundsUsed);
                if (passed) {
                    finishLoop(loop, LOOP_PASSED, roundsUsed, generated, validation.id(), null, null,
                            LocalDateTime.now());
                    return;
                }
                if (retryable && roundNo < loop.getMaxRounds()) {
                    sourcePatch = generated;
                    sourceValidationId = validation.id();
                    continue;
                }
                if (retryable) {
                    finishLoop(loop, LOOP_EXHAUSTED, roundsUsed, generated, validation.id(),
                            ERR_REPAIR_ROUNDS_EXHAUSTED,
                            safeMessage("已达最大自动修复轮次 " + loop.getMaxRounds() + "，最终验证状态："
                                    + validationStatus + (validationErrorMessage == null ? ""
                                    : "（" + validationErrorMessage + "）")),
                            LocalDateTime.now());
                    return;
                }
                String code = validationErrorCode == null || validationErrorCode.isBlank()
                        ? validationStatus : validationErrorCode;
                finishLoop(loop, LOOP_FAILED, roundsUsed, generated, validation.id(), code,
                        safeValidationErrorMessage, LocalDateTime.now());
                return;
            }
            finishLoop(loop, LOOP_EXHAUSTED, roundsUsed, sourcePatch, sourceValidationId,
                    ERR_REPAIR_ROUNDS_EXHAUSTED, "已达到最大自动修复轮次", LocalDateTime.now());
        } catch (RuntimeException e) {
            log.error("Patch repair loop {} crashed with {}", loopId, e.getClass().getName());
            finishLoop(loop, LOOP_FAILED, roundsUsed, sourcePatch, sourceValidationId, ERR_PATCH_REPAIR_ERROR,
                    safeMessage("自动修复循环异常：" + failureText(e)), LocalDateTime.now());
        }
    }

    private void finishLoop(PatchRepairLoop loop, String status, int roundsUsed, PatchSuggestion finalPatch,
                            Long finalValidationId, String errorCode, String errorMessage, LocalDateTime now) {
        Long patchId = finalPatch == null ? null : finalPatch.getId();
        Integer patchVersion = finalPatch == null ? null : finalPatch.getVersion();
        String maskedCode = safeCode(errorCode);
        String maskedMessage = safeMessage(errorMessage);
        int updated = loopMapper.finish(loop.getId(), status, roundsUsed, patchId, patchVersion, finalValidationId,
                maskedCode, maskedMessage, now);
        if (updated == 1) {
            log.info("Patch repair loop {} finished: status={}, roundsUsed={}, finalPatchId={}, errorCode={}",
                    loop.getId(), status, roundsUsed, patchId, maskedCode);
        }
    }

    private static int maxLlmCalls(PatchRepairLoop loop) {
        return loop.getMaxRounds() * LLM_CALLS_PER_ROUND;
    }

    private Trigger evaluateTrigger(BugTicket ticket, Resolved resolved) {
        if (!"FIXING".equals(ticket.getStatus())) {
            return Trigger.no("仅 FIXING 状态工单可启动自动修复（当前状态：" + ticket.getStatus() + "）");
        }
        InvestigationTask task = resolved.task();
        if (task == null) {
            return Trigger.no("工单尚无关联调查任务，无法启动自动修复");
        }
        if (!"CONCLUDED".equals(task.getStatus())) {
            return Trigger.no("最新关联调查任务尚未得出结论（当前状态：" + task.getStatus() + "），无法启动自动修复");
        }
        PatchSuggestion patch = resolved.patch();
        if (patch == null) {
            return Trigger.no("最新关联调查任务尚未生成补丁建议，无法启动自动修复");
        }
        String model = patch.getModelName();
        if (model == null || model.isBlank()) {
            return Trigger.no("最新补丁缺少来源模型标识，无法确认模型来源，拒绝自动修复");
        }
        String lowerModel = model.toLowerCase(Locale.ROOT);
        if (lowerModel.startsWith("manual-")) {
            return Trigger.no("manual-* 人工补丁拒绝进入自动修复，保持人工来源明示");
        }
        if (lowerModel.contains("glm-4-plus")) {
            return Trigger.no("禁止使用 glm-4-plus，拒绝自动修复");
        }
        if ("READY".equals(patch.getStatus())) {
            PatchValidation validation = resolved.validation();
            if (validation == null) {
                return Trigger.no("最新补丁尚未进行沙箱验证，无法启动自动修复");
            }
            String validationStatus = validation.getStatus();
            if ("PENDING".equals(validationStatus) || "RUNNING".equals(validationStatus)) {
                return Trigger.no("最新沙箱验证仍在进行中（" + validationStatus + "），无法启动自动修复");
            }
            if ("PASSED".equals(validationStatus)) {
                return Trigger.no("最新沙箱验证已通过（PASSED），无需自动修复；请走 G2 人工审核");
            }
            if ("COMPILE_FAILED".equals(validationStatus) || "TEST_FAILED".equals(validationStatus)) {
                return Trigger.yes(validation.getId());
            }
            return Trigger.no("不可修复的沙箱失败（" + validationStatus + "），不进入自动修复");
        }
        if ("FAILED".equals(patch.getStatus())) {
            if (isRetryableGenerationError(patch.getErrorCode())) {
                return Trigger.yes(null);
            }
            return Trigger.no("不可修复的生成失败（" + patch.getErrorCode() + "），不进入自动修复");
        }
        return Trigger.no("最新补丁仍在生成中（" + patch.getStatus() + "），无法启动自动修复");
    }

    private static boolean isRetryableGenerationError(String errorCode) {
        return "NO_VALID_EDITS".equals(errorCode) || "PATCH_INVALID".equals(errorCode);
    }

    private Resolved resolve(BugTicket ticket) {
        TicketInvestigation latest = ticketInvestigationMapper.findLatestByTicketId(ticket.getId());
        Long taskId = latest == null ? null : latest.getInvestigationTaskId();
        InvestigationTask task = taskId == null ? null : taskMapper.findById(taskId);
        PatchSuggestion patch = task == null ? null : patchMapper.findLatestByTaskId(task.getId());
        PatchValidation validation = patch == null ? null : validationMapper.findLatestByPatchId(patch.getId());
        return new Resolved(task, patch, validation);
    }

    private PatchRepairTrajectoryView trajectory(BugTicket ticket, Resolved resolved, PatchRepairLoop loop) {
        Trigger trigger = evaluateTrigger(ticket, resolved);
        int maxRounds = properties.getPatch().getMaxAutoRepairRounds();
        boolean canStart = trigger.startable() && maxRounds >= 1;
        String blockReason = trigger.reason();
        if (canStart && resolved.task() != null && resolved.patch() != null && loop != null
                && resolved.task().getId().equals(loop.getInvestigationTaskId())) {
            String status = loop.getStatus();
            if (LOOP_PENDING.equals(status) || LOOP_RUNNING.equals(status)) {
                canStart = false;
                blockReason = "修复循环进行中（" + status + "）";
            } else if (LOOP_EXHAUSTED.equals(status)) {
                canStart = false;
                blockReason = "已达最大自动修复轮次（EXHAUSTED），不会再次自动重试";
            } else if (LOOP_PASSED.equals(status)) {
                canStart = false;
                blockReason = "修复循环已通过（PASSED），请走 G2 人工审核";
            } else if (LOOP_FAILED.equals(status)) {
                canStart = false;
                blockReason = "修复循环已停止（" + loop.getErrorCode() + "）：" + loop.getErrorMessage();
            } else if (resolved.patch().getId().equals(loop.getInitialPatchSuggestionId())) {
                canStart = false;
                blockReason = "该初始补丁已存在修复循环（" + status + "），重复启动将幂等返回";
            }
        } else if (canStart && maxRounds < 1) {
            canStart = false;
            blockReason = "自动修复轮次上限为 0（repopilot.patch.max-auto-repair-rounds）";
        }
        List<PatchRepairRoundView> rounds = loop == null ? List.of()
                : roundMapper.findByLoopId(loop.getId()).stream().map(this::toRoundView).toList();
        PatchSuggestion patch = resolved.patch();
        PatchValidation validation = resolved.validation();
        return new PatchRepairTrajectoryView(
                ticket.getId(),
                ticket.getStatus(),
                ticket.getLockVersion(),
                resolved.task() == null ? null : resolved.task().getId(),
                patch == null ? null : patch.getId(),
                patch == null ? null : nvl(patch.getVersion()),
                patch == null ? null : patch.getStatus(),
                patch == null ? null : patch.getModelName(),
                validation == null ? null : validation.getId(),
                validation == null ? null : validation.getStatus(),
                canStart,
                blockReason,
                maxRounds,
                loop == null ? null : toLoopView(loop),
                rounds);
    }

    private PatchRepairLoopView toLoopView(PatchRepairLoop loop) {
        return new PatchRepairLoopView(loop.getId(), loop.getTicketId(), loop.getInvestigationTaskId(),
                loop.getInitialPatchSuggestionId(), nvl(loop.getInitialPatchVersion()), loop.getInitialValidationId(),
                loop.getStatus(), nvl(loop.getMaxRounds()), nvl(loop.getRoundsUsed()),
                loop.getFinalPatchSuggestionId(), loop.getFinalPatchVersion(), loop.getFinalValidationId(),
                loop.getErrorCode(), loop.getErrorMessage(), loop.getCreatedAt(), loop.getStartedAt(),
                loop.getFinishedAt());
    }

    private PatchRepairRoundView toRoundView(PatchRepairRound round) {
        PatchRepairFeedback feedback = null;
        if (round.getFeedbackJson() != null && !round.getFeedbackJson().isBlank()) {
            try {
                feedback = objectMapper.readValue(round.getFeedbackJson(), PatchRepairFeedback.class);
            } catch (Exception e) {
                log.warn("Failed to parse repair feedback JSON for round {}: {}", round.getId(),
                        e.getClass().getSimpleName());
            }
        }
        PatchSuggestion generated = round.getGeneratedPatchSuggestionId() == null ? null
                : patchMapper.findById(round.getGeneratedPatchSuggestionId());
        String generatedDiff = generated != null && "READY".equals(generated.getStatus())
                ? generated.getDiffText() : null;
        PatchRepairTestQualityView testQuality = null;
        if (round.getTestQualitySummaryId() != null) {
            try {
                TestQualitySummaryView quality = testQualityService.getByValidationId(round.getValidationId());
                if (quality != null) {
                    testQuality = toTestQualityView(quality);
                }
            } catch (RuntimeException e) {
                log.warn("Failed to load test quality for repair round {}: {}", round.getId(),
                        e.getClass().getSimpleName());
            }
        }
        return new PatchRepairRoundView(
                round.getId(),
                round.getLoopId(),
                nvl(round.getRoundNo()),
                round.getStatus(),
                round.getFailureStage(),
                round.getSourcePatchSuggestionId(),
                nvl(round.getSourcePatchVersion()),
                round.getSourceValidationId(),
                round.getFeedbackSummary(),
                feedback,
                round.getGeneratedPatchSuggestionId(),
                round.getGeneratedPatchVersion(),
                round.getPatchModelName(),
                generated == null ? null : generated.getStatus(),
                generatedDiff,
                generated == null ? null : generated.getErrorCode(),
                generated == null ? null : generated.getErrorMessage(),
                round.getValidationId(),
                round.getValidationStatus(),
                round.getValidationErrorCode(),
                round.getValidationErrorMessage(),
                testQuality,
                nvl(round.getLlmCallCount()),
                round.getErrorCode(),
                round.getErrorMessage(),
                round.getCreatedAt(),
                round.getStartedAt(),
                round.getFinishedAt());
    }

    private static PatchRepairTestQualityView toTestQualityView(TestQualitySummaryView quality) {
        return new PatchRepairTestQualityView(quality.id(), quality.reportStatus(), quality.reasonCode(),
                quality.reason(), quality.testVerdict(), quality.totalCount(), quality.passedCount(),
                quality.failedCount(), quality.errorCount(), quality.skippedCount(), quality.caseDurationMs(),
                quality.baselineValidationId(), quality.baselineReportStatus(), quality.compareStatus(),
                quality.compareNote(), quality.newFailureCount(), quality.fixedFailureCount(),
                quality.unchangedFailureCount());
    }

    private TestQualitySummaryView safeQuality(Long validationId) {
        if (validationId == null) {
            return null;
        }
        try {
            return testQualityService.getByValidationId(validationId);
        } catch (RuntimeException e) {
            log.warn("Failed to load test quality for validation {}: {}", validationId,
                    e.getClass().getSimpleName());
            return null;
        }
    }

    private String writeJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            log.warn("Failed to serialize repair feedback JSON: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    private static String failureText(RuntimeException e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    /** Masks and bounds a persisted error message (fail-closed via the feedback builder). */
    private String safeMessage(String raw) {
        return clip(feedbackBuilder.sanitize(raw), MAX_ERROR_CHARS);
    }

    /** Bounds an internal error code (codes are fixed identifiers, not free text). */
    private static String safeCode(String raw) {
        return clip(raw, 40);
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }

    private static int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    private record Resolved(InvestigationTask task, PatchSuggestion patch, PatchValidation validation) {
    }

    private record Trigger(boolean startable, String reason, Long initialValidationId) {
        static Trigger yes(Long validationId) {
            return new Trigger(true, null, validationId);
        }

        static Trigger no(String reason) {
            return new Trigger(false, reason, null);
        }
    }
}
