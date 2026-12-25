package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.TicketPatchDeliveryMapper;
import com.lin.repopilot.mapper.TicketPatchReviewMapper;
import com.lin.repopilot.model.dto.PatchCandidateView;
import com.lin.repopilot.model.dto.PatchDeliveryView;
import com.lin.repopilot.model.dto.PatchReviewRequest;
import com.lin.repopilot.model.dto.PatchReviewView;
import com.lin.repopilot.model.dto.TicketPatchReviewView;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.PatchSuggestion;
import com.lin.repopilot.model.entity.PatchValidation;
import com.lin.repopilot.model.entity.TicketPatchDelivery;
import com.lin.repopilot.model.entity.TicketPatchReview;
import com.lin.repopilot.service.PatchReviewSupport.ResolvedCandidate;
import com.lin.repopilot.service.TicketStateMachine.Action;
import com.lin.repopilot.service.TicketStateMachine.Status;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * G2 patch review: approve (FIXING -> VERIFYING), reject (FIXING -> FIXING, lock_version + 1,
 * a new patch version can be generated immediately) and request rework (FIXING -> WAITING_REVIEW,
 * must pass G1 again). Every decision is bound to the exact server-resolved patch row, its latest
 * sandbox validation row and the SHA-256 of the stored diff. Approval/rework require the latest
 * validation to be PASSED; rejection is allowed for any finished validation (including failed /
 * environment-failed runs), because non-PASSED patches must never be approved and there is no
 * exemption path. Review rows are append-only and only ticket_id has a foreign key.
 */
@Service
public class PatchReviewService {

    public static final String DECISION_APPROVED = "APPROVED";
    public static final String DECISION_REJECTED = "REJECTED";
    public static final String DECISION_REWORK_REQUESTED = "REWORK_REQUESTED";
    public static final int REVIEWER_MAX_CHARS = 64;
    public static final int REASON_MAX_CHARS = 500;

    private final BugTicketMapper ticketMapper;
    private final TicketPatchReviewMapper reviewMapper;
    private final TicketPatchDeliveryMapper deliveryMapper;
    private final PatchReviewSupport support;
    private final TicketService ticketService;
    private final TicketAuditService auditService;
    private final TicketTextProcessor textProcessor;
    private final TransactionTemplate transactionTemplate;
    private final TicketMutationLock ticketLock;

    public PatchReviewService(BugTicketMapper ticketMapper, TicketPatchReviewMapper reviewMapper,
                              TicketPatchDeliveryMapper deliveryMapper, PatchReviewSupport support,
                              TicketService ticketService, TicketAuditService auditService,
                              TicketTextProcessor textProcessor, PlatformTransactionManager transactionManager,
                              TicketMutationLock ticketLock) {
        this.ticketMapper = ticketMapper;
        this.reviewMapper = reviewMapper;
        this.deliveryMapper = deliveryMapper;
        this.support = support;
        this.ticketService = ticketService;
        this.auditService = auditService;
        this.textProcessor = textProcessor;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.ticketLock = ticketLock;
    }

    public TicketPatchReviewView getOverview(Long ticketId) {
        BugTicket ticket = ticketService.requireActive(ticketId);
        ResolvedCandidate candidate = support.resolve(ticketId);
        List<TicketPatchReview> reviewRows = reviewMapper.findByTicketId(ticketId);
        List<TicketPatchDelivery> deliveryRows = deliveryMapper.findByTicketId(ticketId);
        TicketPatchReview latestReview = reviewRows.isEmpty() ? null : reviewRows.get(0);
        TicketPatchDelivery delivery = deliveryRows.isEmpty() ? null : deliveryRows.get(0);
        return buildView(ticket, candidate, reviewRows, latestReview, deliveryRows, delivery);
    }

    public PatchReviewView getReview(Long ticketId, Long reviewId) {
        ticketService.requireActive(ticketId);
        TicketPatchReview review = reviewId == null ? null : reviewMapper.findById(reviewId);
        if (review == null || !ticketId.equals(review.getTicketId())) {
            throw new BizException(ErrorCode.PATCH_REVIEW_NOT_FOUND, "补丁审核记录不存在");
        }
        return PatchReviewSupport.toReviewView(review);
    }

    public TicketPatchReviewView review(Long ticketId, PatchReviewRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        Decision decision = parseDecision(request.decision());
        String reviewer = textProcessor.requireActor(request.reviewer(), "审核人 reviewer");
        String reason = decision == Decision.APPROVED
                ? textProcessor.optionalMultiLine(request.reason(), "审核理由 reason", REASON_MAX_CHARS)
                : textProcessor.requireText(request.reason(), "审核理由 reason", REASON_MAX_CHARS);
        synchronized (ticketLock) {
            transactionTemplate.executeWithoutResult(status -> applyReview(ticketId, decision, reviewer, reason));
            return getOverview(ticketId);
        }
    }

    private void applyReview(Long ticketId, Decision decision, String reviewer, String reason) {
        BugTicket ticket = ticketService.requireActive(ticketId);
        Status current = TicketStateMachine.parse(ticket.getStatus());
        ResolvedCandidate candidate = support.resolve(ticketId);
        TicketPatchReview latest = reviewMapper.findLatestByTicketId(ticketId);

        if (latest != null && DECISION_APPROVED.equals(latest.getDecision())) {
            boolean exact = PatchReviewSupport.sameTuple(latest, candidate);
            if (decision == Decision.APPROVED && exact
                    && (current == Status.VERIFYING || current == Status.RESOLVED)) {
                // Exact repeated approval of the latest effective review: idempotent 200, no audit.
                return;
            }
            if (current == Status.VERIFYING || current == Status.RESOLVED) {
                throw new BizException(ErrorCode.PATCH_REVIEW_CONFLICT,
                        decision == Decision.APPROVED
                                ? "该工单已批准补丁，但当前补丁版本、验证记录或 diff 哈希与已批准记录不一致"
                                : "该工单已批准补丁，不能重复审核或变更审核结论");
            }
            throw new BizException(ErrorCode.PATCH_REVIEW_CONFLICT,
                    "工单存在已批准记录但当前状态为 " + current + "，无法再次审核");
        }

        Action action = actionFor(decision);
        Status target = TicketStateMachine.next(current, action);

        if (latest != null && PatchReviewSupport.sameTuple(latest, candidate)) {
            throw new BizException(ErrorCode.PATCH_REVIEW_CONFLICT,
                    "当前补丁版本与验证结果已存在审核记录（" + latest.getDecision()
                            + "），请生成新补丁版本或重新验证后再审核");
        }

        PatchSuggestion patch = candidate.patch();
        PatchValidation validation = candidate.validation();
        if (candidate.investigationTaskId() == null) {
            throw notApprovable("工单尚无关联调查任务，无法审核补丁");
        }
        if (patch == null) {
            throw notApprovable("最新关联调查任务尚未生成补丁建议，无法审核");
        }
        if (!"READY".equals(patch.getStatus()) || patch.getDiffText() == null || patch.getDiffText().isBlank()) {
            throw notApprovable("仅 READY 且 diff 非空的补丁可审核（当前状态：" + patch.getStatus() + "）");
        }
        if (!candidate.investigationTaskId().equals(patch.getInvestigationTaskId())) {
            throw notApprovable("补丁不属于最新关联调查任务，无法审核");
        }
        if (validation == null) {
            throw notApprovable("该补丁版本尚未进行沙箱验证，无法审核");
        }
        String validationStatus = validation.getStatus();
        if ("PENDING".equals(validationStatus) || "RUNNING".equals(validationStatus)) {
            throw notApprovable("沙箱验证尚未完成（当前状态：" + validationStatus + "），无法审核");
        }
        if (decision != Decision.REJECTED && !"PASSED".equals(validationStatus)) {
            throw notApprovable("沙箱验证未通过（当前状态：" + validationStatus + "），不得"
                    + (decision == Decision.APPROVED ? "批准" : "返工") + "；无豁免通道");
        }
        if (candidate.diffHash() == null) {
            throw notApprovable("补丁 diff 为空，无法计算 diff 哈希");
        }

        TicketPatchReview review = new TicketPatchReview();
        review.setTicketId(ticketId);
        review.setInvestigationTaskId(candidate.investigationTaskId());
        review.setPatchSuggestionId(patch.getId());
        review.setPatchVersion(patch.getVersion());
        review.setPatchValidationId(validation.getId());
        review.setDiffHash(candidate.diffHash());
        review.setDecision(decision.name());
        review.setReviewer(reviewer);
        review.setReason(reason);
        review.setCreatedAt(LocalDateTime.now());
        reviewMapper.insert(review);
        if (review.getId() == null) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "补丁审核记录写入失败");
        }
        int rows = ticketMapper.transitionStatus(ticketId, current.name(), target.name(),
                ticket.getLockVersion(), null);
        if (rows != 1) {
            throw ticketService.conflictOrTransition(ticketId, current);
        }
        Map<String, Object> detail = TicketService.detail(
                "investigationTaskId", candidate.investigationTaskId(),
                "patchSuggestionId", patch.getId(),
                "patchVersion", patch.getVersion(),
                "patchValidationId", validation.getId(),
                "diffHash", candidate.diffHash());
        if (reason != null) {
            detail.put("reason", reason);
        }
        auditService.record(ticketId, "PATCH_REVIEW", review.getId(), action.name(),
                current.name(), target.name(), "HUMAN", reviewer, detail);
    }

    private TicketPatchReviewView buildView(BugTicket ticket, ResolvedCandidate candidate,
                                            List<TicketPatchReview> reviewRows, TicketPatchReview latestReview,
                                            List<TicketPatchDelivery> deliveryRows, TicketPatchDelivery delivery) {
        PatchSuggestion patch = candidate.patch();
        PatchValidation validation = candidate.validation();
        String status = ticket.getStatus();
        boolean ready = patch != null && "READY".equals(patch.getStatus())
                && patch.getDiffText() != null && !patch.getDiffText().isBlank() && candidate.diffHash() != null;
        boolean validationTerminal = validation != null
                && !"PENDING".equals(validation.getStatus()) && !"RUNNING".equals(validation.getStatus());
        boolean passed = validation != null && "PASSED".equals(validation.getStatus());
        boolean sameTuple = PatchReviewSupport.sameTuple(latestReview, candidate);
        boolean approvedLatest = latestReview != null && DECISION_APPROVED.equals(latestReview.getDecision());

        boolean canApprove = Status.FIXING.name().equals(status) && ready && passed && !sameTuple
                && !approvedLatest;
        boolean canReject = Status.FIXING.name().equals(status) && ready && validationTerminal && !sameTuple
                && !approvedLatest;
        boolean canRework = canApprove;
        boolean canDeliver = Status.VERIFYING.name().equals(status) && approvedLatest && ready && passed
                && sameTuple && delivery == null;

        String approvalBlockReason = canApprove ? null
                : approvalBlockReason(status, candidate, ready, validation, validationTerminal, passed,
                        sameTuple, approvedLatest, latestReview);
        String deliveryBlockReason = canDeliver ? null
                : deliveryBlockReason(status, candidate, ready, validation, passed, sameTuple, approvedLatest,
                        latestReview, delivery);

        PatchCandidateView candidateView = patch == null ? null : new PatchCandidateView(
                candidate.investigationTaskId(),
                patch.getId(),
                patch.getVersion() == null ? 0 : patch.getVersion(),
                patch.getStatus(),
                patch.getModelName(),
                "READY".equals(patch.getStatus()) ? patch.getDiffText() : null,
                candidate.diffHash(),
                validation == null ? null : validation.getId(),
                validation == null ? null : validation.getStatus(),
                validation == null ? null : validation.getErrorCode(),
                validation == null ? null : validation.getErrorMessage(),
                validation == null ? null : validation.getDurationMs(),
                validation == null ? null : validation.getFinishedAt());

        List<PatchReviewView> reviews = reviewRows.stream().map(PatchReviewSupport::toReviewView).toList();
        List<PatchDeliveryView> deliveries = deliveryRows.stream().map(PatchReviewSupport::toDeliveryView).toList();
        return new TicketPatchReviewView(ticket.getId(), status, ticket.getLockVersion(),
                candidate.investigationTaskId(), candidateView,
                latestReview == null ? null : PatchReviewSupport.toReviewView(latestReview),
                reviews,
                delivery == null ? null : PatchReviewSupport.toDeliveryView(delivery),
                deliveries,
                canApprove, canReject, canRework, canDeliver, approvalBlockReason, deliveryBlockReason);
    }

    private static String approvalBlockReason(String status, ResolvedCandidate candidate, boolean ready,
                                              PatchValidation validation, boolean validationTerminal,
                                              boolean passed, boolean sameTuple, boolean approvedLatest,
                                              TicketPatchReview latestReview) {
        if (!Status.FIXING.name().equals(status)) {
            if (approvedLatest && (Status.VERIFYING.name().equals(status) || Status.RESOLVED.name().equals(status))) {
                return "补丁已批准，当前状态为 " + status + "，无需再次审核";
            }
            return "当前状态为 " + status + "，仅 FIXING（G1 已通过）可审核补丁";
        }
        if (candidate.investigationTaskId() == null) {
            return "工单尚无关联调查任务";
        }
        if (candidate.patch() == null) {
            return "最新关联调查任务尚未生成补丁建议";
        }
        if (!ready) {
            return "补丁状态为 " + candidate.patch().getStatus() + "，仅 READY 且 diff 非空可审核";
        }
        // A tuple that already has a review row can never be reviewed again, regardless of the
        // validation outcome; report this before the validation-specific reasons.
        if (sameTuple) {
            return "当前补丁版本与验证结果已存在审核记录（"
                    + (latestReview == null ? "-" : latestReview.getDecision())
                    + "），请生成新补丁版本或重新验证后再审核";
        }
        if (validation == null) {
            return "该补丁版本尚未进行沙箱验证";
        }
        if (!validationTerminal) {
            return "沙箱验证尚未完成（当前状态：" + validation.getStatus() + "）";
        }
        if (!passed) {
            return "沙箱验证未通过（当前状态：" + validation.getStatus() + "），不得批准/返工（无豁免）；可驳回";
        }
        return "不满足批准条件";
    }

    private static String deliveryBlockReason(String status, ResolvedCandidate candidate, boolean ready,
                                              PatchValidation validation, boolean passed, boolean sameTuple,
                                              boolean approvedLatest, TicketPatchReview latestReview,
                                              TicketPatchDelivery delivery) {
        if (delivery != null) {
            return "已存在交付记录";
        }
        if (!Status.VERIFYING.name().equals(status)) {
            return "当前状态为 " + status + "，仅 VERIFYING（G2 已批准）可确认交付";
        }
        if (latestReview == null || !approvedLatest) {
            return "尚无已批准的补丁审核记录";
        }
        if (candidate.patch() == null || !ready) {
            return "最新补丁不存在或不是 READY 状态";
        }
        if (validation == null || !passed) {
            return "最新沙箱验证不是 PASSED";
        }
        if (!sameTuple) {
            return "补丁版本、验证记录或 diff 哈希与已批准记录不一致（存在更新版本或内容变化）";
        }
        return "不满足交付条件";
    }

    private static Decision parseDecision(String raw) {
        if (raw == null || raw.isBlank()) {
            throw invalid("参数 decision 不能为空，可选值：APPROVED/REJECTED/REWORK_REQUESTED");
        }
        String value = raw.trim().toUpperCase(Locale.ROOT);
        for (Decision d : Decision.values()) {
            if (d.name().equals(value)) {
                return d;
            }
        }
        throw invalid("参数 decision 不合法：" + raw.trim() + "，可选值：APPROVED/REJECTED/REWORK_REQUESTED");
    }

    private static Action actionFor(Decision decision) {
        return switch (decision) {
            case APPROVED -> Action.PATCH_APPROVED;
            case REJECTED -> Action.PATCH_REJECTED;
            case REWORK_REQUESTED -> Action.PATCH_REWORK_REQUESTED;
        };
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_PARAMETER, message);
    }

    private static BizException notApprovable(String message) {
        return new BizException(ErrorCode.PATCH_NOT_APPROVABLE, message);
    }

    private enum Decision {
        APPROVED,
        REJECTED,
        REWORK_REQUESTED
    }
}
