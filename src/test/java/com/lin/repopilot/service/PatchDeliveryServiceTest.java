package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import com.lin.repopilot.model.dto.PatchDeliveryRequest;
import com.lin.repopilot.model.dto.PatchDownload;
import com.lin.repopilot.model.dto.TicketPatchReviewView;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.PatchSuggestion;
import com.lin.repopilot.model.entity.PatchValidation;
import com.lin.repopilot.model.entity.TicketInvestigation;
import com.lin.repopilot.model.entity.TicketPatchDelivery;
import com.lin.repopilot.model.entity.TicketPatchReview;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

class PatchDeliveryServiceTest {

    private static final long TICKET_ID = 1L;
    private static final long TASK_ID = 49L;
    private static final long PATCH_ID = 101L;
    private static final long VALIDATION_ID = 501L;
    private static final String DIFF = "--- a/A.java\n+++ b/A.java\n@@ -1 +1 @@\n-a\n+b\n";
    private static final String DIFF_HASH = "4c7c6877ad520cd2c0afdf9262b94da9946f74c534435a845ffe08553ccfc5b8";
    private static final String FILENAME = "repopilot-ticket-1-patch-v1.patch";
    private static final int DIFF_BYTES = DIFF.getBytes(StandardCharsets.UTF_8).length;

    private BugTicketMapper ticketMapper;
    private TicketPatchReviewMapper reviewMapper;
    private TicketPatchDeliveryMapper deliveryMapper;
    private TicketInvestigationMapper investigationMapper;
    private PatchSuggestionMapper patchMapper;
    private PatchValidationMapper validationMapper;
    private TicketAuditService auditService;
    private PatchReviewSupport support;
    private PatchReviewService reviewService;
    private PatchDeliveryService service;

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
        support = new PatchReviewSupport(investigationMapper, patchMapper, validationMapper);
        reviewService = new PatchReviewService(ticketMapper, reviewMapper, deliveryMapper, support, ticketService,
                auditService, textProcessor, txManager, lock);
        service = new PatchDeliveryService(ticketMapper, reviewMapper, deliveryMapper, validationMapper, support,
                reviewService, ticketService, auditService, textProcessor, txManager, lock);
        when(validationMapper.findById(VALIDATION_ID)).thenReturn(validation(VALIDATION_ID, "PASSED"));
        doAnswer(inv -> {
            TicketPatchDelivery delivery = inv.getArgument(0);
            delivery.setId(900L);
            return 1;
        }).when(deliveryMapper).insert(any(TicketPatchDelivery.class));
        when(deliveryMapper.findByTicketId(TICKET_ID)).thenReturn(List.of());
        when(reviewMapper.findByTicketId(TICKET_ID)).thenReturn(List.of());
    }

    @Test
    void deliverMovesVerifyingToResolvedWithRecordAndAudit() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("VERIFYING", 5));
        stubCandidate("READY", "PASSED", DIFF);
        TicketPatchReview approved = review(700L, "APPROVED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH);
        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(approved);
        when(ticketMapper.transitionStatus(TICKET_ID, "VERIFYING", "RESOLVED", 5, null)).thenReturn(1);

        TicketPatchReviewView view = service.deliver(TICKET_ID, new PatchDeliveryRequest(" dave "));

        ArgumentCaptor<TicketPatchDelivery> captor = ArgumentCaptor.forClass(TicketPatchDelivery.class);
        verify(deliveryMapper).insert(captor.capture());
        TicketPatchDelivery saved = captor.getValue();
        assertEquals(900L, saved.getId());
        assertEquals(TICKET_ID, saved.getTicketId());
        assertEquals(700L, saved.getReviewId());
        assertEquals(PATCH_ID, saved.getPatchSuggestionId());
        assertEquals(1, saved.getPatchVersion());
        assertEquals(VALIDATION_ID, saved.getPatchValidationId());
        assertEquals(DIFF_HASH, saved.getDiffHash());
        assertEquals(FILENAME, saved.getFilename());
        assertEquals((long) DIFF_BYTES, saved.getDiffBytes());
        assertEquals("dave", saved.getDeliveredBy());
        assertNotNull(saved.getDeliveredAt());

        verify(ticketMapper).transitionStatus(TICKET_ID, "VERIFYING", "RESOLVED", 5, null);
        ArgumentCaptor<Map<String, Object>> detail = mapCaptor();
        verify(auditService).record(eq(TICKET_ID), eq("PATCH_DELIVERY"), eq(900L), eq("PATCH_DELIVERED"),
                eq("VERIFYING"), eq("RESOLVED"), eq("HUMAN"), eq("dave"), detail.capture());
        assertEquals(TASK_ID, detail.getValue().get("investigationTaskId"));
        assertEquals(PATCH_ID, detail.getValue().get("patchSuggestionId"));
        assertEquals(1, detail.getValue().get("patchVersion"));
        assertEquals(VALIDATION_ID, detail.getValue().get("patchValidationId"));
        assertEquals(DIFF_HASH, detail.getValue().get("diffHash"));
        assertEquals(700L, detail.getValue().get("reviewId"));
        assertEquals(FILENAME, detail.getValue().get("filename"));
        assertEquals((long) DIFF_BYTES, detail.getValue().get("diffBytes"));
        assertNotNull(view);
    }

    @Test
    void deliverCountsUtf8BytesExactly() {
        String diffWithChinese = "--- a/A.java\n+++ b/A.java\n@@ -1 +1 @@\n-旧值\n+新值\n";
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("VERIFYING", 5));
        stubCandidate("READY", "PASSED", diffWithChinese);
        String hash = PatchReviewSupport.sha256Hex(diffWithChinese);
        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(
                review(700L, "APPROVED", PATCH_ID, 1, VALIDATION_ID, hash));
        when(ticketMapper.transitionStatus(TICKET_ID, "VERIFYING", "RESOLVED", 5, null)).thenReturn(1);

        service.deliver(TICKET_ID, new PatchDeliveryRequest("dave"));

        ArgumentCaptor<TicketPatchDelivery> captor = ArgumentCaptor.forClass(TicketPatchDelivery.class);
        verify(deliveryMapper).insert(captor.capture());
        assertEquals((long) diffWithChinese.getBytes(StandardCharsets.UTF_8).length, captor.getValue().getDiffBytes());
        assertTrue(captor.getValue().getDiffBytes() > diffWithChinese.length());
    }

    @Test
    void deliverIsIdempotentWhenResolvedWithConsistentDelivery() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("RESOLVED", 6));
        stubCandidate("READY", "PASSED", DIFF);
        TicketPatchReview approved = review(700L, "APPROVED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH);
        TicketPatchDelivery existing = delivery(900L, 700L, PATCH_ID, 1, VALIDATION_ID, DIFF_HASH, FILENAME,
                (long) DIFF_BYTES);
        when(deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(existing);
        when(reviewMapper.findById(700L)).thenReturn(approved);
        when(reviewMapper.findByTicketId(TICKET_ID)).thenReturn(List.of(approved));
        when(deliveryMapper.findByTicketId(TICKET_ID)).thenReturn(List.of(existing));

        TicketPatchReviewView view = service.deliver(TICKET_ID, new PatchDeliveryRequest("dave"));

        verify(deliveryMapper, never()).insert(any());
        verify(ticketMapper, never()).transitionStatus(anyLong(), anyString(), anyString(), anyInt(), any());
        verify(auditService, never()).record(anyLong(), anyString(), any(), anyString(), any(), any(), anyString(),
                anyString(), any());
        assertEquals("RESOLVED", view.ticketStatus());
        assertEquals(900L, view.delivery().id());
    }

    @Test
    void deliverIdempotentRefusesWhenArtifactChangedAfterDelivery() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("RESOLVED", 6));
        stubCandidate("READY", "PASSED", DIFF);
        TicketPatchReview approved = review(700L, "APPROVED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH);
        TicketPatchDelivery existing = delivery(900L, 700L, PATCH_ID, 1, VALIDATION_ID, "0".repeat(64), FILENAME,
                (long) DIFF_BYTES);
        when(deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(existing);
        when(reviewMapper.findById(700L)).thenReturn(approved);

        BizException e = assertThrows(BizException.class,
                () -> service.deliver(TICKET_ID, new PatchDeliveryRequest("dave")));
        assertEquals(ErrorCode.PATCH_NOT_DELIVERED, e.errorCode());
        verify(deliveryMapper, never()).insert(any());
        verify(auditService, never()).record(anyLong(), anyString(), any(), anyString(), any(), any(), anyString(),
                anyString(), any());

        // Stored byte length no longer matches the recomputed UTF-8 diff size: repeated delivery
        // must be refused exactly like download, not silently treated as idempotent.
        TicketPatchDelivery badBytes = delivery(900L, 700L, PATCH_ID, 1, VALIDATION_ID, DIFF_HASH, FILENAME,
                (long) DIFF_BYTES + 1);
        when(deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(badBytes);
        BizException bytes = assertThrows(BizException.class,
                () -> service.deliver(TICKET_ID, new PatchDeliveryRequest("dave")));
        assertEquals(ErrorCode.PATCH_NOT_DELIVERED, bytes.errorCode());
        assertTrue(bytes.getMessage().contains("字节数"));
        verify(deliveryMapper, never()).insert(any());
    }

    @Test
    void deliverRejectsWithoutApprovedReviewOrWithNonApprovedDecision() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("VERIFYING", 5));
        stubCandidate("READY", "PASSED", DIFF);

        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(null);
        BizException none = assertThrows(BizException.class,
                () -> service.deliver(TICKET_ID, new PatchDeliveryRequest("dave")));
        assertEquals(ErrorCode.PATCH_NOT_DELIVERED, none.errorCode());
        assertTrue(none.getMessage().contains("尚无补丁审核记录"));

        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(
                review(700L, "REJECTED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH));
        BizException rejected = assertThrows(BizException.class,
                () -> service.deliver(TICKET_ID, new PatchDeliveryRequest("dave")));
        assertEquals(ErrorCode.PATCH_NOT_DELIVERED, rejected.errorCode());
        assertTrue(rejected.getMessage().contains("不是 APPROVED"));

        verify(deliveryMapper, never()).insert(any());
        verify(ticketMapper, never()).transitionStatus(anyLong(), anyString(), anyString(), anyInt(), any());
        verify(auditService, never()).record(anyLong(), anyString(), any(), anyString(), any(), any(), anyString(),
                anyString(), any());
    }

    @Test
    void deliverRejectsNonPassedOrMissingValidation() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("VERIFYING", 5));
        TicketPatchReview approved = review(700L, "APPROVED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH);
        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(approved);

        stubCandidate("READY", "TEST_FAILED", DIFF);
        BizException failed = assertThrows(BizException.class,
                () -> service.deliver(TICKET_ID, new PatchDeliveryRequest("dave")));
        assertEquals(ErrorCode.PATCH_NOT_DELIVERED, failed.errorCode());
        assertTrue(failed.getMessage().contains("不是 PASSED"));

        when(investigationMapper.findLatestByTicketId(TICKET_ID)).thenReturn(relation());
        when(patchMapper.findLatestByTaskId(TASK_ID)).thenReturn(patch(PATCH_ID, 1, "READY", DIFF));
        when(validationMapper.findLatestByPatchId(PATCH_ID)).thenReturn(null);
        BizException missing = assertThrows(BizException.class,
                () -> service.deliver(TICKET_ID, new PatchDeliveryRequest("dave")));
        assertEquals(ErrorCode.PATCH_NOT_DELIVERED, missing.errorCode());
        verify(deliveryMapper, never()).insert(any());
        verify(auditService, never()).record(anyLong(), anyString(), any(), anyString(), any(), any(), anyString(),
                anyString(), any());
    }

    @Test
    void deliverRejectsNewerPatchVersionOrChangedValidationOrHash() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("VERIFYING", 5));

        // Newer patch version v2 exists after approving v1.
        when(investigationMapper.findLatestByTicketId(TICKET_ID)).thenReturn(relation());
        when(patchMapper.findLatestByTaskId(TASK_ID)).thenReturn(patch(102L, 2, "READY", DIFF));
        when(validationMapper.findLatestByPatchId(102L)).thenReturn(validation(502L, "PASSED"));
        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(
                review(700L, "APPROVED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH));
        BizException newer = assertThrows(BizException.class,
                () -> service.deliver(TICKET_ID, new PatchDeliveryRequest("dave")));
        assertEquals(ErrorCode.PATCH_NOT_DELIVERED, newer.errorCode());
        assertTrue(newer.getMessage().contains("更新"));

        // Validation id changed after approval.
        stubCandidate("READY", "PASSED", DIFF);
        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(
                review(700L, "APPROVED", PATCH_ID, 1, 500L, DIFF_HASH));
        BizException validationChanged = assertThrows(BizException.class,
                () -> service.deliver(TICKET_ID, new PatchDeliveryRequest("dave")));
        assertEquals(ErrorCode.PATCH_NOT_DELIVERED, validationChanged.errorCode());
        assertTrue(validationChanged.getMessage().contains("验证记录"));

        // Diff hash changed after approval.
        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(
                review(700L, "APPROVED", PATCH_ID, 1, VALIDATION_ID, "f".repeat(64)));
        BizException hashChanged = assertThrows(BizException.class,
                () -> service.deliver(TICKET_ID, new PatchDeliveryRequest("dave")));
        assertEquals(ErrorCode.PATCH_NOT_DELIVERED, hashChanged.errorCode());
        assertTrue(hashChanged.getMessage().contains("哈希"));

        verify(deliveryMapper, never()).insert(any());
        verify(auditService, never()).record(anyLong(), anyString(), any(), anyString(), any(), any(), anyString(),
                anyString(), any());
    }

    @Test
    void deliverRejectsWrongStateAndResolvedWithoutDelivery() {
        stubCandidate("READY", "PASSED", DIFF);
        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(
                review(700L, "APPROVED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH));

        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 3));
        BizException fixing = assertThrows(BizException.class,
                () -> service.deliver(TICKET_ID, new PatchDeliveryRequest("dave")));
        assertEquals(ErrorCode.INVALID_STATE_TRANSITION, fixing.errorCode());

        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("RESOLVED", 6));
        when(deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(null);
        BizException resolved = assertThrows(BizException.class,
                () -> service.deliver(TICKET_ID, new PatchDeliveryRequest("dave")));
        assertEquals(ErrorCode.PATCH_NOT_DELIVERED, resolved.errorCode());
        assertTrue(resolved.getMessage().contains("缺少交付记录"));
        verify(deliveryMapper, never()).insert(any());
    }

    @Test
    void deliverValidatesDeliveredBy() {
        assertEquals(ErrorCode.INVALID_PARAMETER,
                assertThrows(BizException.class, () -> service.deliver(TICKET_ID, null)).errorCode());
        assertEquals(ErrorCode.INVALID_PARAMETER,
                assertThrows(BizException.class, () -> service.deliver(TICKET_ID,
                        new PatchDeliveryRequest("  "))).errorCode());
        assertEquals(ErrorCode.INVALID_PARAMETER,
                assertThrows(BizException.class, () -> service.deliver(TICKET_ID,
                        new PatchDeliveryRequest("x".repeat(65)))).errorCode());
        verify(deliveryMapper, never()).insert(any());
    }

    @Test
    void deliverOptimisticLockConflictThrowsTicketConflictWithoutAudit() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("VERIFYING", 5));
        stubCandidate("READY", "PASSED", DIFF);
        when(reviewMapper.findLatestByTicketId(TICKET_ID)).thenReturn(
                review(700L, "APPROVED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH));
        when(ticketMapper.transitionStatus(TICKET_ID, "VERIFYING", "RESOLVED", 5, null)).thenReturn(0);

        BizException e = assertThrows(BizException.class,
                () -> service.deliver(TICKET_ID, new PatchDeliveryRequest("dave")));
        assertEquals(ErrorCode.TICKET_CONFLICT, e.errorCode());
        verify(auditService, never()).record(anyLong(), anyString(), any(), anyString(), any(), any(), anyString(),
                anyString(), any());
    }

    @Test
    void downloadBeforeDeliveryIs409EvenIfApproved() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("VERIFYING", 5));
        when(deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(null);

        BizException e = assertThrows(BizException.class, () -> service.download(TICKET_ID));
        assertEquals(ErrorCode.PATCH_NOT_DELIVERED, e.errorCode());
        assertTrue(e.getMessage().contains("尚未确认交付"));
    }

    @Test
    void downloadReturnsDeliveredPatchAndVerifiesHashAndBytes() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("RESOLVED", 6));
        stubCandidate("READY", "PASSED", DIFF);
        TicketPatchReview approved = review(700L, "APPROVED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH);
        TicketPatchDelivery existing = delivery(900L, 700L, PATCH_ID, 1, VALIDATION_ID, DIFF_HASH, FILENAME,
                (long) DIFF_BYTES);
        when(deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(existing);
        when(reviewMapper.findById(700L)).thenReturn(approved);

        PatchDownload download = service.download(TICKET_ID);

        assertEquals(FILENAME, download.filename());
        assertEquals(DIFF, download.diffText());
    }

    @Test
    void downloadRejectsHashOrByteMismatch() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("RESOLVED", 6));
        stubCandidate("READY", "PASSED", DIFF);
        TicketPatchReview approved = review(700L, "APPROVED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH);
        when(reviewMapper.findById(700L)).thenReturn(approved);

        TicketPatchDelivery badHash = delivery(900L, 700L, PATCH_ID, 1, VALIDATION_ID, "0".repeat(64), FILENAME,
                (long) DIFF_BYTES);
        when(deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(badHash);
        BizException hashError = assertThrows(BizException.class, () -> service.download(TICKET_ID));
        assertEquals(ErrorCode.PATCH_NOT_DELIVERED, hashError.errorCode());
        assertTrue(hashError.getMessage().contains("不一致"));

        TicketPatchDelivery badBytes = delivery(900L, 700L, PATCH_ID, 1, VALIDATION_ID, DIFF_HASH, FILENAME,
                (long) DIFF_BYTES + 1);
        when(deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(badBytes);
        BizException byteError = assertThrows(BizException.class, () -> service.download(TICKET_ID));
        assertEquals(ErrorCode.PATCH_NOT_DELIVERED, byteError.errorCode());
        assertTrue(byteError.getMessage().contains("字节数"));

        TicketPatchDelivery badName = delivery(900L, 700L, PATCH_ID, 1, VALIDATION_ID, DIFF_HASH, "../evil.patch",
                (long) DIFF_BYTES);
        when(deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(badName);
        BizException nameError = assertThrows(BizException.class, () -> service.download(TICKET_ID));
        assertEquals(ErrorCode.PATCH_NOT_DELIVERED, nameError.errorCode());
        assertTrue(nameError.getMessage().contains("文件名"));
    }

    @Test
    void downloadRejectsMissingReviewWith404AndRejectedReviewWith409() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("RESOLVED", 6));
        stubCandidate("READY", "PASSED", DIFF);
        TicketPatchDelivery existing = delivery(900L, 700L, PATCH_ID, 1, VALIDATION_ID, DIFF_HASH, FILENAME,
                (long) DIFF_BYTES);
        when(deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(existing);

        when(reviewMapper.findById(700L)).thenReturn(null);
        BizException missing = assertThrows(BizException.class, () -> service.download(TICKET_ID));
        assertEquals(ErrorCode.PATCH_REVIEW_NOT_FOUND, missing.errorCode());

        when(reviewMapper.findById(700L)).thenReturn(review(700L, "REJECTED", PATCH_ID, 1, VALIDATION_ID, DIFF_HASH));
        BizException rejected = assertThrows(BizException.class, () -> service.download(TICKET_ID));
        assertEquals(ErrorCode.PATCH_NOT_DELIVERED, rejected.errorCode());
        assertTrue(rejected.getMessage().contains("APPROVED"));
    }

    @Test
    void getLatestDeliveryReturns404WhenMissingAndViewWhenPresent() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("RESOLVED", 6));
        when(deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(null);
        assertEquals(ErrorCode.PATCH_DELIVERY_NOT_FOUND,
                assertThrows(BizException.class, () -> service.getLatestDelivery(TICKET_ID)).errorCode());

        TicketPatchDelivery existing = delivery(900L, 700L, PATCH_ID, 1, VALIDATION_ID, DIFF_HASH, FILENAME,
                (long) DIFF_BYTES);
        when(deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(existing);
        var view = service.getLatestDelivery(TICKET_ID);
        assertEquals(900L, view.id());
        assertEquals(FILENAME, view.filename());
        assertEquals("dave", view.deliveredBy());
        assertEquals(DIFF_HASH, view.diffHash());
        assertFalse(view.filename().contains(".."));
    }

    @Test
    void deliverRejectsMissingTicket() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(null);
        assertEquals(ErrorCode.TICKET_NOT_FOUND,
                assertThrows(BizException.class,
                        () -> service.deliver(TICKET_ID, new PatchDeliveryRequest("dave"))).errorCode());
        assertEquals(ErrorCode.TICKET_NOT_FOUND,
                assertThrows(BizException.class, () -> service.download(TICKET_ID)).errorCode());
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

    private static TicketPatchDelivery delivery(long id, long reviewId, long patchId, int version,
                                               long validationId, String hash, String filename, long bytes) {
        TicketPatchDelivery delivery = new TicketPatchDelivery();
        delivery.setId(id);
        delivery.setTicketId(TICKET_ID);
        delivery.setReviewId(reviewId);
        delivery.setPatchSuggestionId(patchId);
        delivery.setPatchVersion(version);
        delivery.setPatchValidationId(validationId);
        delivery.setDiffHash(hash);
        delivery.setFilename(filename);
        delivery.setDiffBytes(bytes);
        delivery.setDeliveredBy("dave");
        return delivery;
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
