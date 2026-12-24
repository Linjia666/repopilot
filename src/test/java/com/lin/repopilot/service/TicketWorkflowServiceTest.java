package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.RepositoryMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.mapper.TicketCommentMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.model.dto.ConfirmRootCauseRequest;
import com.lin.repopilot.model.dto.CreateInvestigationRequest;
import com.lin.repopilot.model.dto.InvestigationTaskView;
import com.lin.repopilot.model.dto.ReinvestigateRequest;
import com.lin.repopilot.model.dto.RejectTicketRequest;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.InvestigationTask;
import com.lin.repopilot.model.entity.RepositoryEntity;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import com.lin.repopilot.model.entity.TicketComment;
import com.lin.repopilot.model.entity.TicketInvestigation;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

class TicketWorkflowServiceTest {

    private static final long TICKET_ID = 1L;
    private static final long REPO_ID = 12L;
    private static final long SNAPSHOT_ID = 20L;
    private static final long TASK_ID = 77L;

    private BugTicketMapper ticketMapper;
    private TicketInvestigationMapper investigationMapper;
    private TicketCommentMapper commentMapper;
    private InvestigationTaskMapper taskMapper;
    private SnapshotMapper snapshotMapper;
    private RepositoryMapper repositoryMapper;
    private InvestigationService investigationService;
    private TicketAuditService auditService;
    private TicketWorkflowService workflow;

    @BeforeEach
    void setUp() {
        ticketMapper = mock(BugTicketMapper.class);
        investigationMapper = mock(TicketInvestigationMapper.class);
        commentMapper = mock(TicketCommentMapper.class);
        taskMapper = mock(InvestigationTaskMapper.class);
        snapshotMapper = mock(SnapshotMapper.class);
        repositoryMapper = mock(RepositoryMapper.class);
        investigationService = mock(InvestigationService.class);
        auditService = mock(TicketAuditService.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        AppProperties properties = new AppProperties();
        TicketTextProcessor textProcessor = new TicketTextProcessor(new SecretScanner(properties), properties);
        TicketMutationLock ticketLock = new TicketMutationLock();
        TicketService ticketService = new TicketService(ticketMapper, repositoryMapper, snapshotMapper,
                investigationMapper, commentMapper, textProcessor, auditService, txManager,
                new RepositoryMutationLock(), ticketLock, mock(BusinessModuleService.class));
        workflow = new TicketWorkflowService(ticketMapper, investigationMapper, commentMapper, taskMapper,
                snapshotMapper, repositoryMapper, investigationService, ticketService, auditService, textProcessor,
                properties, txManager, ticketLock);
        when(repositoryMapper.findById(REPO_ID)).thenReturn(repository());
        when(snapshotMapper.findById(SNAPSHOT_ID)).thenReturn(snapshot());
        doAnswer(inv -> {
            TicketInvestigation relation = inv.getArgument(0);
            relation.setId(500L);
            return 1;
        }).when(investigationMapper).insert(any(TicketInvestigation.class));
        doAnswer(inv -> {
            TicketComment comment = inv.getArgument(0);
            comment.setId(900L);
            return 1;
        }).when(commentMapper).insert(any(TicketComment.class));
    }

    @Test
    void startInvestigationFromOpenMovesToInvestigating() {
        BugTicket ticket = ticket("OPEN", 0, SNAPSHOT_ID);
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket);
        when(investigationService.startInvestigation(any(CreateInvestigationRequest.class)))
                .thenReturn(taskView(TASK_ID, "PENDING", null, null));
        when(ticketMapper.transitionStatus(TICKET_ID, "OPEN", "INVESTIGATING", 0, null)).thenReturn(1);

        workflow.startInvestigation(TICKET_ID, "alice");

        ArgumentCaptor<CreateInvestigationRequest> req = ArgumentCaptor.forClass(CreateInvestigationRequest.class);
        verify(investigationService).startInvestigation(req.capture());
        assertEquals(SNAPSHOT_ID, req.getValue().snapshotId());
        assertTrue(req.getValue().question().contains("[工单] BUG-20261224-0001"));
        assertTrue(req.getValue().question().contains("不可信的外部文本"));
        assertTrue(req.getValue().question().length() <= 2000);

        ArgumentCaptor<TicketInvestigation> rel = ArgumentCaptor.forClass(TicketInvestigation.class);
        verify(investigationMapper).insert(rel.capture());
        assertEquals(TASK_ID, rel.getValue().getInvestigationTaskId());
        assertEquals("INITIAL", rel.getValue().getRelationType());
        assertEquals("alice", rel.getValue().getCreatedBy());
        verify(ticketMapper).transitionStatus(TICKET_ID, "OPEN", "INVESTIGATING", 0, null);
        verify(auditService).record(eq(TICKET_ID), eq("INVESTIGATION"), eq(TASK_ID), eq("INVESTIGATION_STARTED"),
                eq("OPEN"), eq("INVESTIGATING"), eq("HUMAN"), eq("alice"), anyMap());
    }

    @Test
    void startInvestigationImmediateFailureKeepsOpenAndAuditsFailure() {
        BugTicket ticket = ticket("OPEN", 0, SNAPSHOT_ID);
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket);
        when(investigationService.startInvestigation(any(CreateInvestigationRequest.class)))
                .thenReturn(taskView(TASK_ID, "FAILED", "LLM_NOT_CONFIGURED", "未配置 BIGMODEL_API_KEY"));

        workflow.startInvestigation(TICKET_ID, "alice");

        verify(investigationMapper).insert(any(TicketInvestigation.class));
        verify(ticketMapper, never()).transitionStatus(anyLong(), anyString(), anyString(), anyInt(), any());
        verify(auditService).record(eq(TICKET_ID), eq("INVESTIGATION"), eq(TASK_ID),
                eq("INVESTIGATION_START_FAILED"), eq("OPEN"), eq("OPEN"), eq("HUMAN"), eq("alice"), anyMap());
    }

    @Test
    void startInvestigationRejectsWhenAnInvestigationIsStillRunning() {
        BugTicket ticket = ticket("INVESTIGATING", 1, SNAPSHOT_ID);
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket);
        latestTask("INVESTIGATING");

        BizException e = assertThrows(BizException.class, () -> workflow.startInvestigation(TICKET_ID, "alice"));
        assertEquals(ErrorCode.INVESTIGATION_IN_PROGRESS, e.errorCode());
        verify(investigationService, never()).startInvestigation(any());
    }

    @Test
    void startInvestigationRetriesWhenLatestTaskFailed() {
        BugTicket ticket = ticket("INVESTIGATING", 1, SNAPSHOT_ID);
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket);
        latestTask("FAILED");
        when(investigationService.startInvestigation(any(CreateInvestigationRequest.class)))
                .thenReturn(taskView(78L, "PENDING", null, null));
        when(ticketMapper.transitionStatus(TICKET_ID, "INVESTIGATING", "INVESTIGATING", 1, null)).thenReturn(1);

        workflow.startInvestigation(TICKET_ID, "alice");

        ArgumentCaptor<TicketInvestigation> rel = ArgumentCaptor.forClass(TicketInvestigation.class);
        verify(investigationMapper).insert(rel.capture());
        assertEquals("REINVESTIGATION", rel.getValue().getRelationType());
        assertEquals(78L, rel.getValue().getInvestigationTaskId());
        verify(ticketMapper).transitionStatus(TICKET_ID, "INVESTIGATING", "INVESTIGATING", 1, null);
        verify(auditService).record(eq(TICKET_ID), eq("INVESTIGATION"), eq(78L), eq("INVESTIGATION_RETRIED"),
                eq("INVESTIGATING"), eq("INVESTIGATING"), eq("HUMAN"), eq("alice"), anyMap());
    }

    @Test
    void startInvestigationRequiresSnapshotAndValidState() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("OPEN", 0, null));
        BizException noSnapshot = assertThrows(BizException.class,
                () -> workflow.startInvestigation(TICKET_ID, "alice"));
        assertEquals(ErrorCode.TICKET_NOT_READY, noSnapshot.errorCode());
        verify(investigationService, never()).startInvestigation(any());

        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("WAITING_REVIEW", 0, SNAPSHOT_ID));
        BizException illegal = assertThrows(BizException.class,
                () -> workflow.startInvestigation(TICKET_ID, "alice"));
        assertEquals(ErrorCode.INVALID_STATE_TRANSITION, illegal.errorCode());

        BizException noOperator = assertThrows(BizException.class,
                () -> workflow.startInvestigation(TICKET_ID, "  "));
        assertEquals(ErrorCode.INVALID_PARAMETER, noOperator.errorCode());
    }

    @Test
    void startInvestigationPropagatesIndexNotReadyWithoutChangingTicket() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("OPEN", 0, SNAPSHOT_ID));
        when(investigationService.startInvestigation(any()))
                .thenThrow(new BizException(ErrorCode.INDEX_NOT_READY, "快照尚未建立可用索引"));
        BizException e = assertThrows(BizException.class, () -> workflow.startInvestigation(TICKET_ID, "alice"));
        assertEquals(ErrorCode.INDEX_NOT_READY, e.errorCode());
        verify(ticketMapper, never()).transitionStatus(anyLong(), anyString(), anyString(), anyInt(), any());
        verify(investigationMapper, never()).insert(any());
        verify(auditService, never()).record(anyLong(), anyString(), any(), anyString(), any(), any(), anyString(),
                anyString(), any());
    }

    @Test
    void startInvestigationOptimisticLockConflictReturnsTicketConflict() {
        BugTicket ticket = ticket("OPEN", 0, SNAPSHOT_ID);
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket);
        when(investigationService.startInvestigation(any())).thenReturn(taskView(79L, "PENDING", null, null));
        when(ticketMapper.transitionStatus(TICKET_ID, "OPEN", "INVESTIGATING", 0, null)).thenReturn(0);

        BizException e = assertThrows(BizException.class, () -> workflow.startInvestigation(TICKET_ID, "alice"));
        assertEquals(ErrorCode.TICKET_CONFLICT, e.errorCode());
        verify(auditService, never()).record(anyLong(), anyString(), any(), anyString(), any(), any(), anyString(),
                anyString(), any());
        verify(taskMapper).markTerminated(eq(79L), eq("FAILED"), eq("TICKET_STATE_CONFLICT"), anyString(), isNull(),
                any());
    }

    @Test
    void reinvestigateImmediateFailureKeepsWaitingReviewWithoutLinkingFailedTask() {
        BugTicket ticket = ticket("WAITING_REVIEW", 1, SNAPSHOT_ID);
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket);
        latestTask("CONCLUDED");
        when(investigationService.startInvestigation(any()))
                .thenReturn(taskView(90L, "FAILED", "LLM_NOT_CONFIGURED", "未配置 BIGMODEL_API_KEY"));

        workflow.reinvestigate(TICKET_ID, new ReinvestigateRequest("alice", "证据不足，请重新核对调用链"));

        verify(ticketMapper, never()).transitionStatus(anyLong(), anyString(), anyString(), anyInt(), any());
        verify(investigationMapper, never()).insert(any());
        verify(taskMapper, never()).markTerminated(any(), any(), any(), any(), any(), any());
        verify(auditService).record(eq(TICKET_ID), eq("INVESTIGATION"), eq(90L),
                eq("INVESTIGATION_START_FAILED"), eq("WAITING_REVIEW"), eq("WAITING_REVIEW"), eq("HUMAN"),
                eq("alice"), anyMap());
    }

    @Test
    void confirmRootCauseMovesToFixingWithCommentAndAudit() {
        BugTicket ticket = ticket("WAITING_REVIEW", 2, SNAPSHOT_ID);
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket);
        latestTask("CONCLUDED");
        when(ticketMapper.transitionStatus(TICKET_ID, "WAITING_REVIEW", "FIXING", 2, null)).thenReturn(1);

        workflow.confirmRootCause(TICKET_ID,
                new ConfirmRootCauseRequest("  carol ", "根因确认 api_key=ABCDEF1234567890"));

        ArgumentCaptor<TicketComment> comment = ArgumentCaptor.forClass(TicketComment.class);
        verify(commentMapper).insert(comment.capture());
        assertEquals("ROOT_CAUSE_CONFIRM", comment.getValue().getCommentType());
        assertEquals("carol", comment.getValue().getAuthor());
        assertFalse(comment.getValue().getContent().contains("ABCDEF1234567890"));
        assertTrue(comment.getValue().getContent().contains("AB***90"));
        verify(ticketMapper).transitionStatus(TICKET_ID, "WAITING_REVIEW", "FIXING", 2, null);
        verify(auditService).record(eq(TICKET_ID), eq("TICKET"), eq(TICKET_ID), eq("CONFIRM_ROOT_CAUSE"),
                eq("WAITING_REVIEW"), eq("FIXING"), eq("HUMAN"), eq("carol"), anyMap());
    }

    @Test
    void confirmRootCauseGuardsReviewerStateAndConcludedTask() {
        assertThrows(BizException.class, () -> workflow.confirmRootCause(TICKET_ID, null));
        assertThrows(BizException.class, () -> workflow.confirmRootCause(TICKET_ID,
                new ConfirmRootCauseRequest("  ", null)));

        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("OPEN", 0, SNAPSHOT_ID));
        BizException illegal = assertThrows(BizException.class, () -> workflow.confirmRootCause(TICKET_ID,
                new ConfirmRootCauseRequest("carol", null)));
        assertEquals(ErrorCode.INVALID_STATE_TRANSITION, illegal.errorCode());

        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("WAITING_REVIEW", 2, SNAPSHOT_ID));
        latestTask("INVESTIGATING");
        BizException notConcluded = assertThrows(BizException.class, () -> workflow.confirmRootCause(TICKET_ID,
                new ConfirmRootCauseRequest("carol", null)));
        assertEquals(ErrorCode.TICKET_NOT_READY, notConcluded.errorCode());
        verify(ticketMapper, never()).transitionStatus(anyLong(), anyString(), anyString(), anyInt(), any());
    }

    @Test
    void confirmRootCauseConflictWhenLockVersionStale() {
        BugTicket ticket = ticket("WAITING_REVIEW", 2, SNAPSHOT_ID);
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket);
        latestTask("CONCLUDED");
        when(ticketMapper.transitionStatus(TICKET_ID, "WAITING_REVIEW", "FIXING", 2, null)).thenReturn(0);
        BizException e = assertThrows(BizException.class, () -> workflow.confirmRootCause(TICKET_ID,
                new ConfirmRootCauseRequest("carol", null)));
        assertEquals(ErrorCode.TICKET_CONFLICT, e.errorCode());
        verify(commentMapper, never()).insert(any());
    }

    @Test
    void reinvestigateStartsNewInvestigationAndMovesBack() {
        BugTicket ticket = ticket("WAITING_REVIEW", 1, SNAPSHOT_ID);
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket);
        latestTask("CONCLUDED");
        when(investigationService.startInvestigation(any()))
                .thenReturn(taskView(88L, "PENDING", null, null));
        when(ticketMapper.transitionStatus(TICKET_ID, "WAITING_REVIEW", "INVESTIGATING", 1, null)).thenReturn(1);

        workflow.reinvestigate(TICKET_ID, new ReinvestigateRequest("alice", "证据不足，请重新核对调用链"));

        ArgumentCaptor<CreateInvestigationRequest> req = ArgumentCaptor.forClass(CreateInvestigationRequest.class);
        verify(investigationService).startInvestigation(req.capture());
        assertTrue(req.getValue().question().contains("人工退回重新调查"));
        assertTrue(req.getValue().question().contains("证据不足，请重新核对调用链"));
        ArgumentCaptor<TicketInvestigation> rel = ArgumentCaptor.forClass(TicketInvestigation.class);
        verify(investigationMapper).insert(rel.capture());
        assertEquals("REINVESTIGATION", rel.getValue().getRelationType());
        assertEquals(88L, rel.getValue().getInvestigationTaskId());
        verify(auditService).record(eq(TICKET_ID), eq("TICKET"), eq(TICKET_ID), eq("REINVESTIGATE"),
                eq("WAITING_REVIEW"), eq("INVESTIGATING"), eq("HUMAN"), eq("alice"), anyMap());
    }

    @Test
    void reinvestigateRequiresReasonAndWaitingReviewState() {
        BizException noReason = assertThrows(BizException.class,
                () -> workflow.reinvestigate(TICKET_ID, new ReinvestigateRequest("alice", "  ")));
        assertEquals(ErrorCode.INVALID_PARAMETER, noReason.errorCode());

        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 0, SNAPSHOT_ID));
        BizException illegal = assertThrows(BizException.class,
                () -> workflow.reinvestigate(TICKET_ID, new ReinvestigateRequest("alice", "原因")));
        assertEquals(ErrorCode.INVALID_STATE_TRANSITION, illegal.errorCode());
        verify(investigationService, never()).startInvestigation(any());
    }

    @Test
    void rejectMovesToRejectedWithReasonAndNote() {
        BugTicket ticket = ticket("WAITING_REVIEW", 3, SNAPSHOT_ID);
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket);
        when(ticketMapper.transitionStatus(TICKET_ID, "WAITING_REVIEW", "REJECTED", 3, "重复工单")).thenReturn(1);

        workflow.reject(TICKET_ID, new RejectTicketRequest("alice", "重复工单"));

        verify(ticketMapper).transitionStatus(TICKET_ID, "WAITING_REVIEW", "REJECTED", 3, "重复工单");
        ArgumentCaptor<TicketComment> comment = ArgumentCaptor.forClass(TicketComment.class);
        verify(commentMapper).insert(comment.capture());
        assertEquals("REJECT_NOTE", comment.getValue().getCommentType());
        assertEquals("重复工单", comment.getValue().getContent());
        verify(auditService).record(eq(TICKET_ID), eq("TICKET"), eq(TICKET_ID), eq("REJECT"),
                eq("WAITING_REVIEW"), eq("REJECTED"), eq("HUMAN"), eq("alice"), anyMap());
    }

    @Test
    void rejectGuardChecksReasonAndState() {
        assertThrows(BizException.class, () -> workflow.reject(TICKET_ID, new RejectTicketRequest("alice", "")));
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 0, SNAPSHOT_ID));
        BizException illegal = assertThrows(BizException.class,
                () -> workflow.reject(TICKET_ID, new RejectTicketRequest("alice", "原因")));
        assertEquals(ErrorCode.INVALID_STATE_TRANSITION, illegal.errorCode());
        verify(ticketMapper, never()).transitionStatus(anyLong(), anyString(), anyString(), anyInt(), any());
    }

    @Test
    void deleteTicketOnlyForOpenWithoutInvestigations() {
        BugTicket ticket = ticket("OPEN", 0, SNAPSHOT_ID);
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket);
        when(investigationMapper.countByTicketId(TICKET_ID)).thenReturn(0);
        when(ticketMapper.softDelete(eq(TICKET_ID), eq(0), any())).thenReturn(1);

        workflow.deleteTicket(TICKET_ID, "alice");

        verify(ticketMapper).softDelete(eq(TICKET_ID), eq(0), any());
        verify(auditService).record(eq(TICKET_ID), eq("TICKET"), eq(TICKET_ID), eq("TICKET_DELETED"),
                eq("OPEN"), isNull(), eq("HUMAN"), eq("alice"), anyMap());

        when(investigationMapper.countByTicketId(TICKET_ID)).thenReturn(1);
        BizException hasLinks = assertThrows(BizException.class, () -> workflow.deleteTicket(TICKET_ID, "alice"));
        assertEquals(ErrorCode.INVALID_STATE_TRANSITION, hasLinks.errorCode());

        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("INVESTIGATING", 0, SNAPSHOT_ID));
        BizException notOpen = assertThrows(BizException.class, () -> workflow.deleteTicket(TICKET_ID, "alice"));
        assertEquals(ErrorCode.INVALID_STATE_TRANSITION, notOpen.errorCode());

        BizException noOperator = assertThrows(BizException.class, () -> workflow.deleteTicket(TICKET_ID, null));
        assertEquals(ErrorCode.INVALID_PARAMETER, noOperator.errorCode());
    }

    @Test
    void reconcileAdvancesOnlyWhenLatestTaskConcludedAndIsIdempotent() {
        AtomicReference<BugTicket> state = new AtomicReference<>(ticket("INVESTIGATING", 0, SNAPSHOT_ID));
        when(ticketMapper.findById(TICKET_ID)).thenAnswer(inv -> state.get());
        TicketInvestigation relation = relation(TASK_ID);
        when(investigationMapper.findLatestByTicketId(TICKET_ID)).thenReturn(relation);
        InvestigationTask task = task(TASK_ID, "CONCLUDED");
        when(taskMapper.findById(TASK_ID)).thenReturn(task);
        when(ticketMapper.transitionStatus(TICKET_ID, "INVESTIGATING", "WAITING_REVIEW", 0, null))
                .thenAnswer(inv -> {
                    BugTicket now = state.get();
                    now.setStatus("WAITING_REVIEW");
                    now.setLockVersion(now.getLockVersion() + 1);
                    return 1;
                });

        assertTrue(workflow.applyInvestigationConcluded(TICKET_ID, TASK_ID));
        assertFalse(workflow.applyInvestigationConcluded(TICKET_ID, TASK_ID));
        verify(auditService, times(1)).record(eq(TICKET_ID), eq("INVESTIGATION"), eq(TASK_ID),
                eq("INVESTIGATION_CONCLUDED"), eq("INVESTIGATING"), eq("WAITING_REVIEW"), eq("SYSTEM"),
                eq("ticket-reconcile-job"), anyMap());
    }

    @Test
    void reconcileSkipsNonConcludedNotLatestOrStaleUpdates() {
        assertFalse(workflow.applyInvestigationConcluded(null, TASK_ID));
        assertFalse(workflow.applyInvestigationConcluded(TICKET_ID, null));

        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("INVESTIGATING", 0, SNAPSHOT_ID));
        when(investigationMapper.findLatestByTicketId(TICKET_ID)).thenReturn(relation(TASK_ID));
        when(taskMapper.findById(TASK_ID)).thenReturn(task(TASK_ID, "INVESTIGATING"));
        assertFalse(workflow.applyInvestigationConcluded(TICKET_ID, TASK_ID));

        when(taskMapper.findById(TASK_ID)).thenReturn(task(TASK_ID, "CONCLUDED"));
        assertFalse(workflow.applyInvestigationConcluded(TICKET_ID, 999L));

        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("WAITING_REVIEW", 0, SNAPSHOT_ID));
        assertFalse(workflow.applyInvestigationConcluded(TICKET_ID, TASK_ID));

        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("INVESTIGATING", 0, SNAPSHOT_ID));
        when(ticketMapper.transitionStatus(TICKET_ID, "INVESTIGATING", "WAITING_REVIEW", 0, null)).thenReturn(0);
        assertFalse(workflow.applyInvestigationConcluded(TICKET_ID, TASK_ID));
        verify(auditService, never()).record(anyLong(), anyString(), any(), anyString(), any(), any(), anyString(),
                anyString(), any());
    }

    private void latestTask(String status) {
        when(investigationMapper.findLatestByTicketId(TICKET_ID)).thenReturn(relation(TASK_ID));
        when(taskMapper.findById(TASK_ID)).thenReturn(task(TASK_ID, status));
    }

    private static TicketInvestigation relation(long taskId) {
        TicketInvestigation relation = new TicketInvestigation();
        relation.setId(500L);
        relation.setTicketId(TICKET_ID);
        relation.setInvestigationTaskId(taskId);
        relation.setRelationType("INITIAL");
        relation.setCreatedBy("alice");
        return relation;
    }

    private static InvestigationTask task(long id, String status) {
        InvestigationTask task = new InvestigationTask();
        task.setId(id);
        task.setStatus(status);
        return task;
    }

    private static InvestigationTaskView taskView(long id, String status, String errorCode, String errorMessage) {
        return new InvestigationTaskView(id, SNAPSHOT_ID, 9L, "q", status, "glm-4-flash", 14, 120, 0, 0, 0, 0,
                0L, errorCode, errorMessage, null, null, null, null);
    }

    private static BugTicket ticket(String status, int lockVersion, Long snapshotId) {
        BugTicket ticket = new BugTicket();
        ticket.setId(TICKET_ID);
        ticket.setTicketNo("BUG-20261224-0001");
        ticket.setTitle("支付回调重复通知导致重复入账");
        ticket.setDescription("同一 notifyId 被处理两次");
        ticket.setPriority("P1");
        ticket.setBugType("DATA");
        ticket.setStatus(status);
        ticket.setRepositoryId(REPO_ID);
        ticket.setSnapshotId(snapshotId);
        ticket.setCommitSha(snapshotId == null ? null : "9f2c1ab9f2c1ab9f2c1ab9f2c1ab9f2c1ab9f2c1");
        ticket.setTraceId("trace-7f3a9c");
        ticket.setReporter("alice");
        ticket.setLockVersion(lockVersion);
        return ticket;
    }

    private static RepositoryEntity repository() {
        RepositoryEntity repo = new RepositoryEntity();
        repo.setId(REPO_ID);
        repo.setOwner("fixture");
        repo.setName("mall-pay");
        repo.setFullName("fixture/mall-pay");
        return repo;
    }

    private static RepositorySnapshot snapshot() {
        RepositorySnapshot snapshot = new RepositorySnapshot();
        snapshot.setId(SNAPSHOT_ID);
        snapshot.setRepositoryId(REPO_ID);
        snapshot.setCommitSha("9f2c1ab9f2c1ab9f2c1ab9f2c1ab9f2c1ab9f2c1");
        snapshot.setBranch("main");
        return snapshot;
    }
}
