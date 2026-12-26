package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import com.lin.repopilot.model.dto.PatchDeliveryRequest;
import com.lin.repopilot.model.dto.TicketPatchReviewView;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.PatchSuggestion;
import com.lin.repopilot.model.entity.PatchValidation;
import com.lin.repopilot.model.entity.TicketInvestigation;
import com.lin.repopilot.model.entity.TicketPatchDelivery;
import com.lin.repopilot.model.entity.TicketPatchReview;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

/** Phase 11 hook: G3 delivery triggers DRAFT creation after commit, isolated from G3 outcome. */
class PatchDeliveryKnowledgeHookTest {

    private static final long TICKET_ID = 4L;
    private static final long TASK_ID = 50L;
    private static final long PATCH_ID = 10L;
    private static final long VALIDATION_ID = 16L;
    private static final String DIFF = "--- a/A.java\n+++ b/A.java\n@@ -1 +1 @@\n-a\n+b\n";
    private static final String DIFF_HASH = PatchReviewSupport.sha256Hex(DIFF);

    private BugTicketMapper ticketMapper;
    private TicketPatchReviewMapper reviewMapper;
    private TicketPatchDeliveryMapper deliveryMapper;
    private TicketInvestigationMapper investigationMapper;
    private PatchSuggestionMapper patchMapper;
    private PatchValidationMapper validationMapper;
    private TicketAuditService auditService;
    private PatchDeliveryService service;
    private KnowledgeService knowledgeService;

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
        TicketTextProcessor textProcessor = new TicketTextProcessor(new SecretScanner(properties), properties);
        TicketMutationLock lock = new TicketMutationLock();
        TicketService ticketService = new TicketService(ticketMapper, mock(RepositoryMapper.class),
                mock(SnapshotMapper.class), investigationMapper, mock(TicketCommentMapper.class), textProcessor,
                auditService, txManager, new RepositoryMutationLock(), lock, mock(BusinessModuleService.class));
        PatchReviewSupport support = new PatchReviewSupport(investigationMapper, patchMapper, validationMapper);
        PatchReviewService reviewService = new PatchReviewService(ticketMapper, reviewMapper, deliveryMapper,
                support, ticketService, auditService, textProcessor, txManager, lock);
        service = new PatchDeliveryService(ticketMapper, reviewMapper, deliveryMapper, validationMapper, support,
                reviewService, ticketService, auditService, textProcessor, txManager, lock);
        knowledgeService = mock(KnowledgeService.class);
        doAnswer(inv -> {
            TicketPatchDelivery delivery = inv.getArgument(0);
            delivery.setId(900L);
            return 1;
        }).when(deliveryMapper).insert(any(TicketPatchDelivery.class));
        when(deliveryMapper.findByTicketId(TICKET_ID)).thenReturn(List.of());
        when(reviewMapper.findByTicketId(TICKET_ID)).thenReturn(List.of());
    }

    @Test
    void successfulDeliveryCallsKnowledgeDraftHookAfterDeliveryInsert() {
        service.setKnowledgeService(knowledgeService);
        stubDeliverable();

        TicketPatchReviewView view = service.deliver(TICKET_ID, new PatchDeliveryRequest("dave"));

        assertNotNull(view);
        InOrder order = inOrder(deliveryMapper, knowledgeService);
        order.verify(deliveryMapper).insert(any(TicketPatchDelivery.class));
        order.verify(knowledgeService).ensureDraftFromResolvedTicket(TICKET_ID);
    }

    @Test
    void knowledgeHookFailureNeverBreaksG3Delivery() {
        service.setKnowledgeService(knowledgeService);
        stubDeliverable();
        doThrow(new IllegalStateException("boom")).when(knowledgeService).ensureDraftFromResolvedTicket(TICKET_ID);

        TicketPatchReviewView view = service.deliver(TICKET_ID, new PatchDeliveryRequest("dave"));

        assertNotNull(view);
        verify(deliveryMapper).insert(any(TicketPatchDelivery.class));
        verify(ticketMapper).transitionStatus(TICKET_ID, "VERIFYING", "RESOLVED", 5, null);
        verify(knowledgeService).ensureDraftFromResolvedTicket(TICKET_ID);
    }

    @Test
    void oldConstructorWithoutKnowledgeServiceStillDeliversWithoutHook() {
        stubDeliverable();

        TicketPatchReviewView view = service.deliver(TICKET_ID, new PatchDeliveryRequest("dave"));

        assertNotNull(view);
        verify(deliveryMapper).insert(any(TicketPatchDelivery.class));
        verify(ticketMapper).transitionStatus(TICKET_ID, "VERIFYING", "RESOLVED", 5, null);
    }

    @Test
    void repeatedIdempotentDeliveryStillCallsHookForSelfHealWithoutNewDeliveryRow() {
        service.setKnowledgeService(knowledgeService);
        BugTicket resolved = ticket("RESOLVED", 6);
        when(ticketMapper.findById(TICKET_ID)).thenReturn(resolved);
        stubCandidate("READY", "PASSED", DIFF);
        TicketPatchReview approved = review();
        TicketPatchDelivery existing = new TicketPatchDelivery();
        existing.setId(900L);
        existing.setTicketId(TICKET_ID);
        existing.setReviewId(700L);
        existing.setPatchSuggestionId(PATCH_ID);
        existing.setPatchVersion(1);
        existing.setPatchValidationId(VALIDATION_ID);
        existing.setDiffHash(DIFF_HASH);
        existing.setFilename("repopilot-ticket-4-patch-v1.patch");
        existing.setDiffBytes((long) DIFF.getBytes(StandardCharsets.UTF_8).length);
        when(deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(existing);
        when(reviewMapper.findById(700L)).thenReturn(approved);
        when(reviewMapper.findByTicketId(TICKET_ID)).thenReturn(List.of(approved));
        when(deliveryMapper.findByTicketId(TICKET_ID)).thenReturn(List.of(existing));

        service.deliver(TICKET_ID, new PatchDeliveryRequest("dave"));

        verify(deliveryMapper, never()).insert(any());
        verify(ticketMapper, never()).transitionStatus(anyLong(), anyString(), anyString(), anyInt(), any());
        verify(knowledgeService).ensureDraftFromResolvedTicket(TICKET_ID);
    }

    private void stubDeliverable() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("VERIFYING", 5));
        stubCandidate("READY", "PASSED", DIFF);
        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(review());
        when(ticketMapper.transitionStatus(TICKET_ID, "VERIFYING", "RESOLVED", 5, null)).thenReturn(1);
    }

    private void stubCandidate(String patchStatus, String validationStatus, String diff) {
        TicketInvestigation relation = new TicketInvestigation();
        relation.setTicketId(TICKET_ID);
        relation.setInvestigationTaskId(TASK_ID);
        when(investigationMapper.findLatestByTicketId(TICKET_ID)).thenReturn(relation);
        PatchSuggestion patch = new PatchSuggestion();
        patch.setId(PATCH_ID);
        patch.setInvestigationTaskId(TASK_ID);
        patch.setVersion(1);
        patch.setStatus(patchStatus);
        patch.setDiffText(diff);
        when(patchMapper.findLatestByTaskId(TASK_ID)).thenReturn(patch);
        PatchValidation validation = new PatchValidation();
        validation.setId(VALIDATION_ID);
        validation.setPatchSuggestionId(PATCH_ID);
        validation.setStatus(validationStatus);
        when(validationMapper.findLatestByPatchId(PATCH_ID)).thenReturn(validation);
        when(validationMapper.findById(VALIDATION_ID)).thenReturn(validation);
    }

    private static BugTicket ticket(String status, int lock) {
        BugTicket t = new BugTicket();
        t.setId(TICKET_ID);
        t.setTicketNo("BUG-20261226-0002");
        t.setTitle("支付回调重复通知");
        t.setStatus(status);
        t.setLockVersion(lock);
        t.setRepositoryId(13L);
        return t;
    }

    private static TicketPatchReview review() {
        TicketPatchReview r = new TicketPatchReview();
        r.setId(700L);
        r.setTicketId(TICKET_ID);
        r.setInvestigationTaskId(TASK_ID);
        r.setPatchSuggestionId(PATCH_ID);
        r.setPatchVersion(1);
        r.setPatchValidationId(VALIDATION_ID);
        r.setDiffHash(DIFF_HASH);
        r.setDecision("APPROVED");
        r.setReviewer("alice");
        return r;
    }
}
