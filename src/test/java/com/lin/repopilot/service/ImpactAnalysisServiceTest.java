package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.CodeSymbolMapper;
import com.lin.repopilot.mapper.ImpactAnalysisMapper;
import com.lin.repopilot.mapper.ImpactItemMapper;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.ImpactAnalysisView;
import com.lin.repopilot.model.dto.ImpactItemView;
import com.lin.repopilot.model.dto.ImpactOperatorRequest;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.ImpactAnalysis;
import com.lin.repopilot.model.entity.ImpactItem;
import com.lin.repopilot.model.entity.IndexJob;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

class ImpactAnalysisServiceTest {

    private static final long TICKET_ID = 1L;
    private static final long REPO_ID = 13L;
    private static final long SNAPSHOT_ID = 11L;
    private static final long JOB_ID = 12L;
    private static final long ANALYSIS_ID = 500L;

    private ImpactAnalysisMapper analysisMapper;
    private ImpactItemMapper itemMapper;
    private SnapshotMapper snapshotMapper;
    private IndexJobMapper indexJobMapper;
    private ImpactStaticAnalyzer staticAnalyzer;
    private TicketService ticketService;
    private TicketAuditService auditService;
    private PlatformTransactionManager txManager;
    private ImpactAnalysisService service;

    private BugTicket ticket;
    private final AtomicReference<ImpactAnalysis> savedAnalysis = new AtomicReference<>();
    private final List<ImpactItem> items = new ArrayList<>();

    @BeforeEach
    void setUp() {
        analysisMapper = mock(ImpactAnalysisMapper.class);
        itemMapper = mock(ImpactItemMapper.class);
        snapshotMapper = mock(SnapshotMapper.class);
        indexJobMapper = mock(IndexJobMapper.class);
        staticAnalyzer = mock(ImpactStaticAnalyzer.class);
        ticketService = mock(TicketService.class);
        auditService = mock(TicketAuditService.class);
        txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        AppProperties properties = new AppProperties();
        TicketTextProcessor textProcessor = new TicketTextProcessor(new SecretScanner(properties), properties);
        BusinessContextSupport support = new BusinessContextSupport(textProcessor, snapshotMapper,
                indexJobMapper, mock(CodeSymbolMapper.class));
        service = new ImpactAnalysisService(analysisMapper, itemMapper, snapshotMapper, indexJobMapper,
                staticAnalyzer, ticketService, auditService, support, new TicketMutationLock(), txManager);

        ticket = new BugTicket();
        ticket.setId(TICKET_ID);
        ticket.setRepositoryId(REPO_ID);
        ticket.setSnapshotId(SNAPSHOT_ID);
        ticket.setStatus("FIXING");
        ticket.setLockVersion(3);
        when(ticketService.requireActive(TICKET_ID)).thenReturn(ticket);

        RepositorySnapshot snapshot = new RepositorySnapshot();
        snapshot.setId(SNAPSHOT_ID);
        snapshot.setRepositoryId(REPO_ID);
        snapshot.setCommitSha("560cb84eb0c9367d9098e9f04d3a5ac3a2d9f51f");
        when(snapshotMapper.findById(SNAPSHOT_ID)).thenReturn(snapshot);
        IndexJob job = new IndexJob();
        job.setId(JOB_ID);
        job.setSnapshotId(SNAPSHOT_ID);
        job.setStatus("SUCCESS");
        when(indexJobMapper.findLatestSuccessBySnapshotId(SNAPSHOT_ID)).thenReturn(job);

        AtomicLong itemIds = new AtomicLong(700L);
        when(analysisMapper.insert(any(ImpactAnalysis.class))).thenAnswer(inv -> {
            ImpactAnalysis a = inv.getArgument(0);
            a.setId(ANALYSIS_ID);
            a.setCreatedAt(LocalDateTime.of(2026, 12, 24, 12, 0));
            a.setUpdatedAt(LocalDateTime.of(2026, 12, 24, 12, 0));
            savedAnalysis.set(a);
            return 1;
        });
        when(analysisMapper.findById(anyLong())).thenAnswer(inv -> {
            long id = inv.getArgument(0);
            ImpactAnalysis a = savedAnalysis.get();
            return a != null && a.getId() == id ? a : null;
        });
        when(analysisMapper.findLatestByTicketId(anyLong())).thenAnswer(inv -> savedAnalysis.get());
        when(itemMapper.batchInsert(anyList())).thenAnswer(inv -> {
            List<ImpactItem> list = inv.getArgument(0);
            for (ImpactItem item : list) {
                item.setId(itemIds.getAndIncrement());
                items.add(item);
            }
            return list.size();
        });
        when(itemMapper.findByAnalysisId(anyLong())).thenReturn(items);
        when(itemMapper.findByIdAndAnalysisId(anyLong(), anyLong())).thenAnswer(inv -> {
            long id = inv.getArgument(0);
            long analysisId = inv.getArgument(1);
            return items.stream().filter(i -> i.getId() == id && i.getAnalysisId() == analysisId)
                    .findFirst().orElse(null);
        });
        when(itemMapper.confirm(anyLong(), anyLong(), any(), any())).thenAnswer(inv -> {
            long id = inv.getArgument(0);
            for (ImpactItem item : items) {
                if (item.getId() == id && "LLM_INFERENCE".equals(item.getItemStatus())) {
                    item.setItemStatus("HUMAN_CONFIRMED");
                    item.setConfirmedBy(inv.getArgument(2));
                    item.setConfirmedAt(inv.getArgument(3));
                    return 1;
                }
            }
            return 0;
        });
    }

    @Test
    void generateStaticPersistsItemsAndWritesAudit() {
        when(staticAnalyzer.analyze(REPO_ID, TICKET_ID, JOB_ID)).thenReturn(List.of(
                new ImpactStaticAnalyzer.StaticDraft("MODULE", "支付回调", "工单关联业务模块：回调处理",
                        "src/main/java/PayCallbackService.java", 15, 19, JOB_ID, null, 3L, "支付回调", null, null),
                new ImpactStaticAnalyzer.StaticDraft("DOWNSTREAM", "com.mall.pay.PayAccountService.credit",
                        "com.mall.pay.PayCallbackService.handle → com.mall.pay.PayAccountService.credit（下游第 1 层）",
                        "src/main/java/PayCallbackService.java", 17, 17, JOB_ID, null, null, null, null, null)));

        ImpactAnalysisView view = service.generateStatic(TICKET_ID, new ImpactOperatorRequest("taylor"));

        assertEquals(ANALYSIS_ID, view.id());
        assertEquals(TICKET_ID, view.ticketId());
        assertEquals(REPO_ID, view.repositoryId());
        assertEquals(SNAPSHOT_ID, view.baseSnapshotId());
        assertEquals("560cb84eb0c9367d9098e9f04d3a5ac3a2d9f51f", view.baseSnapshotCommitSha());
        assertEquals(JOB_ID, view.baseIndexJobId());
        assertEquals("taylor", view.generatedBy());
        assertEquals("NOT_REQUESTED", view.inferenceStatus());
        assertEquals(2, view.staticCount());
        assertEquals(0, view.inferenceCount());
        assertEquals(0, view.confirmedCount());
        assertEquals(2, view.items().size());
        ImpactItemView first = view.items().get(0);
        assertEquals("STATIC_FACT", first.itemStatus());
        assertEquals("MODULE", first.category());
        assertEquals("支付回调", first.title());
        assertEquals(3L, first.relatedModuleId());
        assertEquals("支付回调", first.relatedModuleName());
        assertEquals(JOB_ID, first.evidenceIndexJobId());
        assertEquals("DOWNSTREAM", view.items().get(1).category());
        assertEquals(17, view.items().get(1).evidenceStartLine());

        verify(analysisMapper).refreshCounts(ANALYSIS_ID);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detailCaptor = ArgumentCaptor.forClass(Map.class);
        verify(auditService).record(eq(TICKET_ID), eq("IMPACT_ANALYSIS"), eq(ANALYSIS_ID),
                eq("IMPACT_ANALYSIS_GENERATED"), eq("FIXING"), eq("FIXING"), eq("HUMAN"), eq("taylor"),
                detailCaptor.capture());
        assertEquals(ANALYSIS_ID, detailCaptor.getValue().get("analysisId"));
        assertEquals(SNAPSHOT_ID, detailCaptor.getValue().get("baseSnapshotId"));
        assertEquals(JOB_ID, detailCaptor.getValue().get("baseIndexJobId"));
        assertEquals(2, detailCaptor.getValue().get("staticCount"));
        // Ticket state machine and optimistic lock version are untouched.
        assertEquals("FIXING", ticket.getStatus());
        assertEquals(3, ticket.getLockVersion());
    }

    @Test
    void generateStaticValidatesRequestBodyAndOperator() {
        BizException nullBody = assertThrows(BizException.class,
                () -> service.generateStatic(TICKET_ID, null));
        assertEquals(ErrorCode.INVALID_PARAMETER, nullBody.errorCode());
        BizException blankOperator = assertThrows(BizException.class,
                () -> service.generateStatic(TICKET_ID, new ImpactOperatorRequest("   ")));
        assertEquals(ErrorCode.INVALID_PARAMETER, blankOperator.errorCode());
        BizException longOperator = assertThrows(BizException.class,
                () -> service.generateStatic(TICKET_ID, new ImpactOperatorRequest("a".repeat(65))));
        assertEquals(ErrorCode.INVALID_PARAMETER, longOperator.errorCode());
        verify(staticAnalyzer, never()).analyze(anyLong(), anyLong(), anyLong());
    }

    @Test
    void generateStaticRequiresActiveTicketSnapshotAndSuccessIndex() {
        when(ticketService.requireActive(999L))
                .thenThrow(new BizException(ErrorCode.TICKET_NOT_FOUND, "工单不存在"));
        BizException noTicket = assertThrows(BizException.class,
                () -> service.generateStatic(999L, new ImpactOperatorRequest("taylor")));
        assertEquals(ErrorCode.TICKET_NOT_FOUND, noTicket.errorCode());

        ticket.setSnapshotId(null);
        BizException noSnapshot = assertThrows(BizException.class,
                () -> service.generateStatic(TICKET_ID, new ImpactOperatorRequest("taylor")));
        assertEquals(ErrorCode.TICKET_NOT_READY, noSnapshot.errorCode());

        ticket.setSnapshotId(SNAPSHOT_ID);
        when(snapshotMapper.findById(SNAPSHOT_ID)).thenReturn(null);
        BizException missingSnapshot = assertThrows(BizException.class,
                () -> service.generateStatic(TICKET_ID, new ImpactOperatorRequest("taylor")));
        assertEquals(ErrorCode.TICKET_NOT_READY, missingSnapshot.errorCode());

        RepositorySnapshot otherRepo = new RepositorySnapshot();
        otherRepo.setId(SNAPSHOT_ID);
        otherRepo.setRepositoryId(99L);
        when(snapshotMapper.findById(SNAPSHOT_ID)).thenReturn(otherRepo);
        BizException crossRepo = assertThrows(BizException.class,
                () -> service.generateStatic(TICKET_ID, new ImpactOperatorRequest("taylor")));
        assertEquals(ErrorCode.TICKET_NOT_READY, crossRepo.errorCode());

        RepositorySnapshot snapshot = new RepositorySnapshot();
        snapshot.setId(SNAPSHOT_ID);
        snapshot.setRepositoryId(REPO_ID);
        when(snapshotMapper.findById(SNAPSHOT_ID)).thenReturn(snapshot);
        when(indexJobMapper.findLatestSuccessBySnapshotId(SNAPSHOT_ID)).thenReturn(null);
        BizException noIndex = assertThrows(BizException.class,
                () -> service.generateStatic(TICKET_ID, new ImpactOperatorRequest("taylor")));
        assertEquals(ErrorCode.INDEX_NOT_READY, noIndex.errorCode());
        verify(staticAnalyzer, never()).analyze(anyLong(), anyLong(), anyLong());
        verify(analysisMapper, never()).insert(any());
        verify(auditService, never()).record(anyLong(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void getLatestAndByIdReturnViewsAnd404() {
        BizException notGenerated = assertThrows(BizException.class,
                () -> service.getLatestForTicket(TICKET_ID));
        assertEquals(ErrorCode.IMPACT_ANALYSIS_NOT_FOUND, notGenerated.errorCode());
        assertEquals("尚未生成影响分析", notGenerated.getMessage());

        when(ticketService.requireActive(888L))
                .thenThrow(new BizException(ErrorCode.TICKET_NOT_FOUND, "工单不存在"));
        BizException missingTicket = assertThrows(BizException.class,
                () -> service.getLatestForTicket(888L));
        assertEquals(ErrorCode.TICKET_NOT_FOUND, missingTicket.errorCode());

        BizException missingAnalysis = assertThrows(BizException.class,
                () -> service.getAnalysisView(123456L));
        assertEquals(ErrorCode.IMPACT_ANALYSIS_NOT_FOUND, missingAnalysis.errorCode());

        ImpactAnalysis analysis = analysis("NOT_REQUESTED");
        savedAnalysis.set(analysis);
        ImpactItem inference = item(801L, ANALYSIS_ID, "LLM_INFERENCE", "RISK", "潜在回归风险");
        ImpactItem confirmed = item(802L, ANALYSIS_ID, "HUMAN_CONFIRMED", "RISK", "已确认风险");
        confirmed.setConfirmedBy("alice");
        items.add(inference);
        items.add(confirmed);

        ImpactAnalysisView view = service.getLatestForTicket(TICKET_ID);
        assertEquals(ANALYSIS_ID, view.id());
        assertEquals(0, view.staticCount());
        assertEquals(2, view.inferenceCount());
        assertEquals(1, view.confirmedCount());
        assertEquals("alice", view.items().get(1).confirmedBy());
    }

    @Test
    void confirmInferenceMarksConfirmedWritesAuditAndKeepsTicketUnchanged() {
        seedAnalysisWithInference("LLM_INFERENCE");
        ImpactItem inference = items.get(1);

        ImpactAnalysisView view = service.confirmInferenceItem(ANALYSIS_ID, inference.getId(),
                new ImpactOperatorRequest("alice"));

        assertEquals(1, view.confirmedCount());
        assertEquals(1, view.inferenceCount());
        assertEquals(1, view.staticCount());
        ImpactItemView confirmedView = view.items().get(1);
        assertEquals("HUMAN_CONFIRMED", confirmedView.itemStatus());
        assertEquals("alice", confirmedView.confirmedBy());
        assertNotNull(confirmedView.confirmedAt());
        assertEquals("FIXING", ticket.getStatus());
        assertEquals(3, ticket.getLockVersion());
        verify(analysisMapper, times(2)).refreshCounts(ANALYSIS_ID);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detailCaptor = ArgumentCaptor.forClass(Map.class);
        verify(auditService).record(eq(TICKET_ID), eq("IMPACT_ITEM"), eq(inference.getId()),
                eq("IMPACT_INFERENCE_CONFIRMED"), eq("FIXING"), eq("FIXING"), eq("HUMAN"), eq("alice"),
                detailCaptor.capture());
        assertEquals(ANALYSIS_ID, detailCaptor.getValue().get("analysisId"));
        assertEquals(inference.getId(), detailCaptor.getValue().get("itemId"));
        assertEquals("RISK", detailCaptor.getValue().get("category"));
        assertEquals("潜在回归风险", detailCaptor.getValue().get("title"));
    }

    @Test
    void confirmIsIdempotentForAlreadyConfirmedItem() {
        seedAnalysisWithInference("LLM_INFERENCE");
        ImpactItem inference = items.get(1);
        service.confirmInferenceItem(ANALYSIS_ID, inference.getId(), new ImpactOperatorRequest("alice"));

        ImpactAnalysisView second = service.confirmInferenceItem(ANALYSIS_ID, inference.getId(),
                new ImpactOperatorRequest("bob"));

        assertEquals(1, second.confirmedCount());
        assertEquals("alice", second.items().get(1).confirmedBy());
        verify(itemMapper, times(1)).confirm(eq(inference.getId()), eq(ANALYSIS_ID), any(), any());
        verify(auditService, times(1)).record(eq(TICKET_ID), eq("IMPACT_ITEM"), eq(inference.getId()),
                eq("IMPACT_INFERENCE_CONFIRMED"), any(), any(), any(), any(), any());
    }

    @Test
    void confirmRejectsStaticFactMissingItemMissingAnalysisAndMissingTicket() {
        seedAnalysisWithInference("LLM_INFERENCE");
        ImpactItem staticItem = items.get(0);
        ImpactItem inference = items.get(1);

        BizException staticFact = assertThrows(BizException.class,
                () -> service.confirmInferenceItem(ANALYSIS_ID, staticItem.getId(),
                        new ImpactOperatorRequest("alice")));
        assertEquals(ErrorCode.IMPACT_ITEM_NOT_CONFIRMABLE, staticFact.errorCode());

        BizException missingItem = assertThrows(BizException.class,
                () -> service.confirmInferenceItem(ANALYSIS_ID, 999999L, new ImpactOperatorRequest("alice")));
        assertEquals(ErrorCode.IMPACT_ITEM_NOT_FOUND, missingItem.errorCode());

        BizException missingAnalysis = assertThrows(BizException.class,
                () -> service.confirmInferenceItem(123456L, inference.getId(),
                        new ImpactOperatorRequest("alice")));
        assertEquals(ErrorCode.IMPACT_ANALYSIS_NOT_FOUND, missingAnalysis.errorCode());

        BizException missingOperator = assertThrows(BizException.class,
                () -> service.confirmInferenceItem(ANALYSIS_ID, inference.getId(),
                        new ImpactOperatorRequest(" ")));
        assertEquals(ErrorCode.INVALID_PARAMETER, missingOperator.errorCode());

        BizException nullBody = assertThrows(BizException.class,
                () -> service.confirmInferenceItem(ANALYSIS_ID, inference.getId(), null));
        assertEquals(ErrorCode.INVALID_PARAMETER, nullBody.errorCode());

        when(ticketService.requireActive(TICKET_ID))
                .thenThrow(new BizException(ErrorCode.TICKET_NOT_FOUND, "工单不存在"));
        BizException deletedTicket = assertThrows(BizException.class,
                () -> service.confirmInferenceItem(ANALYSIS_ID, inference.getId(),
                        new ImpactOperatorRequest("alice")));
        assertEquals(ErrorCode.TICKET_NOT_FOUND, deletedTicket.errorCode());

        verify(itemMapper, never()).confirm(anyLong(), anyLong(), any(), any());
        verify(auditService, never()).record(anyLong(), any(), any(), eq("IMPACT_INFERENCE_CONFIRMED"),
                any(), any(), any(), any(), any());
    }

    @Test
    void confirmTreatsConcurrentConfirmationAsIdempotentWithoutDuplicateAudit() {
        seedAnalysisWithInference("LLM_INFERENCE");
        ImpactItem inference = items.get(1);
        // Simulate another instance flipping the row between our read and conditional UPDATE.
        when(itemMapper.confirm(eq(inference.getId()), eq(ANALYSIS_ID), any(), any())).thenAnswer(inv -> {
            inference.setItemStatus("HUMAN_CONFIRMED");
            inference.setConfirmedBy("other-instance");
            inference.setConfirmedAt(LocalDateTime.of(2026, 12, 24, 12, 5));
            return 0;
        });

        ImpactAnalysisView view = service.confirmInferenceItem(ANALYSIS_ID, inference.getId(),
                new ImpactOperatorRequest("alice"));

        assertEquals(1, view.confirmedCount());
        assertEquals("other-instance", view.items().get(1).confirmedBy());
        verify(auditService, never()).record(eq(TICKET_ID), eq("IMPACT_ITEM"), any(), eq("IMPACT_INFERENCE_CONFIRMED"),
                any(), any(), any(), any(), any());
        assertEquals(3, ticket.getLockVersion());
    }

    @Test
    void confirmRejectsDeletedTicketEvenForAlreadyConfirmedItem() {
        seedAnalysisWithInference("LLM_INFERENCE");
        ImpactItem inference = items.get(1);
        service.confirmInferenceItem(ANALYSIS_ID, inference.getId(), new ImpactOperatorRequest("alice"));
        when(ticketService.requireActive(TICKET_ID))
                .thenThrow(new BizException(ErrorCode.TICKET_NOT_FOUND, "工单不存在"));

        BizException deleted = assertThrows(BizException.class,
                () -> service.confirmInferenceItem(ANALYSIS_ID, inference.getId(),
                        new ImpactOperatorRequest("bob")));
        assertEquals(ErrorCode.TICKET_NOT_FOUND, deleted.errorCode());
        BizException deletedStatic = assertThrows(BizException.class,
                () -> service.confirmInferenceItem(ANALYSIS_ID, items.get(0).getId(),
                        new ImpactOperatorRequest("bob")));
        assertEquals(ErrorCode.TICKET_NOT_FOUND, deletedStatic.errorCode());
    }

    @Test
    void generateStaticReadsBaselineInReadOnlyTransactionBeforeWrite() {
        when(staticAnalyzer.analyze(REPO_ID, TICKET_ID, JOB_ID)).thenReturn(List.of(
                new ImpactStaticAnalyzer.StaticDraft("MODULE", "支付回调", "工单关联业务模块：回调处理",
                        "src/main/java/PayCallbackService.java", 15, 19, JOB_ID, null, 3L, "支付回调", null, null)));

        service.generateStatic(TICKET_ID, new ImpactOperatorRequest("taylor"));

        ArgumentCaptor<org.springframework.transaction.TransactionDefinition> captor =
                ArgumentCaptor.forClass(org.springframework.transaction.TransactionDefinition.class);
        verify(txManager, times(2)).getTransaction(captor.capture());
        assertTrue(captor.getAllValues().get(0).isReadOnly(), "static analysis must run in a read-only transaction");
        assertFalse(captor.getAllValues().get(1).isReadOnly(), "persistence must run in a read-write transaction");
    }

    private void seedAnalysisWithInference(String inferenceStatus) {
        when(staticAnalyzer.analyze(REPO_ID, TICKET_ID, JOB_ID)).thenReturn(List.of(
                new ImpactStaticAnalyzer.StaticDraft("MODULE", "支付回调", "工单关联业务模块：回调处理",
                        "src/main/java/PayCallbackService.java", 15, 19, JOB_ID, null, 3L, "支付回调", null, null)));
        service.generateStatic(TICKET_ID, new ImpactOperatorRequest("taylor"));
        savedAnalysis.get().setInferenceStatus(inferenceStatus);
        items.add(item(801L, ANALYSIS_ID, "LLM_INFERENCE", "RISK", "潜在回归风险"));
        assertTrue(items.size() == 2);
    }

    private static ImpactAnalysis analysis(String status) {
        ImpactAnalysis analysis = new ImpactAnalysis();
        analysis.setId(ANALYSIS_ID);
        analysis.setTicketId(TICKET_ID);
        analysis.setRepositoryId(REPO_ID);
        analysis.setBaseSnapshotId(SNAPSHOT_ID);
        analysis.setBaseIndexJobId(JOB_ID);
        analysis.setGeneratedBy("taylor");
        analysis.setInferenceStatus(status);
        analysis.setCreatedAt(LocalDateTime.of(2026, 12, 24, 12, 0));
        analysis.setUpdatedAt(LocalDateTime.of(2026, 12, 24, 12, 0));
        return analysis;
    }

    private static ImpactItem item(long id, long analysisId, String status, String category, String title) {
        ImpactItem item = new ImpactItem();
        item.setId(id);
        item.setAnalysisId(analysisId);
        item.setItemStatus(status);
        item.setCategory(category);
        item.setTitle(title);
        item.setDetail("说明");
        return item;
    }
}
