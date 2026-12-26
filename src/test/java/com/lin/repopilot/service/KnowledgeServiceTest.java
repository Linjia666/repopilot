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
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.model.dto.KnowledgeEntryView;
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.model.dto.PublishKnowledgeRequest;
import com.lin.repopilot.model.dto.UpdateKnowledgeRequest;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.InvestigationTask;
import com.lin.repopilot.model.entity.KnowledgeEntry;
import com.lin.repopilot.model.entity.KnowledgeRef;
import com.lin.repopilot.model.entity.PatchSuggestion;
import com.lin.repopilot.model.entity.PatchValidation;
import com.lin.repopilot.model.entity.RepositoryEntity;
import com.lin.repopilot.model.entity.TestQualitySummary;
import com.lin.repopilot.model.entity.TicketComment;
import com.lin.repopilot.model.entity.TicketInvestigation;
import com.lin.repopilot.model.entity.TicketPatchDelivery;
import com.lin.repopilot.model.entity.TicketPatchReview;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class KnowledgeServiceTest {

    private static final long TICKET_ID = 4L;
    private static final long ENTRY_ID = 700L;
    private static final String FP = "a".repeat(64);

    private KnowledgeServiceTestSupport s;
    private BugTicket ticket;
    private RepositoryEntity repo;

    @BeforeEach
    void setUp() {
        s = new KnowledgeServiceTestSupport();
        ticket = resolvedTicket();
        repo = new RepositoryEntity();
        repo.setId(13L);
        repo.setName("mall-pay");
        repo.setFullName("fixture/mall-pay");
        when(s.ticketMapper.findById(TICKET_ID)).thenReturn(ticket);
        when(s.repositoryMapper.findById(13L)).thenReturn(repo);
        when(s.entryMapper.insert(any(KnowledgeEntry.class))).thenAnswer(inv -> {
            KnowledgeEntry entry = inv.getArgument(0);
            entry.setId(ENTRY_ID);
            return 1;
        });
    }

    @Test
    void ensureDraftRejectsNonResolvedTicket() {
        ticket.setStatus("FIXING");
        BizException ex = assertThrows(BizException.class, () -> s.service.ensureDraftFromResolvedTicket(TICKET_ID));
        assertEquals(ErrorCode.KNOWLEDGE_TICKET_NOT_RESOLVED, ex.errorCode());
        assertEquals(409, ex.errorCode().httpStatus());
        verify(s.entryMapper, never()).insert(any());
    }

    @Test
    void ensureDraftRejectsMissingOrDeletedTicket() {
        when(s.ticketMapper.findById(999L)).thenReturn(null);
        BizException missing = assertThrows(BizException.class,
                () -> s.service.ensureDraftFromResolvedTicket(999L));
        assertEquals(ErrorCode.TICKET_NOT_FOUND, missing.errorCode());

        ticket.setDeletedAt(LocalDateTime.now());
        BizException deleted = assertThrows(BizException.class,
                () -> s.service.ensureDraftFromResolvedTicket(TICKET_ID));
        assertEquals(ErrorCode.TICKET_NOT_FOUND, deleted.errorCode());
        verify(s.entryMapper, never()).insert(any());
    }

    @Test
    void ensureDraftBuildsFromReportCommentDeliveryValidationAndTestQuality() {
        stubFullSourceData("AVAILABLE", "PASSED", "COMPARED");

        KnowledgeEntryView view = s.service.ensureDraftFromResolvedTicket(TICKET_ID);

        assertEquals(ENTRY_ID, view.id());
        assertEquals("DRAFT", view.status());
        assertEquals("BUG-20261226-0002", view.sourceTicketNo());
        assertEquals("fixture/mall-pay", view.repositoryFullName());
        assertEquals(FP, view.errorFingerprint());
        assertEquals("支付回调重复通知导致重复入账（Phase 11 演示）", view.title());
        assertTrue(view.rootCause().contains("问题重述：支付回调重复通知导致重复入账"));
        assertTrue(view.rootCause().contains("根因假设："));
        assertTrue(view.rootCause().contains("- [HIGH] PayCallbackService 缺少幂等校验"));
        assertTrue(view.rootCause().contains("根因确认补充：确认缺少幂等校验"));
        assertTrue(view.fixSummary().contains("交付补丁：v3（来源：manual-knowledge-demo-fix）"));
        assertTrue(view.fixSummary().contains("修复要点："));
        assertTrue(view.fixSummary().contains("- 记录已处理的 notifyId 实现幂等"));
        assertTrue(view.verificationSummary().contains("沙箱验证：PASSED（退出码 0）"));
        assertTrue(view.verificationSummary().contains("测试质量：PASSED（总数 4，通过 3，失败 0，错误 0，跳过 1）"));
        assertTrue(view.verificationSummary().contains("相对基线 #15 新增失败 0 / 修复失败 2 / 持续失败 0"));
        assertFalse(view.redactionApplied());
        assertEquals(0, view.lockVersion());
        assertEquals(50L, view.sourceTaskId());
        assertEquals(50L, view.investigationTaskId());
        assertEquals(10L, view.patchSuggestionId());
        assertEquals(16L, view.patchValidationId());
        assertEquals(7, view.refs().size());
        assertEquals(List.of("INVESTIGATION_TASK", "PATCH_SUGGESTION", "PATCH_VALIDATION", "PATCH_REVIEW",
                        "PATCH_DELIVERY", "TEST_QUALITY_SUMMARY", "G1_COMMENT"),
                view.refs().stream().map(r -> r.refType()).toList());
        assertTrue(view.refs().get(0).refLabel().contains("glm-4-flash"));
        assertTrue(view.refs().get(1).refLabel().contains("manual-knowledge-demo-fix"));

        ArgumentCaptor<KnowledgeEntry> entryCaptor = ArgumentCaptor.forClass(KnowledgeEntry.class);
        verify(s.entryMapper).insert(entryCaptor.capture());
        assertEquals("DRAFT", entryCaptor.getValue().getStatus());
        assertEquals(FP, entryCaptor.getValue().getErrorFingerprint());
        verify(s.auditService).record(eq(TICKET_ID), eq("KNOWLEDGE_ENTRY"), eq(ENTRY_ID),
                eq("KNOWLEDGE_DRAFT_CREATED"), isNull(), eq("DRAFT"), eq("SYSTEM"), eq("knowledge-service"),
                anyMap());
    }

    @Test
    void ensureDraftHandlesNotAvailableTestQualityHonestly() {
        stubFullSourceData("NOT_AVAILABLE", "NOT_AVAILABLE", "NOT_COMPARED");
        TestQualitySummary tq = new TestQualitySummary();
        tq.setId(5L);
        tq.setPatchValidationId(16L);
        tq.setReportStatus("NOT_AVAILABLE");
        tq.setReasonCode("NOT_EXECUTED");
        tq.setReason("测试未正常完成（验证状态：COMPILE_FAILED，退出码 12），不作测试通过/失败判定");
        tq.setTestVerdict("NOT_AVAILABLE");
        when(s.testQualityMapper.findByValidationId(16L)).thenReturn(tq);

        KnowledgeEntryView view = s.service.ensureDraftFromResolvedTicket(TICKET_ID);

        assertTrue(view.verificationSummary().contains("测试质量：NOT_AVAILABLE（测试未正常完成"));
        assertTrue(view.verificationSummary().contains("未据此判定通过"));
        assertFalse(view.verificationSummary().contains("通过 0"));
        assertFalse(view.verificationSummary().contains("失败 0"));
    }

    @Test
    void ensureDraftWithoutTestQualitySummaryWritesNotAvailable() {
        stubFullSourceData("AVAILABLE", "PASSED", "COMPARED");
        when(s.testQualityMapper.findByValidationId(16L)).thenReturn(null);

        KnowledgeEntryView view = s.service.ensureDraftFromResolvedTicket(TICKET_ID);

        assertTrue(view.verificationSummary().contains("测试质量：NOT_AVAILABLE（无测试质量摘要，未据此判定通过）"));
        assertEquals(6, view.refs().size());
    }

    @Test
    void ensureDraftIsIdempotentAndNeverOverwritesExistingPublishedEntry() {
        KnowledgeEntry existing = entry(ENTRY_ID, "PUBLISHED", 3);
        existing.setTitle("人工已发布标题");
        when(s.entryMapper.findBySourceTicketId(TICKET_ID)).thenReturn(existing);
        when(s.refMapper.findByKnowledgeId(ENTRY_ID)).thenReturn(List.of());

        KnowledgeEntryView view = s.service.ensureDraftFromResolvedTicket(TICKET_ID);

        assertEquals("PUBLISHED", view.status());
        assertEquals("人工已发布标题", view.title());
        assertEquals(3, view.lockVersion());
        verify(s.entryMapper, never()).insert(any());
        verify(s.entryMapper, never()).updateDraft(any(), anyInt());
        verify(s.auditService, never()).record(anyLong(), anyString(), anyLong(), anyString(), any(), any(),
                anyString(), anyString(), anyMap());
    }

    @Test
    void ensureDraftParsesBadReportJsonGracefully() {
        when(s.investigationMapper.findLatestByTicketId(TICKET_ID)).thenReturn(relation(50L));
        when(s.taskMapper.findById(50L)).thenReturn(task(50L));
        when(s.investigationMapper.findLatestConcludedReportJson(TICKET_ID)).thenReturn("{not-json");
        when(s.deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(null);
        when(s.commentMapper.findByTicketId(TICKET_ID)).thenReturn(List.of(comment(3L, "ROOT_CAUSE_CONFIRM",
                "人工确认根因")));

        KnowledgeEntryView view = s.service.ensureDraftFromResolvedTicket(TICKET_ID);

        assertTrue(view.rootCause().contains("根因确认补充：人工确认根因"));
        assertFalse(view.rootCause().contains("问题重述"));
        assertTrue(view.fixSummary().isEmpty());
        assertTrue(view.verificationSummary().isEmpty());
    }

    @Test
    void ensureDraftRedactsSecretsInPrefillAndSetsFlagWithoutRawLeak() {
        ticket.setTitle("支付回调重复入账 token=ghp_ABCDEFGHIJKLMNOPQRSTUVWX12");
        when(s.investigationMapper.findLatestByTicketId(TICKET_ID)).thenReturn(relation(50L));
        when(s.taskMapper.findById(50L)).thenReturn(task(50L));
        when(s.investigationMapper.findLatestConcludedReportJson(TICKET_ID)).thenReturn(
                "{\"problemRestatement\":\"password: MySuperSecret123 导致重复\",\"rootCauseHypotheses\":[]}");
        when(s.deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(delivery());
        PatchSuggestion patch = patch();
        patch.setEditsJson("{\"edits\":[{\"rationale\":\"移除 api_key=sk-1234567890abcdefghij1234567890\"}]}");
        when(s.patchMapper.findById(10L)).thenReturn(patch);
        when(s.validationMapper.findById(16L)).thenReturn(validation());
        when(s.testQualityMapper.findByValidationId(16L)).thenReturn(tq("AVAILABLE", "PASSED", "COMPARED"));
        when(s.commentMapper.findByTicketId(TICKET_ID)).thenReturn(List.of(comment(3L, "ROOT_CAUSE_CONFIRM",
                "确认根因 token=ghp_ZZZZZZZZZZZZZZZZZZZZZZZZ99")));

        KnowledgeEntryView view = s.service.ensureDraftFromResolvedTicket(TICKET_ID);

        assertTrue(view.redactionApplied());
        String combined = view.title() + "|" + view.rootCause() + "|" + view.fixSummary() + "|"
                + view.verificationSummary() + "|" + view.refs();
        assertFalse(combined.contains("ghp_ABCDEFGHIJKLMNOPQRSTUVWX12"));
        assertFalse(combined.contains("ghp_ZZZZZZZZZZZZZZZZZZZZZZZZ99"));
        assertFalse(combined.contains("MySuperSecret123"));
        assertFalse(combined.contains("sk-1234567890abcdefghij1234567890"));
        assertTrue(view.title().contains("gh***"));
    }

    @Test
    void ensureDraftExtractsFilesChangedWhenRationaleMissing() {
        stubFullSourceData("AVAILABLE", "PASSED", "COMPARED");
        PatchSuggestion patch = patch();
        patch.setEditsJson(null);
        patch.setValidationJson("{\"filesChanged\":[\"src/main/java/com/mall/pay/service/PayCallbackService.java\"]}");
        when(s.patchMapper.findById(10L)).thenReturn(patch);

        KnowledgeEntryView view = s.service.ensureDraftFromResolvedTicket(TICKET_ID);

        assertTrue(view.fixSummary().contains("涉及文件："));
        assertTrue(view.fixSummary().contains("PayCallbackService.java"));
    }

    @Test
    void ensureDraftReturnsConcurrentExistingEntryOnDuplicateKey() {
        KnowledgeEntry concurrent = entry(ENTRY_ID, "DRAFT", 0);
        concurrent.setTitle("并发已创建草稿");
        when(s.entryMapper.findBySourceTicketId(TICKET_ID)).thenReturn(null, null, concurrent);
        when(s.entryMapper.insert(any(KnowledgeEntry.class)))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("uk_knowledge_source_ticket"));
        when(s.refMapper.findByKnowledgeId(ENTRY_ID)).thenReturn(List.of());

        KnowledgeEntryView view = s.service.ensureDraftFromResolvedTicket(TICKET_ID);

        assertEquals(ENTRY_ID, view.id());
        assertEquals("并发已创建草稿", view.title());
        verify(s.entryMapper).insert(any(KnowledgeEntry.class));
        verify(s.auditService, never()).record(anyLong(), anyString(), anyLong(), anyString(), any(), any(),
                anyString(), anyString(), anyMap());
    }

    @Test
    void getByIdReturnsAggregatedIdsAndRejectsMissing() {
        KnowledgeEntry entry = entry(ENTRY_ID, "PUBLISHED", 2);
        entry.setSourceTicketId(TICKET_ID);
        when(s.entryMapper.findById(ENTRY_ID)).thenReturn(entry);
        when(s.refMapper.findByKnowledgeId(ENTRY_ID)).thenReturn(List.of(
                ref(ENTRY_ID, "INVESTIGATION_TASK", 50L, 0),
                ref(ENTRY_ID, "PATCH_SUGGESTION", 10L, 1),
                ref(ENTRY_ID, "PATCH_VALIDATION", 16L, 2)));

        KnowledgeEntryView view = s.service.getById(ENTRY_ID);

        assertEquals("PUBLISHED", view.status());
        assertEquals(50L, view.investigationTaskId());
        assertEquals(10L, view.patchSuggestionId());
        assertEquals(16L, view.patchValidationId());
        assertEquals("BUG-20261226-0002", view.sourceTicketNo());
        assertEquals("fixture/mall-pay", view.repositoryFullName());

        when(s.entryMapper.findById(999L)).thenReturn(null);
        BizException ex = assertThrows(BizException.class, () -> s.service.getById(999L));
        assertEquals(ErrorCode.KNOWLEDGE_ENTRY_NOT_FOUND, ex.errorCode());
        assertEquals(404, ex.errorCode().httpStatus());
    }

    @Test
    void listManagementValidatesPagingStatusAndKeyword() {
        assertThrows(BizException.class, () -> s.service.listManagement(null, null, null, 0, 20));
        assertThrows(BizException.class, () -> s.service.listManagement(null, null, null, 1, 101));
        assertThrows(BizException.class, () -> s.service.listManagement("BAD", null, null, 1, 20));
        assertThrows(BizException.class, () -> s.service.listManagement(null, null, "k".repeat(101), 1, 20));
        verify(s.entryMapper, never()).findPage(any(), any(), any(), anyLong(), anyInt());
    }

    @Test
    void listManagementReturnsDraftAndPublishedWithRefs() {
        KnowledgeEntry draft = entry(ENTRY_ID, "DRAFT", 0);
        draft.setSourceTicketId(TICKET_ID);
        KnowledgeEntry published = entry(701L, "PUBLISHED", 1);
        published.setSourceTicketId(TICKET_ID);
        when(s.entryMapper.countPage(null, 13L, null)).thenReturn(2L);
        when(s.entryMapper.findPage(eq(null), eq(13L), eq(null), eq(0L), eq(20))).thenReturn(List.of(draft, published));
        when(s.refMapper.findByKnowledgeIds(List.of(ENTRY_ID, 701L))).thenReturn(List.of(
                ref(ENTRY_ID, "PATCH_VALIDATION", 16L, 0), ref(701L, "PATCH_VALIDATION", 17L, 0)));

        PageView<KnowledgeEntryView> page = s.service.listManagement(null, 13L, null, 1, 20);

        assertEquals(2, page.total());
        assertEquals(2, page.items().size());
        assertEquals("DRAFT", page.items().get(0).status());
        assertEquals("PUBLISHED", page.items().get(1).status());
        assertEquals(16L, page.items().get(0).patchValidationId());
        assertEquals(17L, page.items().get(1).patchValidationId());
    }

    @Test
    void updateDraftEditsDraftBumpsLockAndAudits() {
        KnowledgeEntry entry = entry(ENTRY_ID, "DRAFT", 0);
        entry.setSourceTicketId(TICKET_ID);
        when(s.entryMapper.findById(ENTRY_ID)).thenReturn(entry);
        when(s.entryMapper.updateDraft(any(), eq(0))).thenReturn(1);
        when(s.refMapper.findByKnowledgeId(ENTRY_ID)).thenReturn(List.of(ref(ENTRY_ID, "PATCH_SUGGESTION", 10L, 0)));

        KnowledgeEntryView view = s.service.updateDraft(ENTRY_ID, new UpdateKnowledgeRequest(
                "新标题", "新根因", "新修复摘要", "新验证结论", "taylor", 0));

        assertEquals("新标题", view.title());
        assertEquals("新根因", view.rootCause());
        assertEquals("taylor", view.editedBy());
        assertEquals(1, view.lockVersion());
        assertFalse(view.redactionApplied());
        verify(s.entryMapper).updateDraft(any(KnowledgeEntry.class), eq(0));
        verify(s.auditService).record(eq(TICKET_ID), eq("KNOWLEDGE_ENTRY"), eq(ENTRY_ID), eq("KNOWLEDGE_UPDATED"),
                eq("DRAFT"), eq("DRAFT"), eq("HUMAN"), eq("taylor"), anyMap());
    }

    @Test
    void updateDraftRejectsPublishedAndStaleLock() {
        KnowledgeEntry published = entry(ENTRY_ID, "PUBLISHED", 2);
        published.setSourceTicketId(TICKET_ID);
        when(s.entryMapper.findById(ENTRY_ID)).thenReturn(published);
        BizException state = assertThrows(BizException.class, () -> s.service.updateDraft(ENTRY_ID,
                new UpdateKnowledgeRequest("t", "r", "f", "v", "taylor", 2)));
        assertEquals(ErrorCode.KNOWLEDGE_STATE_INVALID, state.errorCode());
        assertEquals(409, state.errorCode().httpStatus());

        KnowledgeEntry draft = entry(ENTRY_ID, "DRAFT", 5);
        draft.setSourceTicketId(TICKET_ID);
        when(s.entryMapper.findById(ENTRY_ID)).thenReturn(draft);
        BizException conflict = assertThrows(BizException.class, () -> s.service.updateDraft(ENTRY_ID,
                new UpdateKnowledgeRequest("t", "r", "f", "v", "taylor", 4)));
        assertEquals(ErrorCode.KNOWLEDGE_CONFLICT, conflict.errorCode());
        assertEquals(409, conflict.errorCode().httpStatus());
        verify(s.entryMapper, never()).updateDraft(any(), anyInt());
    }

    @Test
    void updateDraftRejectsBlankFieldsMissingActorOrLockVersion() {
        assertThrows(BizException.class, () -> s.service.updateDraft(ENTRY_ID, null));
        assertThrows(BizException.class, () -> s.service.updateDraft(ENTRY_ID,
                new UpdateKnowledgeRequest("t", "r", "f", "v", "taylor", null)));
        assertThrows(BizException.class, () -> s.service.updateDraft(ENTRY_ID,
                new UpdateKnowledgeRequest(" ", "r", "f", "v", "taylor", 0)));
        assertThrows(BizException.class, () -> s.service.updateDraft(ENTRY_ID,
                new UpdateKnowledgeRequest("t", "r", "f", "v", " ", 0)));
        verify(s.entryMapper, never()).updateDraft(any(), anyInt());
    }

    @Test
    void updateDraftRedactsSecretsAndNeverStoresRawValue() {
        KnowledgeEntry entry = entry(ENTRY_ID, "DRAFT", 0);
        entry.setSourceTicketId(TICKET_ID);
        when(s.entryMapper.findById(ENTRY_ID)).thenReturn(entry);
        when(s.entryMapper.updateDraft(any(), eq(0))).thenReturn(1);

        KnowledgeEntryView view = s.service.updateDraft(ENTRY_ID, new UpdateKnowledgeRequest(
                "标题", "根因含 token=ghp_ABCDEFGHIJKLMNOPQRSTUVWX12", "修复含 password: MySuperSecret123",
                "验证结论", "taylor", 0));

        assertTrue(view.redactionApplied());
        assertFalse(view.rootCause().contains("ghp_ABCDEFGHIJKLMNOPQRSTUVWX12"));
        assertFalse(view.fixSummary().contains("MySuperSecret123"));
        ArgumentCaptor<KnowledgeEntry> captor = ArgumentCaptor.forClass(KnowledgeEntry.class);
        verify(s.entryMapper).updateDraft(captor.capture(), eq(0));
        assertFalse(captor.getValue().getRootCause().contains("ghp_ABCDEFGHIJKLMNOPQRSTUVWX12"));
        assertFalse(captor.getValue().getFixSummary().contains("MySuperSecret123"));
    }

    @Test
    void updateDraftLockLossReturnsConflict() {
        KnowledgeEntry entry = entry(ENTRY_ID, "DRAFT", 0);
        entry.setSourceTicketId(TICKET_ID);
        KnowledgeEntry latest = entry(ENTRY_ID, "DRAFT", 1);
        when(s.entryMapper.findById(ENTRY_ID)).thenReturn(entry, latest);
        when(s.entryMapper.updateDraft(any(), eq(0))).thenReturn(0);

        BizException ex = assertThrows(BizException.class, () -> s.service.updateDraft(ENTRY_ID,
                new UpdateKnowledgeRequest("t", "r", "f", "v", "taylor", 0)));
        assertEquals(ErrorCode.KNOWLEDGE_CONFLICT, ex.errorCode());
        verify(s.auditService, never()).record(anyLong(), anyString(), anyLong(), anyString(), any(), any(),
                anyString(), anyString(), anyMap());
    }

    @Test
    void publishMovesDraftToPublishedWithPublisherTimeAndAudit() {
        KnowledgeEntry entry = entry(ENTRY_ID, "DRAFT", 0);
        entry.setSourceTicketId(TICKET_ID);
        when(s.entryMapper.findById(ENTRY_ID)).thenReturn(entry);
        when(s.entryMapper.publish(any(), eq(0))).thenReturn(1);

        KnowledgeEntryView view = s.service.publish(ENTRY_ID, new PublishKnowledgeRequest("taylor", 0));

        assertEquals("PUBLISHED", view.status());
        assertEquals("taylor", view.publishedBy());
        assertNotNull(view.publishedAt());
        assertEquals(1, view.lockVersion());
        verify(s.auditService).record(eq(TICKET_ID), eq("KNOWLEDGE_ENTRY"), eq(ENTRY_ID), eq("KNOWLEDGE_PUBLISHED"),
                eq("DRAFT"), eq("PUBLISHED"), eq("HUMAN"), eq("taylor"), anyMap());
    }

    @Test
    void publishRejectsPublishedStaleLockAndBlankRequiredFields() {
        KnowledgeEntry published = entry(ENTRY_ID, "PUBLISHED", 1);
        published.setSourceTicketId(TICKET_ID);
        when(s.entryMapper.findById(ENTRY_ID)).thenReturn(published);
        BizException state = assertThrows(BizException.class,
                () -> s.service.publish(ENTRY_ID, new PublishKnowledgeRequest("taylor", 1)));
        assertEquals(ErrorCode.KNOWLEDGE_STATE_INVALID, state.errorCode());

        KnowledgeEntry draft = entry(ENTRY_ID, "DRAFT", 2);
        draft.setSourceTicketId(TICKET_ID);
        when(s.entryMapper.findById(ENTRY_ID)).thenReturn(draft);
        BizException conflict = assertThrows(BizException.class,
                () -> s.service.publish(ENTRY_ID, new PublishKnowledgeRequest("taylor", 1)));
        assertEquals(ErrorCode.KNOWLEDGE_CONFLICT, conflict.errorCode());

        draft.setFixSummary(" ");
        BizException blank = assertThrows(BizException.class,
                () -> s.service.publish(ENTRY_ID, new PublishKnowledgeRequest("taylor", 2)));
        assertEquals(ErrorCode.INVALID_PARAMETER, blank.errorCode());
        verify(s.entryMapper, never()).publish(any(), anyInt());
    }

    @Test
    void publishRejectsUnmaskedSecretLeftInStoredRow() {
        KnowledgeEntry entry = entry(ENTRY_ID, "DRAFT", 0);
        entry.setSourceTicketId(TICKET_ID);
        entry.setRootCause("残留 token=ghp_ABCDEFGHIJKLMNOPQRSTUVWX12 未脱敏");
        when(s.entryMapper.findById(ENTRY_ID)).thenReturn(entry);

        BizException ex = assertThrows(BizException.class,
                () -> s.service.publish(ENTRY_ID, new PublishKnowledgeRequest("taylor", 0)));

        assertEquals(ErrorCode.INVALID_PARAMETER, ex.errorCode());
        assertTrue(ex.getMessage().contains("发布前脱敏校验未通过"));
        verify(s.entryMapper, never()).publish(any(), anyInt());
        verify(s.auditService, never()).record(anyLong(), anyString(), anyLong(), anyString(), any(), any(),
                anyString(), anyString(), anyMap());
    }

    @Test
    void publishLockLossReturnsConflict() {
        KnowledgeEntry entry = entry(ENTRY_ID, "DRAFT", 0);
        entry.setSourceTicketId(TICKET_ID);
        KnowledgeEntry latest = entry(ENTRY_ID, "DRAFT", 1);
        when(s.entryMapper.findById(ENTRY_ID)).thenReturn(entry, latest);
        when(s.entryMapper.publish(any(), eq(0))).thenReturn(0);

        BizException ex = assertThrows(BizException.class,
                () -> s.service.publish(ENTRY_ID, new PublishKnowledgeRequest("taylor", 0)));
        assertEquals(ErrorCode.KNOWLEDGE_CONFLICT, ex.errorCode());
    }

    private void stubFullSourceData(String reportStatus, String verdict, String compareStatus) {
        when(s.investigationMapper.findLatestByTicketId(TICKET_ID)).thenReturn(relation(50L));
        when(s.taskMapper.findById(50L)).thenReturn(task(50L));
        when(s.investigationMapper.findLatestConcludedReportJson(TICKET_ID)).thenReturn(
                "{\"problemRestatement\":\"支付回调重复通知导致重复入账\","
                        + "\"rootCauseHypotheses\":[{\"hypothesis\":\"PayCallbackService 缺少幂等校验\","
                        + "\"confidence\":\"HIGH\"}]}");
        when(s.deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(delivery());
        when(s.patchMapper.findById(10L)).thenReturn(patch());
        when(s.validationMapper.findById(16L)).thenReturn(validation());
        when(s.testQualityMapper.findByValidationId(16L)).thenReturn(tq(reportStatus, verdict, compareStatus));
        when(s.reviewMapper.findById(9L)).thenReturn(review());
        when(s.commentMapper.findByTicketId(TICKET_ID)).thenReturn(List.of(
                comment(1L, "COMMENT", "普通评论"),
                comment(3L, "ROOT_CAUSE_CONFIRM", "确认缺少幂等校验")));
    }

    private static BugTicket resolvedTicket() {
        BugTicket t = new BugTicket();
        t.setId(TICKET_ID);
        t.setTicketNo("BUG-20261226-0002");
        t.setTitle("支付回调重复通知导致重复入账（Phase 11 演示）");
        t.setDescription("重复通知同一 notifyId 时账户重复入账");
        t.setStatus("RESOLVED");
        t.setRepositoryId(13L);
        t.setErrorFingerprint(FP);
        return t;
    }

    private static TicketInvestigation relation(Long taskId) {
        TicketInvestigation r = new TicketInvestigation();
        r.setTicketId(TICKET_ID);
        r.setInvestigationTaskId(taskId);
        r.setRelationType("INITIAL");
        return r;
    }

    private static InvestigationTask task(Long id) {
        InvestigationTask task = new InvestigationTask();
        task.setId(id);
        task.setModelName("glm-4-flash");
        task.setStatus("CONCLUDED");
        return task;
    }

    private static TicketPatchDelivery delivery() {
        TicketPatchDelivery d = new TicketPatchDelivery();
        d.setId(8L);
        d.setTicketId(TICKET_ID);
        d.setReviewId(9L);
        d.setPatchSuggestionId(10L);
        d.setPatchVersion(3);
        d.setPatchValidationId(16L);
        d.setFilename("repopilot-ticket-4-patch-v3.patch");
        d.setDeliveredAt(LocalDateTime.of(2026, 12, 26, 21, 0, 0));
        return d;
    }

    private static PatchSuggestion patch() {
        PatchSuggestion p = new PatchSuggestion();
        p.setId(10L);
        p.setVersion(3);
        p.setStatus("READY");
        p.setModelName("manual-knowledge-demo-fix");
        p.setEditsJson("{\"edits\":[{\"rationale\":\"记录已处理的 notifyId 实现幂等\"}]}");
        return p;
    }

    private static PatchValidation validation() {
        PatchValidation v = new PatchValidation();
        v.setId(16L);
        v.setStatus("PASSED");
        v.setExitCode(0);
        return v;
    }

    private static TicketPatchReview review() {
        TicketPatchReview r = new TicketPatchReview();
        r.setId(9L);
        r.setDecision("APPROVED");
        return r;
    }

    private static TestQualitySummary tq(String reportStatus, String verdict, String compareStatus) {
        TestQualitySummary tq = new TestQualitySummary();
        tq.setId(3L);
        tq.setPatchValidationId(16L);
        tq.setReportStatus(reportStatus);
        tq.setTestVerdict(verdict);
        tq.setCompareStatus(compareStatus);
        tq.setTotalCount(4);
        tq.setPassedCount(3);
        tq.setFailedCount(0);
        tq.setErrorCount(0);
        tq.setSkippedCount(1);
        tq.setBaselineValidationId(15L);
        tq.setNewFailureCount(0);
        tq.setFixedFailureCount(2);
        tq.setUnchangedFailureCount(0);
        return tq;
    }

    private static TicketComment comment(Long id, String type, String content) {
        TicketComment c = new TicketComment();
        c.setId(id);
        c.setTicketId(TICKET_ID);
        c.setAuthor("taylor");
        c.setCommentType(type);
        c.setContent(content);
        return c;
    }

    private static KnowledgeEntry entry(Long id, String status, int lock) {
        KnowledgeEntry e = new KnowledgeEntry();
        e.setId(id);
        e.setSourceTicketId(TICKET_ID);
        e.setSourceTaskId(50L);
        e.setRepositoryId(13L);
        e.setErrorFingerprint(FP);
        e.setTitle("标题");
        e.setRootCause("根因");
        e.setFixSummary("修复摘要");
        e.setVerificationSummary("验证结论");
        e.setStatus(status);
        e.setRedactionApplied(false);
        e.setLockVersion(lock);
        e.setCreatedAt(LocalDateTime.of(2026, 12, 26, 21, 0, 0));
        e.setUpdatedAt(LocalDateTime.of(2026, 12, 26, 21, 0, 0));
        return e;
    }

    private static KnowledgeRef ref(Long knowledgeId, String type, Long refId, int sort) {
        KnowledgeRef r = new KnowledgeRef();
        r.setId((long) (100 + sort));
        r.setKnowledgeId(knowledgeId);
        r.setRefType(type);
        r.setRefId(refId);
        r.setRefLabel(type + " #" + refId);
        r.setSortOrder(sort);
        return r;
    }
}
