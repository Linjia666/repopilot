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
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.PatchSuggestionMapper;
import com.lin.repopilot.mapper.PatchValidationMapper;
import com.lin.repopilot.mapper.RepositoryMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.mapper.TicketCommentMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.mapper.TicketPatchDeliveryMapper;
import com.lin.repopilot.mapper.TicketPatchReviewMapper;
import com.lin.repopilot.model.dto.PatchReviewRequest;
import com.lin.repopilot.model.dto.PatchReviewView;
import com.lin.repopilot.model.dto.TicketPatchReviewView;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.PatchSuggestion;
import com.lin.repopilot.model.entity.PatchValidation;
import com.lin.repopilot.model.entity.TicketInvestigation;
import com.lin.repopilot.model.entity.TicketPatchDelivery;
import com.lin.repopilot.model.entity.TicketPatchReview;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

class PatchReviewServiceTest {

    private static final long TICKET_ID = 1L;
    private static final long TASK_ID = 49L;
    private static final long PATCH_ID = 101L;
    private static final long VALIDATION_ID = 501L;
    private static final String DIFF = "--- a/A.java\n+++ b/A.java\n@@ -1 +1 @@\n-a\n+b\n";
    private static final String DIFF_HASH = "4c7c6877ad520cd2c0afdf9262b94da9946f74c534435a845ffe08553ccfc5b8";

    private BugTicketMapper ticketMapper;
    private TicketPatchReviewMapper reviewMapper;
    private TicketPatchDeliveryMapper deliveryMapper;
    private TicketInvestigationMapper investigationMapper;
    private PatchSuggestionMapper patchMapper;
    private PatchValidationMapper validationMapper;
    private TicketAuditService auditService;
    private TicketTextProcessor textProcessor;
    private PatchReviewService service;
    private PatchReviewSupport support;

    @BeforeEach
    void setUp() {
        ticketMapper = mock(BugTicketMapper.class);
        reviewMapper = mock(TicketPatchReviewMapper.class);
        deliveryMapper = mock(TicketPatchDeliveryMapper.class);
        investigationMapper = mock(TicketInvestigationMapper.class);
        patchMapper = mock(PatchSuggestionMapper.class);
        validationMapper = mock(PatchValidationMapper.class);
        auditService = mock(TicketAuditService.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        AppProperties properties = new AppProperties();
        textProcessor = new TicketTextProcessor(new SecretScanner(properties), properties);
        TicketMutationLock lock = new TicketMutationLock();
        TicketService ticketService = new TicketService(ticketMapper, mock(RepositoryMapper.class),
                mock(SnapshotMapper.class), investigationMapper, mock(TicketCommentMapper.class), textProcessor,
                auditService, txManager, new RepositoryMutationLock(), lock, mock(BusinessModuleService.class));
        support = new PatchReviewSupport(investigationMapper, patchMapper, validationMapper);
        service = new PatchReviewService(ticketMapper, reviewMapper, deliveryMapper, support, ticketService,
                auditService, textProcessor, txManager, lock);
        doAnswer(inv -> {
            TicketPatchReview review = inv.getArgument(0);
            review.setId(700L);
            return 1;
        }).when(reviewMapper).insert(any(TicketPatchReview.class));
        when(reviewMapper.findByTicketId(TICKET_ID)).thenReturn(List.of());
        when(deliveryMapper.findByTicketId(TICKET_ID)).thenReturn(List.of());
    }

    @Test
    void approveMovesFixingToVerifyingWithAuditAndHash() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 3));
        stubCandidate("READY", "PASSED", DIFF);
        when(ticketMapper.transitionStatus(TICKET_ID, "FIXING", "VERIFYING", 3, null)).thenReturn(1);

        TicketPatchReviewView view = service.review(TICKET_ID, new PatchReviewRequest("APPROVED", " carol ", null));

        ArgumentCaptor<TicketPatchReview> captor = ArgumentCaptor.forClass(TicketPatchReview.class);
        verify(reviewMapper).insert(captor.capture());
        TicketPatchReview saved = captor.getValue();
        assertEquals(700L, saved.getId());
        assertEquals(TICKET_ID, saved.getTicketId());
        assertEquals(TASK_ID, saved.getInvestigationTaskId());
        assertEquals(PATCH_ID, saved.getPatchSuggestionId());
        assertEquals(1, saved.getPatchVersion());
        assertEquals(VALIDATION_ID, saved.getPatchValidationId());
        assertEquals(DIFF_HASH, saved.getDiffHash());
        assertEquals("APPROVED", saved.getDecision());
        assertEquals("carol", saved.getReviewer());
        assertNull(saved.getReason());
        assertNotNull(saved.getCreatedAt());

        verify(ticketMapper).transitionStatus(TICKET_ID, "FIXING", "VERIFYING", 3, null);
        ArgumentCaptor<Map<String, Object>> detail = mapCaptor();
        verify(auditService).record(eq(TICKET_ID), eq("PATCH_REVIEW"), eq(700L), eq("PATCH_APPROVED"),
                eq("FIXING"), eq("VERIFYING"), eq("HUMAN"), eq("carol"), detail.capture());
        assertEquals(TASK_ID, detail.getValue().get("investigationTaskId"));
        assertEquals(PATCH_ID, detail.getValue().get("patchSuggestionId"));
        assertEquals(1, detail.getValue().get("patchVersion"));
        assertEquals(VALIDATION_ID, detail.getValue().get("patchValidationId"));
        assertEquals(DIFF_HASH, detail.getValue().get("diffHash"));
        assertFalse(detail.getValue().containsKey("reason"));
        assertNotNull(view);
    }

    @Test
    void approveAllowsOptionalReasonAndMasksSecrets() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 3));
        stubCandidate("READY", "PASSED", DIFF);
        when(ticketMapper.transitionStatus(TICKET_ID, "FIXING", "VERIFYING", 3, null)).thenReturn(1);

        service.review(TICKET_ID, new PatchReviewRequest("approved", "carol", "修复合理 api_key=ABCDEF1234567890"));

        ArgumentCaptor<TicketPatchReview> captor = ArgumentCaptor.forClass(TicketPatchReview.class);
        verify(reviewMapper).insert(captor.capture());
        assertTrue(captor.getValue().getReason().contains("AB***90"));
        assertFalse(captor.getValue().getReason().contains("ABCDEF1234567890"));
        ArgumentCaptor<Map<String, Object>> detail = mapCaptor();
        verify(auditService).record(eq(TICKET_ID), eq("PATCH_REVIEW"), eq(700L), eq("PATCH_APPROVED"),
                eq("FIXING"), eq("VERIFYING"), eq("HUMAN"), eq("carol"), detail.capture());
        assertTrue(String.valueOf(detail.getValue().get("reason")).contains("AB***90"));
    }

    @Test
    void approveIsIdempotentOnlyForExactTupleInVerifyingOrResolved() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("VERIFYING", 4));
        stubCandidate("READY", "PASSED", DIFF);
        TicketPatchReview approved = review(700L, "APPROVED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH);
        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(approved);
        when(reviewMapper.findByTicketId(TICKET_ID)).thenReturn(List.of(approved));

        TicketPatchReviewView view = service.review(TICKET_ID, new PatchReviewRequest("APPROVED", "carol", null));

        verify(reviewMapper, never()).insert(any());
        verify(ticketMapper, never()).transitionStatus(anyLong(), anyString(), anyString(), anyInt(), any());
        verify(auditService, never()).record(anyLong(), anyString(), any(), anyString(), any(), any(), anyString(),
                anyString(), any());
        assertEquals("VERIFYING", view.ticketStatus());
        assertNotNull(view.latestReview());
        assertEquals(700L, view.latestReview().id());
    }

    @Test
    void approveConflictWhenApprovedButVersionOrValidationChanged() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("VERIFYING", 4));
        stubCandidate("READY", "PASSED", DIFF);
        TicketPatchReview approvedOldValidation = review(700L, "APPROVED", PATCH_ID, 1, 500L, DIFF_HASH);
        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(approvedOldValidation);

        BizException e = assertThrows(BizException.class,
                () -> service.review(TICKET_ID, new PatchReviewRequest("APPROVED", "carol", null)));
        assertEquals(ErrorCode.PATCH_REVIEW_CONFLICT, e.errorCode());
        assertTrue(e.getMessage().contains("不一致"));
        verify(reviewMapper, never()).insert(any());
        verify(auditService, never()).record(anyLong(), anyString(), any(), anyString(), any(), any(), anyString(),
                anyString(), any());

        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(approvedOldValidation);
        BizException changedDecision = assertThrows(BizException.class,
                () -> service.review(TICKET_ID, new PatchReviewRequest("REJECTED", "carol", "理由")));
        assertEquals(ErrorCode.PATCH_REVIEW_CONFLICT, changedDecision.errorCode());
    }

    @Test
    void approveConflictWhenNewerPatchVersionExistsAfterApproval() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("VERIFYING", 4));
        when(investigationMapper.findLatestByTicketId(TICKET_ID)).thenReturn(relation());
        when(patchMapper.findLatestByTaskId(TASK_ID)).thenReturn(patch(102L, 2, "READY", DIFF));
        when(validationMapper.findLatestByPatchId(102L)).thenReturn(validation(502L, "PASSED"));
        TicketPatchReview approvedV1 = review(700L, "APPROVED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH);
        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(approvedV1);

        BizException e = assertThrows(BizException.class,
                () -> service.review(TICKET_ID, new PatchReviewRequest("APPROVED", "carol", null)));
        assertEquals(ErrorCode.PATCH_REVIEW_CONFLICT, e.errorCode());
        verify(reviewMapper, never()).insert(any());
    }

    @Test
    void approveAfterRejectOnSameTupleConflictsAndRequiresNewVersionOrValidation() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 4));
        stubCandidate("READY", "PASSED", DIFF);
        TicketPatchReview rejected = review(701L, "REJECTED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH);
        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(rejected);

        BizException e = assertThrows(BizException.class,
                () -> service.review(TICKET_ID, new PatchReviewRequest("APPROVED", "carol", null)));
        assertEquals(ErrorCode.PATCH_REVIEW_CONFLICT, e.errorCode());
        assertTrue(e.getMessage().contains("已存在审核记录"));
        verify(reviewMapper, never()).insert(any());
        verify(ticketMapper, never()).transitionStatus(anyLong(), anyString(), anyString(), anyInt(), any());
    }

    @Test
    void approveAfterRejectWithNewValidationIsAllowed() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 4));
        stubCandidate("READY", "PASSED", DIFF);
        TicketPatchReview rejectedOldValidation = review(701L, "REJECTED", PATCH_ID, 1, 500L, DIFF_HASH);
        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(rejectedOldValidation);
        when(ticketMapper.transitionStatus(TICKET_ID, "FIXING", "VERIFYING", 4, null)).thenReturn(1);

        service.review(TICKET_ID, new PatchReviewRequest("APPROVED", "carol", null));

        verify(reviewMapper).insert(any(TicketPatchReview.class));
        verify(ticketMapper).transitionStatus(TICKET_ID, "FIXING", "VERIFYING", 4, null);
    }

    @Test
    void duplicateRejectOnSameTupleConflicts() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 4));
        stubCandidate("READY", "PASSED", DIFF);
        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(
                review(701L, "REJECTED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH));

        BizException e = assertThrows(BizException.class,
                () -> service.review(TICKET_ID, new PatchReviewRequest("REJECTED", "carol", "仍不合格")));
        assertEquals(ErrorCode.PATCH_REVIEW_CONFLICT, e.errorCode());
        verify(reviewMapper, never()).insert(any());
    }

    @Test
    void approveAndReworkRejectNonPassedValidationWithoutExemption() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 3));
        stubCandidate("READY", "TEST_FAILED", DIFF);

        BizException approve = assertThrows(BizException.class,
                () -> service.review(TICKET_ID, new PatchReviewRequest("APPROVED", "carol", null)));
        assertEquals(ErrorCode.PATCH_NOT_APPROVABLE, approve.errorCode());
        assertTrue(approve.getMessage().contains("TEST_FAILED"));
        assertTrue(approve.getMessage().contains("无豁免"));

        BizException rework = assertThrows(BizException.class,
                () -> service.review(TICKET_ID, new PatchReviewRequest("REWORK_REQUESTED", "carol", "重新调查")));
        assertEquals(ErrorCode.PATCH_NOT_APPROVABLE, rework.errorCode());
        verify(reviewMapper, never()).insert(any());
        verify(ticketMapper, never()).transitionStatus(anyLong(), anyString(), anyString(), anyInt(), any());
        verify(auditService, never()).record(anyLong(), anyString(), any(), anyString(), any(), any(), anyString(),
                anyString(), any());
    }

    @Test
    void approveRejectsMissingOrIncompleteCandidate() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 3));

        when(investigationMapper.findLatestByTicketId(TICKET_ID)).thenReturn(null);
        assertNotApprovable("尚无关联调查任务");

        when(investigationMapper.findLatestByTicketId(TICKET_ID)).thenReturn(relation());
        when(patchMapper.findLatestByTaskId(TASK_ID)).thenReturn(null);
        assertNotApprovable("尚未生成补丁建议");

        when(patchMapper.findLatestByTaskId(TASK_ID)).thenReturn(patch(PATCH_ID, 1, "FAILED", null));
        assertNotApprovable("仅 READY");

        when(patchMapper.findLatestByTaskId(TASK_ID)).thenReturn(patch(PATCH_ID, 1, "READY", DIFF));
        when(validationMapper.findLatestByPatchId(PATCH_ID)).thenReturn(null);
        assertNotApprovable("尚未进行沙箱验证");

        when(validationMapper.findLatestByPatchId(PATCH_ID)).thenReturn(validation(VALIDATION_ID, "PENDING"));
        assertNotApprovable("尚未完成");

        when(validationMapper.findLatestByPatchId(PATCH_ID)).thenReturn(validation(VALIDATION_ID, "RUNNING"));
        assertNotApprovable("尚未完成");

        verify(reviewMapper, never()).insert(any());
        verify(ticketMapper, never()).transitionStatus(anyLong(), anyString(), anyString(), anyInt(), any());
    }

    @Test
    void reworkRequiresPassedAndMovesBackToWaitingReviewWithReason() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 3));
        stubCandidate("READY", "PASSED", DIFF);
        when(ticketMapper.transitionStatus(TICKET_ID, "FIXING", "WAITING_REVIEW", 3, null)).thenReturn(1);

        service.review(TICKET_ID, new PatchReviewRequest("REWORK_REQUESTED", "carol",
                "根因假设不成立，请重新调查 api_key=ABCDEF1234567890"));

        ArgumentCaptor<TicketPatchReview> captor = ArgumentCaptor.forClass(TicketPatchReview.class);
        verify(reviewMapper).insert(captor.capture());
        assertEquals("REWORK_REQUESTED", captor.getValue().getDecision());
        assertTrue(captor.getValue().getReason().contains("AB***90"));
        assertFalse(captor.getValue().getReason().contains("ABCDEF1234567890"));
        verify(ticketMapper).transitionStatus(TICKET_ID, "FIXING", "WAITING_REVIEW", 3, null);
        ArgumentCaptor<Map<String, Object>> detail = mapCaptor();
        verify(auditService).record(eq(TICKET_ID), eq("PATCH_REVIEW"), eq(700L), eq("PATCH_REWORK_REQUESTED"),
                eq("FIXING"), eq("WAITING_REVIEW"), eq("HUMAN"), eq("carol"), detail.capture());
        assertTrue(String.valueOf(detail.getValue().get("reason")).contains("AB***90"));
        assertEquals(TASK_ID, detail.getValue().get("investigationTaskId"));
    }

    @Test
    void rejectIsAllowedForFinishedFailedValidationAndStaysFixing() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 3));
        stubCandidate("READY", "COMPILE_FAILED", DIFF);
        when(ticketMapper.transitionStatus(TICKET_ID, "FIXING", "FIXING", 3, null)).thenReturn(1);

        service.review(TICKET_ID, new PatchReviewRequest("REJECTED", "carol", "补丁编译失败，请重新生成"));

        ArgumentCaptor<TicketPatchReview> captor = ArgumentCaptor.forClass(TicketPatchReview.class);
        verify(reviewMapper).insert(captor.capture());
        assertEquals("REJECTED", captor.getValue().getDecision());
        assertEquals("补丁编译失败，请重新生成", captor.getValue().getReason());
        verify(ticketMapper).transitionStatus(TICKET_ID, "FIXING", "FIXING", 3, null);
        ArgumentCaptor<Map<String, Object>> detail = mapCaptor();
        verify(auditService).record(eq(TICKET_ID), eq("PATCH_REVIEW"), eq(700L), eq("PATCH_REJECTED"),
                eq("FIXING"), eq("FIXING"), eq("HUMAN"), eq("carol"), detail.capture());
        assertEquals("补丁编译失败，请重新生成", detail.getValue().get("reason"));
    }

    @Test
    void rejectAndReworkRequireReasonReviewerAndValidDecision() {
        assertInvalid(null);
        assertInvalid(new PatchReviewRequest(null, "carol", null));
        assertInvalid(new PatchReviewRequest("  ", "carol", null));
        assertInvalid(new PatchReviewRequest("UNKNOWN", "carol", null));
        assertInvalid(new PatchReviewRequest("APPROVED", "  ", null));
        assertInvalid(new PatchReviewRequest("APPROVED", "x".repeat(65), null));
        assertInvalid(new PatchReviewRequest("REJECTED", "carol", null));
        assertInvalid(new PatchReviewRequest("REJECTED", "carol", "   "));
        assertInvalid(new PatchReviewRequest("REWORK_REQUESTED", "carol", ""));
        assertInvalid(new PatchReviewRequest("REJECTED", "carol", "x".repeat(501)));
        verify(reviewMapper, never()).insert(any());
    }

    @Test
    void reviewRejectsIllegalStateAndMissingTicket() {
        stubCandidate("READY", "PASSED", DIFF);
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("WAITING_REVIEW", 2));
        BizException illegal = assertThrows(BizException.class,
                () -> service.review(TICKET_ID, new PatchReviewRequest("APPROVED", "carol", null)));
        assertEquals(ErrorCode.INVALID_STATE_TRANSITION, illegal.errorCode());

        when(ticketMapper.findById(TICKET_ID)).thenReturn(null);
        BizException missing = assertThrows(BizException.class,
                () -> service.review(TICKET_ID, new PatchReviewRequest("APPROVED", "carol", null)));
        assertEquals(ErrorCode.TICKET_NOT_FOUND, missing.errorCode());

        BugTicket deleted = ticket("FIXING", 3);
        deleted.setDeletedAt(java.time.LocalDateTime.now());
        when(ticketMapper.findById(TICKET_ID)).thenReturn(deleted);
        BizException deletedError = assertThrows(BizException.class,
                () -> service.review(TICKET_ID, new PatchReviewRequest("APPROVED", "carol", null)));
        assertEquals(ErrorCode.TICKET_NOT_FOUND, deletedError.errorCode());
        verify(reviewMapper, never()).insert(any());
        verify(auditService, never()).record(anyLong(), anyString(), any(), anyString(), any(), any(), anyString(),
                anyString(), any());
    }

    @Test
    void reviewOptimisticLockConflictThrowsTicketConflictWithoutAudit() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 3));
        stubCandidate("READY", "PASSED", DIFF);
        when(ticketMapper.transitionStatus(TICKET_ID, "FIXING", "VERIFYING", 3, null)).thenReturn(0);

        BizException e = assertThrows(BizException.class,
                () -> service.review(TICKET_ID, new PatchReviewRequest("APPROVED", "carol", null)));
        assertEquals(ErrorCode.TICKET_CONFLICT, e.errorCode());
        verify(auditService, never()).record(anyLong(), anyString(), any(), anyString(), any(), any(), anyString(),
                anyString(), any());
    }

    @Test
    void overviewComputesActionFlagsAndBlockReasons() {
        // FIXING + PASSED -> approve/reject/rework enabled, deliver disabled.
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 3));
        stubCandidate("READY", "PASSED", DIFF);
        TicketPatchReviewView fixing = service.getOverview(TICKET_ID);
        assertTrue(fixing.canApprove());
        assertTrue(fixing.canReject());
        assertTrue(fixing.canRework());
        assertFalse(fixing.canDeliver());
        assertNull(fixing.approvalBlockReason());
        assertTrue(fixing.deliveryBlockReason().contains("VERIFYING"));
        assertEquals(DIFF_HASH, fixing.candidate().diffHash());
        assertEquals(DIFF, fixing.candidate().diff());

        // FIXING + TEST_FAILED -> approve/rework disabled with no-exemption reason, reject still enabled.
        stubCandidate("READY", "TEST_FAILED", DIFF);
        TicketPatchReviewView failed = service.getOverview(TICKET_ID);
        assertFalse(failed.canApprove());
        assertFalse(failed.canRework());
        assertTrue(failed.canReject());
        assertTrue(failed.approvalBlockReason().contains("未通过"));
        assertTrue(failed.approvalBlockReason().contains("可驳回"));

        // VERIFYING + exact approved review -> deliver enabled.
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("VERIFYING", 4));
        stubCandidate("READY", "PASSED", DIFF);
        TicketPatchReview approved = review(700L, "APPROVED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH);
        when(reviewMapper.findByTicketId(TICKET_ID)).thenReturn(List.of(approved));
        TicketPatchReviewView deliverable = service.getOverview(TICKET_ID);
        assertTrue(deliverable.canDeliver());
        assertNull(deliverable.deliveryBlockReason());
        assertFalse(deliverable.canApprove());
        assertFalse(deliverable.canReject());

        // VERIFYING + newer patch version -> deliver disabled with mismatch reason.
        when(patchMapper.findLatestByTaskId(TASK_ID)).thenReturn(patch(102L, 2, "READY", DIFF));
        when(validationMapper.findLatestByPatchId(102L)).thenReturn(validation(502L, "PASSED"));
        TicketPatchReviewView newer = service.getOverview(TICKET_ID);
        assertFalse(newer.canDeliver());
        assertTrue(newer.deliveryBlockReason().contains("不一致"));

        // No linked task -> null candidate and all flags false.
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 3));
        when(investigationMapper.findLatestByTicketId(TICKET_ID)).thenReturn(null);
        when(reviewMapper.findByTicketId(TICKET_ID)).thenReturn(List.of());
        TicketPatchReviewView empty = service.getOverview(TICKET_ID);
        assertNull(empty.candidate());
        assertNull(empty.latestInvestigationTaskId());
        assertFalse(empty.canApprove());
        assertFalse(empty.canReject());
        assertFalse(empty.canRework());
        assertFalse(empty.canDeliver());
        assertTrue(empty.approvalBlockReason().contains("尚无关联调查任务"));
    }

    @Test
    void overviewShowsSameTupleReviewedBlocksWithoutFabricatingEmptyState() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 4));
        stubCandidate("READY", "PASSED", DIFF);
        TicketPatchReview rejected = review(701L, "REJECTED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH);
        when(reviewMapper.findByTicketId(TICKET_ID)).thenReturn(List.of(rejected));
        when(deliveryMapper.findByTicketId(TICKET_ID)).thenReturn(List.of());

        TicketPatchReviewView view = service.getOverview(TICKET_ID);

        assertFalse(view.canApprove());
        assertFalse(view.canReject());
        assertFalse(view.canRework());
        assertTrue(view.approvalBlockReason().contains("已存在审核记录"));
        assertEquals(701L, view.latestReview().id());
        assertEquals(1, view.reviews().size());

        // Same tuple rejected after a failed validation: the block reason must point at the
        // existing review instead of still claiming the patch can be rejected.
        stubCandidate("READY", "DEPENDENCY_UNAVAILABLE", DIFF);
        TicketPatchReviewView failedRejected = service.getOverview(TICKET_ID);
        assertFalse(failedRejected.canApprove());
        assertFalse(failedRejected.canReject());
        assertFalse(failedRejected.canRework());
        assertTrue(failedRejected.approvalBlockReason().contains("已存在审核记录"));
        assertFalse(failedRejected.approvalBlockReason().contains("可驳回"));
    }

    @Test
    void getReviewReturnsOwnReviewAnd404ForMissingOrForeignReview() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("VERIFYING", 4));
        TicketPatchReview review = review(700L, "APPROVED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH);
        when(reviewMapper.findById(700L)).thenReturn(review);
        when(reviewMapper.findById(701L)).thenReturn(null);
        TicketPatchReview foreign = review(702L, "APPROVED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH);
        foreign.setTicketId(2L);
        when(reviewMapper.findById(702L)).thenReturn(foreign);

        PatchReviewView view = service.getReview(TICKET_ID, 700L);
        assertEquals("APPROVED", view.decision());
        assertEquals(DIFF_HASH, view.diffHash());

        assertEquals(ErrorCode.PATCH_REVIEW_NOT_FOUND,
                assertThrows(BizException.class, () -> service.getReview(TICKET_ID, 701L)).errorCode());
        assertEquals(ErrorCode.PATCH_REVIEW_NOT_FOUND,
                assertThrows(BizException.class, () -> service.getReview(TICKET_ID, 702L)).errorCode());
    }

    @Test
    void deliveryMappingRoundTripsInOverview() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("RESOLVED", 6));
        stubCandidate("READY", "PASSED", DIFF);
        TicketPatchReview approved = review(700L, "APPROVED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH);
        TicketPatchDelivery delivery = new TicketPatchDelivery();
        delivery.setId(900L);
        delivery.setTicketId(TICKET_ID);
        delivery.setReviewId(700L);
        delivery.setPatchSuggestionId(PATCH_ID);
        delivery.setPatchVersion(1);
        delivery.setPatchValidationId(VALIDATION_ID);
        delivery.setDiffHash(DIFF_HASH);
        delivery.setFilename("repopilot-ticket-1-patch-v1.patch");
        delivery.setDiffBytes((long) DIFF.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        delivery.setDeliveredBy("dave");
        when(reviewMapper.findByTicketId(TICKET_ID)).thenReturn(List.of(approved));
        when(deliveryMapper.findByTicketId(TICKET_ID)).thenReturn(List.of(delivery));

        TicketPatchReviewView view = service.getOverview(TICKET_ID);

        assertNotNull(view.delivery());
        assertEquals(900L, view.delivery().id());
        assertEquals("repopilot-ticket-1-patch-v1.patch", view.delivery().filename());
        assertFalse(view.canDeliver());
        assertTrue(view.deliveryBlockReason().contains("已存在交付记录"));
    }

    private void assertNotApprovable(String messagePart) {
        BizException e = assertThrows(BizException.class,
                () -> service.review(TICKET_ID, new PatchReviewRequest("APPROVED", "carol", null)));
        assertEquals(ErrorCode.PATCH_NOT_APPROVABLE, e.errorCode());
        assertTrue(e.getMessage().contains(messagePart), "message was: " + e.getMessage());
    }

    private void assertInvalid(PatchReviewRequest request) {
        BizException e = assertThrows(BizException.class, () -> service.review(TICKET_ID, request));
        assertEquals(ErrorCode.INVALID_PARAMETER, e.errorCode());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ArgumentCaptor<Map<String, Object>> mapCaptor() {
        return (ArgumentCaptor) ArgumentCaptor.forClass(Map.class);
    }

    private void stubCandidate(String patchStatus, String validationStatus, String diff) {
        when(investigationMapper.findLatestByTicketId(TICKET_ID)).thenReturn(relation());
        when(patchMapper.findLatestByTaskId(TASK_ID)).thenReturn(patch(PATCH_ID, 1, patchStatus, diff));
        when(validationMapper.findLatestByPatchId(PATCH_ID)).thenReturn(validation(VALIDATION_ID, validationStatus));
    }

    private static TicketInvestigation relation() {
        TicketInvestigation relation = new TicketInvestigation();
        relation.setId(1L);
        relation.setTicketId(TICKET_ID);
        relation.setInvestigationTaskId(TASK_ID);
        relation.setRelationType("INITIAL");
        return relation;
    }

    private static PatchSuggestion patch(long id, int version, String status, String diff) {
        PatchSuggestion patch = new PatchSuggestion();
        patch.setId(id);
        patch.setInvestigationTaskId(TASK_ID);
        patch.setVersion(version);
        patch.setStatus(status);
        patch.setModelName("glm-4-flash");
        patch.setDiffText(diff);
        return patch;
    }

    private static PatchValidation validation(long id, String status) {
        PatchValidation validation = new PatchValidation();
        validation.setId(id);
        validation.setPatchSuggestionId(PATCH_ID);
        validation.setStatus(status);
        return validation;
    }

    private static TicketPatchReview review(long id, String decision, long patchId, int version,
                                            long validationId, String hash) {
        TicketPatchReview review = new TicketPatchReview();
        review.setId(id);
        review.setTicketId(TICKET_ID);
        review.setInvestigationTaskId(TASK_ID);
        review.setPatchSuggestionId(patchId);
        review.setPatchVersion(version);
        review.setPatchValidationId(validationId);
        review.setDiffHash(hash);
        review.setDecision(decision);
        review.setReviewer("carol");
        review.setReason("REJECTED".equals(decision) ? "理由" : null);
        return review;
    }

    private static BugTicket ticket(String status, int lockVersion) {
        BugTicket ticket = new BugTicket();
        ticket.setId(TICKET_ID);
        ticket.setTicketNo("BUG-20261224-0001");
        ticket.setTitle("支付回调重复通知");
        ticket.setDescription("desc");
        ticket.setPriority("P1");
        ticket.setBugType("DATA");
        ticket.setStatus(status);
        ticket.setRepositoryId(13L);
        ticket.setSnapshotId(11L);
        ticket.setReporter("alice");
        ticket.setLockVersion(lockVersion);
        return ticket;
    }
}
