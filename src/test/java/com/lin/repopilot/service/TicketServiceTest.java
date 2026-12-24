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
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.RepositoryMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.mapper.TicketCommentMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.model.dto.AddTicketCommentRequest;
import com.lin.repopilot.model.dto.CreateTicketRequest;
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.model.dto.TicketCommentView;
import com.lin.repopilot.model.dto.TicketDetailView;
import com.lin.repopilot.model.dto.TicketSummaryView;
import com.lin.repopilot.model.dto.UpdateTicketRequest;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.RepositoryEntity;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import com.lin.repopilot.model.entity.TicketComment;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

class TicketServiceTest {

    private static final long REPO_ID = 12L;
    private static final long SNAPSHOT_ID = 20L;
    private static final String COMMIT = "9f2c1ab9f2c1ab9f2c1ab9f2c1ab9f2c1ab9f2c1";
    private static final String FAKE_API_KEY = "ABCDEF1234567890";

    private BugTicketMapper ticketMapper;
    private RepositoryMapper repositoryMapper;
    private SnapshotMapper snapshotMapper;
    private TicketInvestigationMapper investigationMapper;
    private TicketCommentMapper commentMapper;
    private TicketAuditService auditService;
    private BusinessModuleService businessModuleService;
    private TicketService service;

    @BeforeEach
    void setUp() {
        ticketMapper = mock(BugTicketMapper.class);
        repositoryMapper = mock(RepositoryMapper.class);
        snapshotMapper = mock(SnapshotMapper.class);
        investigationMapper = mock(TicketInvestigationMapper.class);
        commentMapper = mock(TicketCommentMapper.class);
        auditService = mock(TicketAuditService.class);
        businessModuleService = mock(BusinessModuleService.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        AppProperties properties = new AppProperties();
        TicketTextProcessor textProcessor = new TicketTextProcessor(new SecretScanner(properties), properties);
        service = new TicketService(ticketMapper, repositoryMapper, snapshotMapper, investigationMapper,
                commentMapper, textProcessor, auditService, txManager,
                new RepositoryMutationLock(), new TicketMutationLock(), businessModuleService);
        when(repositoryMapper.findById(REPO_ID)).thenReturn(repository());
        when(snapshotMapper.findById(SNAPSHOT_ID)).thenReturn(snapshot(SNAPSHOT_ID, REPO_ID, COMMIT));
        when(investigationMapper.findViewsByTicketId(anyLong())).thenReturn(List.of());
        when(commentMapper.findByTicketId(anyLong())).thenReturn(List.of());
    }

    @Test
    void createTicketResolvesSnapshotMasksSecretsAndWritesAudit() {
        AtomicReference<BugTicket> saved = captureInsert(101L);
        String stack = "java.lang.IllegalStateException: duplicate notify\n"
                + "\tat com.mall.pay.PayCallbackService.handle(PayCallbackService.java:42)\n"
                + "\tat com.mall.pay.PayNotifyController.notify(PayNotifyController.java:18)\n"
                + "api_key=" + FAKE_API_KEY;

        TicketDetailView view = service.createTicket(new CreateTicketRequest(REPO_ID, SNAPSHOT_ID, null,
                "支付 api_key=" + FAKE_API_KEY + " 回调重复通知", "同一 notifyId 被处理两次", "P1", "DATA",
                stack, "trace-7f3a9c", "prod", "alice", "bob"));

        assertEquals(101L, view.id());
        assertEquals("OPEN", view.status());
        assertTrue(view.ticketNo().matches("BUG-\\d{8}-0001"));
        assertEquals(SNAPSHOT_ID, view.snapshotId());
        assertEquals(COMMIT, view.commitSha());
        assertEquals("main", view.branch());
        assertEquals("fixture/mall-pay", view.repositoryFullName());

        BugTicket ticket = saved.get();
        assertEquals("OPEN", ticket.getStatus());
        assertEquals(0, ticket.getLockVersion());
        assertEquals("alice", ticket.getReporter());
        assertEquals("bob", ticket.getAssignee());
        assertEquals("prod", ticket.getEnvironment());
        assertEquals("trace-7f3a9c", ticket.getTraceId());
        assertFalse(ticket.getTitle().contains(FAKE_API_KEY));
        assertTrue(ticket.getTitle().contains("AB***90"));
        assertFalse(ticket.getStackLog().contains(FAKE_API_KEY));
        assertTrue(ticket.getStackLog().contains("AB***90"));
        assertNotNull(ticket.getErrorFingerprint());
        assertEquals(64, ticket.getErrorFingerprint().length());

        verify(auditService).record(eq(101L), eq("TICKET"), eq(101L), eq("TICKET_CREATED"), isNull(), eq("OPEN"),
                eq("HUMAN"), eq("alice"), anyMap());
    }

    @Test
    void createTicketResolvesUniqueCommitPrefix() {
        AtomicReference<BugTicket> saved = captureInsert(102L);
        when(snapshotMapper.findByRepositoryIdAndCommitPrefix(REPO_ID, "9f2c1ab"))
                .thenReturn(List.of(snapshot(SNAPSHOT_ID, REPO_ID, COMMIT)));

        service.createTicket(baseCreate().withSnapshot(null).withCommit("9F2C1AB").build());

        assertEquals(SNAPSHOT_ID, saved.get().getSnapshotId());
        assertEquals(COMMIT, saved.get().getCommitSha());
        assertEquals("main", saved.get().getBranch());
    }

    @Test
    void createTicketKeepsUnmatchedCommitWithoutSnapshot() {
        AtomicReference<BugTicket> saved = captureInsert(103L);
        when(snapshotMapper.findByRepositoryIdAndCommitPrefix(REPO_ID, "abcdef1")).thenReturn(List.of());

        TicketDetailView view = service.createTicket(baseCreate().withSnapshot(null).withCommit("ABCDEF1").build());

        assertNull(saved.get().getSnapshotId());
        assertEquals("abcdef1", saved.get().getCommitSha());
        assertNull(saved.get().getBranch());
        assertNull(view.snapshotId());
    }

    @Test
    void createTicketRejectsAmbiguousCommitPrefix() {
        when(snapshotMapper.findByRepositoryIdAndCommitPrefix(REPO_ID, "9f2c1ab")).thenReturn(List.of(
                snapshot(20L, REPO_ID, COMMIT), snapshot(21L, REPO_ID, "9f2c1ab00000000000000000000000000000000")));
        BizException e = assertThrows(BizException.class,
                () -> service.createTicket(baseCreate().withSnapshot(null).withCommit("9f2c1ab").build()));
        assertEquals(ErrorCode.INVALID_PARAMETER, e.errorCode());
        verify(ticketMapper, never()).insert(any());
    }

    @Test
    void createTicketGeneratesNextSequenceNumber() {
        AtomicReference<BugTicket> saved = captureInsert(104L);
        String today = java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd"));
        when(ticketMapper.findMaxTicketNoByPrefix("BUG-" + today + "-")).thenReturn("BUG-" + today + "-0007");
        TicketDetailView view = service.createTicket(baseCreate().build());
        assertEquals("BUG-" + today + "-0008", view.ticketNo());
        assertEquals("BUG-" + today + "-0008", saved.get().getTicketNo());
    }

    @Test
    void createTicketValidatesInputs() {
        assertInvalid(baseCreate().withRepository(null).build());
        assertInvalid(baseCreate().withPriority("P9").build());
        assertInvalid(baseCreate().withBugType("UNKNOWN").build());
        assertInvalid(baseCreate().withTitle("  ").build());
        assertInvalid(baseCreate().withTitle("x".repeat(201)).build());
        assertInvalid(baseCreate().withDescription("x".repeat(10001)).build());
        assertInvalid(baseCreate().withStack("x".repeat(20001)).build());
        assertInvalid(baseCreate().withReporter("").build());
        assertInvalid(baseCreate().withTrace("x".repeat(129)).build());
        assertInvalid(baseCreate().withSnapshot(null).withCommit("not-a-sha").build());
        assertInvalid(baseCreate().withSnapshot(null).withCommit("abc").build());
        assertInvalid(baseCreate().withSnapshot(999L).build());
        verify(ticketMapper, never()).insert(any());

        when(repositoryMapper.findById(999L)).thenReturn(null);
        BizException missingRepo = assertThrows(BizException.class,
                () -> service.createTicket(baseCreate().withRepository(999L).build()));
        assertEquals(ErrorCode.NOT_FOUND, missingRepo.errorCode());
    }

    @Test
    void createTicketRejectsSnapshotFromAnotherRepository() {
        when(snapshotMapper.findById(SNAPSHOT_ID)).thenReturn(snapshot(SNAPSHOT_ID, 99L, COMMIT));
        BizException e = assertThrows(BizException.class,
                () -> service.createTicket(baseCreate().build()));
        assertEquals(ErrorCode.INVALID_PARAMETER, e.errorCode());
        assertTrue(e.getMessage().contains("不属于"));
    }

    @Test
    void updateTicketOnlyAllowedInOpenState() {
        BugTicket ticket = openTicket(1L, 3);
        ticket.setStatus("INVESTIGATING");
        when(ticketMapper.findById(1L)).thenReturn(ticket);
        BizException e = assertThrows(BizException.class,
                () -> service.updateTicket(1L, baseUpdate().withOperator("alice").build()));
        assertEquals(ErrorCode.INVALID_STATE_TRANSITION, e.errorCode());
        verify(ticketMapper, never()).updateOpen(any(), anyInt());
    }

    @Test
    void updateTicketWritesAuditAndDetectsConflict() {
        BugTicket ticket = openTicket(1L, 2);
        when(ticketMapper.findById(1L)).thenReturn(ticket);
        when(ticketMapper.updateOpen(any(BugTicket.class), eq(2))).thenReturn(1);

        service.updateTicket(1L, baseUpdate().withOperator("alice").withTitle("新标题").withPriority("P2").build());

        ArgumentCaptor<BugTicket> captor = ArgumentCaptor.forClass(BugTicket.class);
        verify(ticketMapper).updateOpen(captor.capture(), eq(2));
        assertEquals("新标题", captor.getValue().getTitle());
        assertEquals("P2", captor.getValue().getPriority());
        verify(auditService).record(eq(1L), eq("TICKET"), eq(1L), eq("TICKET_UPDATED"), eq("OPEN"), eq("OPEN"),
                eq("HUMAN"), eq("alice"), anyMap());

        resetMockUpdate(ticket, 0);
        BizException conflict = assertThrows(BizException.class,
                () -> service.updateTicket(1L, baseUpdate().withOperator("alice").build()));
        assertEquals(ErrorCode.TICKET_CONFLICT, conflict.errorCode());
    }

    @Test
    void updateTicketRejectsRepositoryChangeWhenBusinessModulesLinked() {
        when(ticketMapper.findById(1L)).thenReturn(openTicket(1L, 2));
        when(businessModuleService.hasLinkedModules(1L)).thenReturn(true);

        BizException e = assertThrows(BizException.class,
                () -> service.updateTicket(1L, baseUpdate().withRepositoryId(99L).withOperator("alice").build()));
        assertEquals(ErrorCode.INVALID_PARAMETER, e.errorCode());
        assertTrue(e.getMessage().contains("业务模块"));
        verify(ticketMapper, never()).updateOpen(any(), anyInt());
    }

    @Test
    void updateTicketHonorsClientLockVersionForStaleForms() {
        BugTicket ticket = openTicket(1L, 5);
        when(ticketMapper.findById(1L)).thenReturn(ticket);
        when(ticketMapper.updateOpen(any(BugTicket.class), eq(4))).thenReturn(0);

        BizException stale = assertThrows(BizException.class,
                () -> service.updateTicket(1L, baseUpdate().withOperator("alice").withLockVersion(4).build()));
        assertEquals(ErrorCode.TICKET_CONFLICT, stale.errorCode());
        verify(ticketMapper).updateOpen(any(BugTicket.class), eq(4));
        verify(auditService, never()).record(anyLong(), anyString(), anyLong(), anyString(), anyString(),
                anyString(), anyString(), anyString(), any());

        when(ticketMapper.updateOpen(any(BugTicket.class), eq(5))).thenReturn(1);
        service.updateTicket(1L, baseUpdate().withOperator("alice").withTitle("新标题").withLockVersion(5).build());
        verify(ticketMapper).updateOpen(any(BugTicket.class), eq(5));

        assertInvalid(() -> service.updateTicket(1L, baseUpdate().withOperator("alice").withLockVersion(-1).build()));
    }

    @Test
    void createTicketRetriesOnDuplicateTicketNoThenSucceeds() {
        AtomicReference<BugTicket> saved = new AtomicReference<>();
        doThrow(new DuplicateKeyException("duplicate ticket_no"))
                .doAnswer(inv -> {
                    BugTicket ticket = inv.getArgument(0);
                    ticket.setId(105L);
                    saved.set(ticket);
                    return 1;
                })
                .when(ticketMapper).insert(any(BugTicket.class));
        when(ticketMapper.findById(105L)).thenAnswer(inv -> saved.get());

        TicketDetailView view = service.createTicket(baseCreate().build());

        assertEquals(105L, view.id());
        org.mockito.Mockito.verify(ticketMapper, org.mockito.Mockito.times(2)).insert(any(BugTicket.class));
    }

    @Test
    void createTicketFailsWithConflictAfterDuplicateRetriesExhausted() {
        when(ticketMapper.insert(any(BugTicket.class)))
                .thenThrow(new DuplicateKeyException("duplicate ticket_no"));

        BizException e = assertThrows(BizException.class, () -> service.createTicket(baseCreate().build()));
        assertEquals(ErrorCode.TICKET_CONFLICT, e.errorCode());
        org.mockito.Mockito.verify(ticketMapper, org.mockito.Mockito.times(3)).insert(any(BugTicket.class));
    }

    @Test
    void updateTicketRequiresOperatorAndValidBody() {
        assertInvalid(() -> service.updateTicket(1L, null));
        assertInvalid(() -> service.updateTicket(1L, baseUpdate().withOperator("  ").build()));
        when(ticketMapper.findById(1L)).thenReturn(openTicket(1L, 0));
        assertInvalid(() -> service.updateTicket(1L, baseUpdate().withOperator("alice").withPriority("PX").build()));
    }

    @Test
    void getTicketReturnsDetailOrNotFound() {
        BugTicket ticket = openTicket(1L, 0);
        when(ticketMapper.findById(1L)).thenReturn(ticket);
        TicketDetailView view = service.getTicket(1L);
        assertEquals("BUG-20261224-0001", view.ticketNo());
        assertEquals("fixture/mall-pay", view.repositoryFullName());
        assertEquals(COMMIT, view.snapshotCommitSha());
        assertEquals("main", view.snapshotBranch());
        assertNull(view.latestInvestigation());
        assertTrue(view.investigations().isEmpty());

        when(ticketMapper.findById(2L)).thenReturn(null);
        BizException missing = assertThrows(BizException.class, () -> service.getTicket(2L));
        assertEquals(ErrorCode.TICKET_NOT_FOUND, missing.errorCode());

        BugTicket deleted = openTicket(3L, 0);
        deleted.setDeletedAt(java.time.LocalDateTime.now());
        when(ticketMapper.findById(3L)).thenReturn(deleted);
        BizException gone = assertThrows(BizException.class, () -> service.getTicket(3L));
        assertEquals(ErrorCode.TICKET_NOT_FOUND, gone.errorCode());
    }

    @Test
    void listTicketsValidatesFiltersAndReturnsPage() {
        assertInvalid(() -> service.listTickets(null, null, null, null, null, 0, 20));
        assertInvalid(() -> service.listTickets(null, null, null, null, null, 1, 0));
        assertInvalid(() -> service.listTickets(null, null, null, null, null, 1, 101));
        assertInvalid(() -> service.listTickets("BAD", null, null, null, null, 1, 20));
        assertInvalid(() -> service.listTickets(null, "P9", null, null, null, 1, 20));
        assertInvalid(() -> service.listTickets(null, null, "BAD", null, null, 1, 20));

        BugTicket t1 = openTicket(1L, 0);
        BugTicket t2 = openTicket(2L, 0);
        t2.setRepositoryId(13L);
        when(ticketMapper.countPage("OPEN", "P1", "DATA", REPO_ID, "支付")).thenReturn(2L);
        when(ticketMapper.findPage("OPEN", "P1", "DATA", REPO_ID, "支付", 0L, 20)).thenReturn(List.of(t1, t2));
        when(repositoryMapper.findById(13L)).thenReturn(repository(13L, "fixture/mall-order"));

        PageView<TicketSummaryView> page = service.listTickets("OPEN", "P1", "DATA", REPO_ID, "支付", 1, 20);

        assertEquals(2, page.total());
        assertEquals(1, page.totalPages());
        assertEquals(2, page.items().size());
        assertEquals("fixture/mall-pay", page.items().get(0).repositoryFullName());
        assertEquals("fixture/mall-order", page.items().get(1).repositoryFullName());
    }

    @Test
    void addCommentMasksContentAndWritesAudit() {
        BugTicket ticket = openTicket(1L, 0);
        when(ticketMapper.findById(1L)).thenReturn(ticket);
        doAnswer(inv -> {
            TicketComment c = inv.getArgument(0);
            c.setId(55L);
            return 1;
        }).when(commentMapper).insert(any(TicketComment.class));
        when(commentMapper.findById(55L)).thenAnswer(inv -> {
            TicketComment c = new TicketComment();
            c.setId(55L);
            c.setTicketId(1L);
            c.setAuthor("alice");
            c.setCommentType("COMMENT");
            c.setContent("已复现 api_key=AB***90");
            return c;
        });

        TicketCommentView view = service.addComment(1L,
                new AddTicketCommentRequest("alice", "已复现 api_key=" + FAKE_API_KEY));

        assertTrue(view.content().contains("AB***90"));
        assertFalse(view.content().contains(FAKE_API_KEY));
        ArgumentCaptor<TicketComment> captor = ArgumentCaptor.forClass(TicketComment.class);
        verify(commentMapper).insert(captor.capture());
        assertEquals("COMMENT", captor.getValue().getCommentType());
        assertFalse(captor.getValue().getContent().contains(FAKE_API_KEY));
        verify(auditService).record(eq(1L), eq("COMMENT"), eq(55L), eq("COMMENT_ADDED"), eq("OPEN"), eq("OPEN"),
                eq("HUMAN"), eq("alice"), anyMap());

        assertInvalid(() -> service.addComment(1L, null));
        assertInvalid(() -> service.addComment(1L, new AddTicketCommentRequest("alice", "  ")));
        assertInvalid(() -> service.addComment(1L, new AddTicketCommentRequest("alice", "x".repeat(2001))));
    }

    @Test
    void commentAndAuditQueriesRequireActiveTicket() {
        when(ticketMapper.findById(1L)).thenReturn(openTicket(1L, 0));
        when(commentMapper.findByTicketId(1L)).thenReturn(List.of());
        assertTrue(service.listComments(1L).isEmpty());
        assertTrue(service.listAudits(1L, 200).isEmpty());

        assertInvalid(() -> service.listAudits(1L, 0));
        assertInvalid(() -> service.listAudits(1L, 201));

        when(ticketMapper.findById(404L)).thenReturn(null);
        BizException missing = assertThrows(BizException.class, () -> service.listComments(404L));
        assertEquals(ErrorCode.TICKET_NOT_FOUND, missing.errorCode());
        BizException missingAudit = assertThrows(BizException.class, () -> service.listAudits(404L, 10));
        assertEquals(ErrorCode.TICKET_NOT_FOUND, missingAudit.errorCode());
    }

    private void resetMockUpdate(BugTicket ticket, int rows) {
        when(ticketMapper.findById(1L)).thenReturn(ticket);
        when(ticketMapper.updateOpen(any(BugTicket.class), eq(2))).thenReturn(rows);
    }

    private void assertInvalid(Runnable action) {
        BizException e = assertThrows(BizException.class, action::run);
        assertEquals(ErrorCode.INVALID_PARAMETER, e.errorCode());
    }

    private void assertInvalid(CreateTicketRequest request) {
        assertInvalid(() -> service.createTicket(request));
    }

    private AtomicReference<BugTicket> captureInsert(long id) {
        AtomicReference<BugTicket> saved = new AtomicReference<>();
        doAnswer(inv -> {
            BugTicket ticket = inv.getArgument(0);
            ticket.setId(id);
            saved.set(ticket);
            return 1;
        }).when(ticketMapper).insert(any(BugTicket.class));
        when(ticketMapper.findById(id)).thenAnswer(inv -> saved.get());
        return saved;
    }

    private static RepositoryEntity repository() {
        return repository(REPO_ID, "fixture/mall-pay");
    }

    private static RepositoryEntity repository(long id, String fullName) {
        RepositoryEntity repo = new RepositoryEntity();
        repo.setId(id);
        repo.setOwner("fixture");
        repo.setName(fullName.substring(fullName.indexOf('/') + 1));
        repo.setFullName(fullName);
        repo.setDefaultBranch("main");
        return repo;
    }

    private static RepositorySnapshot snapshot(long id, long repositoryId, String commitSha) {
        RepositorySnapshot snapshot = new RepositorySnapshot();
        snapshot.setId(id);
        snapshot.setRepositoryId(repositoryId);
        snapshot.setCommitSha(commitSha);
        snapshot.setBranch("main");
        return snapshot;
    }

    private static BugTicket openTicket(long id, int lockVersion) {
        BugTicket ticket = new BugTicket();
        ticket.setId(id);
        ticket.setTicketNo("BUG-20261224-0001");
        ticket.setTitle("支付回调重复通知");
        ticket.setDescription("描述");
        ticket.setPriority("P1");
        ticket.setBugType("DATA");
        ticket.setStatus("OPEN");
        ticket.setRepositoryId(REPO_ID);
        ticket.setSnapshotId(SNAPSHOT_ID);
        ticket.setCommitSha(COMMIT);
        ticket.setBranch("main");
        ticket.setReporter("alice");
        ticket.setLockVersion(lockVersion);
        return ticket;
    }

    private CreateBuilder baseCreate() {
        return new CreateBuilder();
    }

    private UpdateBuilder baseUpdate() {
        return new UpdateBuilder();
    }

    private static final class CreateBuilder {
        private Long repositoryId = REPO_ID;
        private Long snapshotId = SNAPSHOT_ID;
        private String commitSha;
        private String title = "支付回调重复通知";
        private String description = "同一 notifyId 被处理两次";
        private String priority = "P1";
        private String bugType = "DATA";
        private String stackLog;
        private String traceId = "trace-1";
        private String environment = "prod";
        private String reporter = "alice";
        private String assignee = "bob";

        CreateBuilder withRepository(Long value) {
            this.repositoryId = value;
            return this;
        }

        CreateBuilder withSnapshot(Long value) {
            this.snapshotId = value;
            return this;
        }

        CreateBuilder withCommit(String value) {
            this.commitSha = value;
            return this;
        }

        CreateBuilder withTitle(String value) {
            this.title = value;
            return this;
        }

        CreateBuilder withDescription(String value) {
            this.description = value;
            return this;
        }

        CreateBuilder withPriority(String value) {
            this.priority = value;
            return this;
        }

        CreateBuilder withBugType(String value) {
            this.bugType = value;
            return this;
        }

        CreateBuilder withStack(String value) {
            this.stackLog = value;
            return this;
        }

        CreateBuilder withTrace(String value) {
            this.traceId = value;
            return this;
        }

        CreateBuilder withReporter(String value) {
            this.reporter = value;
            return this;
        }

        CreateTicketRequest build() {
            return new CreateTicketRequest(repositoryId, snapshotId, commitSha, title, description, priority,
                    bugType, stackLog, traceId, environment, reporter, assignee);
        }
    }

    private static final class UpdateBuilder {
        private Long repositoryId = REPO_ID;
        private Long snapshotId = SNAPSHOT_ID;
        private String commitSha;
        private String title = "支付回调重复通知";
        private String description = "同一 notifyId 被处理两次";
        private String priority = "P1";
        private String bugType = "DATA";
        private String stackLog;
        private String traceId = "trace-1";
        private String environment = "prod";
        private String assignee = "bob";
        private String operator = "alice";
        private Integer lockVersion;

        UpdateBuilder withOperator(String value) {
            this.operator = value;
            return this;
        }

        UpdateBuilder withRepositoryId(Long value) {
            this.repositoryId = value;
            return this;
        }

        UpdateBuilder withTitle(String value) {
            this.title = value;
            return this;
        }

        UpdateBuilder withPriority(String value) {
            this.priority = value;
            return this;
        }

        UpdateBuilder withLockVersion(Integer value) {
            this.lockVersion = value;
            return this;
        }

        UpdateTicketRequest build() {
            return new UpdateTicketRequest(repositoryId, snapshotId, commitSha, title, description, priority,
                    bugType, stackLog, traceId, environment, assignee, operator, lockVersion);
        }
    }
}
