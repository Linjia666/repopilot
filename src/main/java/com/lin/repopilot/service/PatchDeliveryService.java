package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.PatchValidationMapper;
import com.lin.repopilot.mapper.TicketPatchDeliveryMapper;
import com.lin.repopilot.mapper.TicketPatchReviewMapper;
import com.lin.repopilot.model.dto.PatchDeliveryRequest;
import com.lin.repopilot.model.dto.PatchDeliveryView;
import com.lin.repopilot.model.dto.PatchDownload;
import com.lin.repopilot.model.dto.TicketPatchReviewView;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.PatchSuggestion;
import com.lin.repopilot.model.entity.PatchValidation;
import com.lin.repopilot.model.entity.TicketPatchDelivery;
import com.lin.repopilot.model.entity.TicketPatchReview;
import com.lin.repopilot.service.PatchReviewSupport.ResolvedCandidate;
import com.lin.repopilot.service.TicketStateMachine.Action;
import com.lin.repopilot.service.TicketStateMachine.Status;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * G3 delivery: confirms delivery of the approved patch (VERIFYING -> RESOLVED) and writes an
 * immutable delivery record. Delivery re-verifies the approved review, the latest validation
 * PASSED status, the absence of a newer patch version and the recomputed diff hash. The export
 * endpoint only serves an existing delivery record and re-checks hash/byte length against the
 * stored diff; it never writes to the target repository, creates a branch or opens a PR.
 */
@Service
public class PatchDeliveryService {

    private static final Logger log = LoggerFactory.getLogger(PatchDeliveryService.class);

    private final BugTicketMapper ticketMapper;
    private final TicketPatchReviewMapper reviewMapper;
    private final TicketPatchDeliveryMapper deliveryMapper;
    private final PatchValidationMapper validationMapper;
    private final PatchReviewSupport support;
    private final PatchReviewService reviewService;
    private final TicketService ticketService;
    private final TicketAuditService auditService;
    private final TicketTextProcessor textProcessor;
    private final TransactionTemplate transactionTemplate;
    private final TicketMutationLock ticketLock;
    private KnowledgeService knowledgeService;

    public PatchDeliveryService(BugTicketMapper ticketMapper, TicketPatchReviewMapper reviewMapper,
                                TicketPatchDeliveryMapper deliveryMapper, PatchValidationMapper validationMapper,
                                PatchReviewSupport support, PatchReviewService reviewService,
                                TicketService ticketService, TicketAuditService auditService,
                                TicketTextProcessor textProcessor, PlatformTransactionManager transactionManager,
                                TicketMutationLock ticketLock) {
        this.ticketMapper = ticketMapper;
        this.reviewMapper = reviewMapper;
        this.deliveryMapper = deliveryMapper;
        this.validationMapper = validationMapper;
        this.support = support;
        this.reviewService = reviewService;
        this.ticketService = ticketService;
        this.auditService = auditService;
        this.textProcessor = textProcessor;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.ticketLock = ticketLock;
    }

    /**
     * Optional post-delivery hook for Phase 11 knowledge distillation. Kept as a setter so the
     * existing 11-argument constructor (and every pre-Phase-11 test/caller) stays unchanged.
     */
    @Autowired(required = false)
    public void setKnowledgeService(KnowledgeService knowledgeService) {
        this.knowledgeService = knowledgeService;
    }

    public PatchDeliveryView getLatestDelivery(Long ticketId) {
        ticketService.requireActive(ticketId);
        TicketPatchDelivery delivery = deliveryMapper.findLatestByTicketId(ticketId);
        if (delivery == null) {
            throw new BizException(ErrorCode.PATCH_DELIVERY_NOT_FOUND, "该工单尚未确认交付");
        }
        return PatchReviewSupport.toDeliveryView(delivery);
    }

    public TicketPatchReviewView deliver(Long ticketId, PatchDeliveryRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String deliveredBy = textProcessor.requireActor(request.deliveredBy(), "交付人 deliveredBy");
        synchronized (ticketLock) {
            transactionTemplate.executeWithoutResult(status -> applyDelivery(ticketId, deliveredBy));
            notifyKnowledgeDraft(ticketId);
            return reviewService.getOverview(ticketId);
        }
    }

    /**
     * Creates the DRAFT knowledge entry after the delivery transaction has committed. Failures are
     * logged (class name only) and swallowed so knowledge distillation can never break G3 delivery;
     * the explicit knowledge-draft endpoint is idempotent and can compensate later.
     */
    private void notifyKnowledgeDraft(Long ticketId) {
        if (knowledgeService == null) {
            return;
        }
        try {
            knowledgeService.ensureDraftFromResolvedTicket(ticketId);
        } catch (RuntimeException e) {
            log.error("Knowledge draft generation failed after delivery for ticket {}: {}",
                    ticketId, e.getClass().getSimpleName());
        }
    }

    private void applyDelivery(Long ticketId, String deliveredBy) {
        BugTicket ticket = ticketService.requireActive(ticketId);
        Status current = TicketStateMachine.parse(ticket.getStatus());
        TicketPatchDelivery existing = deliveryMapper.findLatestByTicketId(ticketId);
        if (current == Status.RESOLVED && existing != null) {
            // Exact repeated delivery confirmation after RESOLVED is idempotent; the stored
            // artifact must still match the latest patch/validation, otherwise refuse.
            TicketPatchReview review = reviewMapper.findById(existing.getReviewId());
            if (review == null) {
                throw new BizException(ErrorCode.PATCH_REVIEW_NOT_FOUND, "交付记录关联的审核记录不存在");
            }
            ResolvedCandidate candidate = support.resolve(ticketId);
            String problem = artifactProblem(existing, review, candidate);
            if (problem != null) {
                throw new BizException(ErrorCode.PATCH_NOT_DELIVERED, problem);
            }
            return;
        }
        if (current == Status.RESOLVED) {
            throw new BizException(ErrorCode.PATCH_NOT_DELIVERED, "工单已 RESOLVED 但缺少交付记录，无法重复确认");
        }
        Status target = TicketStateMachine.next(current, Action.PATCH_DELIVERED);
        TicketPatchReview review = reviewMapper.findLatestByTicketId(ticketId);
        if (review == null) {
            throw new BizException(ErrorCode.PATCH_NOT_DELIVERED, "尚无补丁审核记录，不能确认交付");
        }
        if (!PatchReviewService.DECISION_APPROVED.equals(review.getDecision())) {
            throw new BizException(ErrorCode.PATCH_NOT_DELIVERED,
                    "补丁审核结论不是 APPROVED（当前：" + review.getDecision() + "），不能确认交付");
        }
        ResolvedCandidate candidate = support.resolve(ticketId);
        PatchSuggestion patch = candidate.patch();
        PatchValidation validation = candidate.validation();
        if (patch == null || !"READY".equals(patch.getStatus())
                || patch.getDiffText() == null || patch.getDiffText().isBlank() || candidate.diffHash() == null) {
            throw new BizException(ErrorCode.PATCH_NOT_DELIVERED, "最新补丁不存在、不是 READY 或 diff 为空");
        }
        if (validation == null || !"PASSED".equals(validation.getStatus())) {
            throw new BizException(ErrorCode.PATCH_NOT_DELIVERED, "最新沙箱验证不是 PASSED，不能确认交付");
        }
        if (!review.getPatchSuggestionId().equals(patch.getId())
                || !review.getPatchVersion().equals(patch.getVersion())) {
            throw new BizException(ErrorCode.PATCH_NOT_DELIVERED, "已批准后存在更新的补丁版本，不能交付旧版本");
        }
        if (!review.getPatchValidationId().equals(validation.getId())) {
            throw new BizException(ErrorCode.PATCH_NOT_DELIVERED, "最新沙箱验证记录与批准记录不一致，不能确认交付");
        }
        if (!candidate.diffHash().equals(review.getDiffHash())) {
            throw new BizException(ErrorCode.PATCH_NOT_DELIVERED, "补丁 diff 哈希与批准记录不一致，不能确认交付");
        }

        byte[] diffBytes = patch.getDiffText().getBytes(StandardCharsets.UTF_8);
        String filename = PatchReviewSupport.deliveryFilename(ticketId, patch.getVersion());
        TicketPatchDelivery delivery = new TicketPatchDelivery();
        delivery.setTicketId(ticketId);
        delivery.setReviewId(review.getId());
        delivery.setPatchSuggestionId(patch.getId());
        delivery.setPatchVersion(patch.getVersion());
        delivery.setPatchValidationId(validation.getId());
        delivery.setDiffHash(candidate.diffHash());
        delivery.setFilename(filename);
        delivery.setDiffBytes((long) diffBytes.length);
        delivery.setDeliveredBy(deliveredBy);
        delivery.setDeliveredAt(LocalDateTime.now());
        deliveryMapper.insert(delivery);
        if (delivery.getId() == null) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "交付记录写入失败");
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
                "diffHash", candidate.diffHash(),
                "reviewId", review.getId(),
                "filename", filename,
                "diffBytes", (long) diffBytes.length);
        auditService.record(ticketId, "PATCH_DELIVERY", delivery.getId(), "PATCH_DELIVERED",
                current.name(), target.name(), "HUMAN", deliveredBy, detail);
    }

    public PatchDownload download(Long ticketId) {
        ticketService.requireActive(ticketId);
        TicketPatchDelivery delivery = deliveryMapper.findLatestByTicketId(ticketId);
        if (delivery == null) {
            throw new BizException(ErrorCode.PATCH_NOT_DELIVERED,
                    "该工单尚未确认交付，不提供导出（已批准但未交付同样不可导出）");
        }
        TicketPatchReview review = reviewMapper.findById(delivery.getReviewId());
        if (review == null) {
            throw new BizException(ErrorCode.PATCH_REVIEW_NOT_FOUND, "交付记录关联的审核记录不存在");
        }
        ResolvedCandidate candidate = support.resolve(ticketId);
        String problem = artifactProblem(delivery, review, candidate);
        if (problem != null) {
            throw new BizException(ErrorCode.PATCH_NOT_DELIVERED, problem);
        }
        PatchSuggestion patch = candidate.patch();
        return new PatchDownload(delivery.getFilename(), patch.getDiffText());
    }

    /**
     * Re-verifies a persisted delivery against its review and the current latest patch/validation.
     * Returns null when consistent, otherwise a human-readable refusal reason.
     */
    private String artifactProblem(TicketPatchDelivery delivery, TicketPatchReview review,
                                   ResolvedCandidate candidate) {
        if (!PatchReviewService.DECISION_APPROVED.equals(review.getDecision())) {
            return "交付关联的审核结论不是 APPROVED";
        }
        if (!delivery.getReviewId().equals(review.getId())
                || !delivery.getPatchSuggestionId().equals(review.getPatchSuggestionId())
                || !delivery.getPatchVersion().equals(review.getPatchVersion())
                || !delivery.getPatchValidationId().equals(review.getPatchValidationId())
                || !delivery.getDiffHash().equals(review.getDiffHash())) {
            return "交付记录与审核记录不一致，拒绝导出";
        }
        PatchSuggestion patch = candidate.patch();
        if (patch == null || !"READY".equals(patch.getStatus())
                || patch.getDiffText() == null || patch.getDiffText().isBlank() || candidate.diffHash() == null) {
            return "最新补丁不存在、不是 READY 或 diff 为空，拒绝导出";
        }
        if (!patch.getId().equals(delivery.getPatchSuggestionId())
                || !patch.getVersion().equals(delivery.getPatchVersion())) {
            return "补丁版本与交付记录不一致（存在更新版本或内容变化），拒绝导出";
        }
        PatchValidation validation = validationMapper.findById(delivery.getPatchValidationId());
        if (validation == null || !"PASSED".equals(validation.getStatus())) {
            return "交付关联的沙箱验证记录不存在或未通过，拒绝导出";
        }
        if (!candidate.diffHash().equals(delivery.getDiffHash())) {
            return "复核 diff 哈希与交付记录不一致，拒绝导出";
        }
        byte[] bytes = patch.getDiffText().getBytes(StandardCharsets.UTF_8);
        if (delivery.getDiffBytes() == null || delivery.getDiffBytes() != bytes.length) {
            return "复核 diff 字节数与交付记录不一致，拒绝导出";
        }
        String expectedFilename = PatchReviewSupport.deliveryFilename(delivery.getTicketId(),
                delivery.getPatchVersion());
        if (!expectedFilename.equals(delivery.getFilename())) {
            return "交付文件名与补丁版本不一致，拒绝导出";
        }
        return null;
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_PARAMETER, message);
    }
}
