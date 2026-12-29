package com.lin.repopilot.service;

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
import com.lin.repopilot.service.TicketStateMachine.Action;
import com.lin.repopilot.service.TicketStateMachine.Status;
import java.time.LocalDateTime;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ticket workflow: guarded state transitions with optimistic locking and same-transaction audit.
 * Starting an investigation delegates to the existing InvestigationService (no second agent
 * implementation) and intentionally calls it outside a database transaction, because
 * InvestigationService commits the PENDING task row so its worker can pick it up.
 */
@Service
public class TicketWorkflowService {

    private static final Logger log = LoggerFactory.getLogger(TicketWorkflowService.class);
    private static final String RECONCILE_ACTOR = "ticket-reconcile-job";

    private final BugTicketMapper ticketMapper;
    private final TicketInvestigationMapper investigationMapper;
    private final TicketCommentMapper commentMapper;
    private final InvestigationTaskMapper taskMapper;
    private final SnapshotMapper snapshotMapper;
    private final RepositoryMapper repositoryMapper;
    private final InvestigationService investigationService;
    private final TicketService ticketService;
    private final TicketAuditService auditService;
    private final TicketTextProcessor textProcessor;
    private final AppProperties properties;
    private final TransactionTemplate transactionTemplate;
    private final TicketMutationLock actionLock;

    public TicketWorkflowService(BugTicketMapper ticketMapper, TicketInvestigationMapper investigationMapper,
                                 TicketCommentMapper commentMapper, InvestigationTaskMapper taskMapper,
                                 SnapshotMapper snapshotMapper, RepositoryMapper repositoryMapper,
                                 InvestigationService investigationService, TicketService ticketService,
                                 TicketAuditService auditService, TicketTextProcessor textProcessor,
                                 AppProperties properties, PlatformTransactionManager transactionManager,
                                 TicketMutationLock actionLock) {
        this.ticketMapper = ticketMapper;
        this.investigationMapper = investigationMapper;
        this.commentMapper = commentMapper;
        this.taskMapper = taskMapper;
        this.snapshotMapper = snapshotMapper;
        this.repositoryMapper = repositoryMapper;
        this.investigationService = investigationService;
        this.ticketService = ticketService;
        this.auditService = auditService;
        this.textProcessor = textProcessor;
        this.properties = properties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.actionLock = actionLock;
    }

    public void startInvestigation(Long ticketId, String rawOperator) {
        String operator = textProcessor.requireActor(rawOperator, "操作者 operator");
        synchronized (actionLock) {
            BugTicket ticket = ticketService.requireActive(ticketId);
            Status current = TicketStateMachine.parse(ticket.getStatus());
            Status target = TicketStateMachine.next(current, Action.START_INVESTIGATION);
            if (current == Status.INVESTIGATING && !latestTaskRetryable(ticketId)) {
                throw new BizException(ErrorCode.INVESTIGATION_IN_PROGRESS,
                        "工单当前已有进行中的调查任务，不能重复启动");
            }
            RepositorySnapshot snapshot = requireTicketSnapshot(ticket);
            String runtimeHint = ticket.getTraceId() == null || ticket.getTraceId().isBlank() ? null
                    : "先用 query_logs_by_trace 查本工单 TraceId 的运行时日志，再用 query_business_record 直接传同一 traceId 取同链路 NOTIFY_RECORD/LEDGER_ENTRY（不要猜 recordKey），并在报告 runtimeEvidence 引用真实查到的 logId/记录 id 与 recordKey，说明代码为什么错以及线上实际发生了什么。";
            String question = buildQuestion(ticket, snapshot, runtimeHint);
            InvestigationTaskView task = investigationService.startInvestigation(
                    new CreateInvestigationRequest(snapshot.getId(), question));
            boolean startFailed = "FAILED".equals(task.status());
            String relationType = current == Status.OPEN ? "INITIAL" : "REINVESTIGATION";
            try {
                transactionTemplate.executeWithoutResult(status -> {
                    BugTicket fresh = ticketService.requireActive(ticketId);
                    if (!current.name().equals(fresh.getStatus())
                            || fresh.getLockVersion() == null
                            || !fresh.getLockVersion().equals(ticket.getLockVersion())) {
                        throw ticketService.conflictOrTransition(ticketId, current);
                    }
                    TicketInvestigation relation = linkInvestigation(ticketId, task.id(), relationType, operator);
                    Map<String, Object> detail = TicketService.detail(
                            "taskId", task.id(),
                            "relationId", relation.getId(),
                            "relationType", relationType,
                            "snapshotId", snapshot.getId(),
                            "taskStatus", task.status(),
                            "errorCode", task.errorCode(),
                            "errorMessage", task.errorMessage());
                    if (startFailed && current == Status.OPEN) {
                        auditService.record(ticketId, "INVESTIGATION", task.id(), "INVESTIGATION_START_FAILED",
                                current.name(), current.name(), "HUMAN", operator, detail);
                        return;
                    }
                    int rows = ticketMapper.transitionStatus(ticketId, current.name(), target.name(),
                            fresh.getLockVersion(), null);
                    if (rows != 1) {
                        throw ticketService.conflictOrTransition(ticketId, current);
                    }
                    String action = current == Status.OPEN ? "INVESTIGATION_STARTED" : "INVESTIGATION_RETRIED";
                    auditService.record(ticketId, "INVESTIGATION", task.id(), action,
                            current.name(), target.name(), "HUMAN", operator, detail);
                });
            } catch (RuntimeException e) {
                log.warn("Ticket {} state update failed after investigation task {} was created: {}",
                        ticketId, task.id(), e.getClass().getSimpleName());
                if (!startFailed) {
                    compensateOrphanTask(task.id());
                }
                throw e;
            }
        }
    }

    public void confirmRootCause(Long ticketId, ConfirmRootCauseRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_PARAMETER, "请求体不能为空");
        }
        String reviewer = textProcessor.requireActor(request.reviewer(), "确认人 reviewer");
        String comment = null;
        if (request.comment() != null && !request.comment().isBlank()) {
            comment = textProcessor.requireText(request.comment(), "确认意见 comment", TicketService.COMMENT_MAX_CHARS);
        }
        final String finalComment = comment;
        synchronized (actionLock) {
            transactionTemplate.executeWithoutResult(status -> {
                BugTicket ticket = ticketService.requireActive(ticketId);
                Status current = TicketStateMachine.parse(ticket.getStatus());
                Status target = TicketStateMachine.next(current, Action.CONFIRM_ROOT_CAUSE);
                InvestigationTask latestTask = latestLinkedTask(ticketId);
                if (latestTask == null || !"CONCLUDED".equals(latestTask.getStatus())) {
                    throw new BizException(ErrorCode.TICKET_NOT_READY, "最新关联调查任务尚未得出结论，不能确认根因");
                }
                int rows = ticketMapper.transitionStatus(ticketId, current.name(), target.name(),
                        ticket.getLockVersion(), null);
                if (rows != 1) {
                    throw ticketService.conflictOrTransition(ticketId, current);
                }
                Long commentId = null;
                if (finalComment != null) {
                    commentId = insertComment(ticketId, reviewer, "ROOT_CAUSE_CONFIRM", finalComment);
                }
                Map<String, Object> detail = TicketService.detail(
                        "taskId", latestTask.getId(),
                        "commentId", commentId,
                        "commentPresent", finalComment != null);
                auditService.record(ticketId, "TICKET", ticketId, "CONFIRM_ROOT_CAUSE",
                        current.name(), target.name(), "HUMAN", reviewer, detail);
            });
        }
    }

    public void reinvestigate(Long ticketId, ReinvestigateRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_PARAMETER, "请求体不能为空");
        }
        String operator = textProcessor.requireActor(request.operator(), "操作者 operator");
        String reason = textProcessor.requireText(request.reason(), "退回原因 reason", TicketService.REASON_MAX_CHARS);
        synchronized (actionLock) {
            BugTicket ticket = ticketService.requireActive(ticketId);
            Status current = TicketStateMachine.parse(ticket.getStatus());
            Status target = TicketStateMachine.next(current, Action.REINVESTIGATE);
            InvestigationTask latestTask = latestLinkedTask(ticketId);
            if (latestTask == null || !"CONCLUDED".equals(latestTask.getStatus())) {
                throw new BizException(ErrorCode.TICKET_NOT_READY, "最新关联调查任务尚未得出结论，不能退回重新调查");
            }
            RepositorySnapshot snapshot = requireTicketSnapshot(ticket);
            String question = buildQuestion(ticket, snapshot, "人工退回重新调查，原因：" + reason);
            InvestigationTaskView task = investigationService.startInvestigation(
                    new CreateInvestigationRequest(snapshot.getId(), question));
            // If the new task fails immediately, keep WAITING_REVIEW and do not link the FAILED task:
            // the previous CONCLUDED task stays the latest, so confirm/reinvestigate remain available.
            boolean startFailed = "FAILED".equals(task.status());
            try {
                transactionTemplate.executeWithoutResult(status -> {
                    BugTicket fresh = ticketService.requireActive(ticketId);
                    Status freshStatus = TicketStateMachine.parse(fresh.getStatus());
                    Status freshTarget = TicketStateMachine.next(freshStatus, Action.REINVESTIGATE);
                    if (fresh.getLockVersion() == null || !fresh.getLockVersion().equals(ticket.getLockVersion())) {
                        throw ticketService.conflictOrTransition(ticketId, current);
                    }
                    if (startFailed) {
                        auditService.record(ticketId, "INVESTIGATION", task.id(), "INVESTIGATION_START_FAILED",
                                freshStatus.name(), freshStatus.name(), "HUMAN", operator,
                                TicketService.detail(
                                        "taskId", task.id(),
                                        "taskStatus", task.status(),
                                        "errorCode", task.errorCode(),
                                        "errorMessage", task.errorMessage(),
                                        "reason", reason));
                        return;
                    }
                    int rows = ticketMapper.transitionStatus(ticketId, freshStatus.name(), freshTarget.name(),
                            fresh.getLockVersion(), null);
                    if (rows != 1) {
                        throw ticketService.conflictOrTransition(ticketId, current);
                    }
                    TicketInvestigation relation = linkInvestigation(ticketId, task.id(), "REINVESTIGATION", operator);
                    Map<String, Object> detail = TicketService.detail(
                            "taskId", task.id(),
                            "relationId", relation.getId(),
                            "taskStatus", task.status(),
                            "reason", reason);
                    auditService.record(ticketId, "TICKET", ticketId, "REINVESTIGATE",
                            current.name(), target.name(), "HUMAN", operator, detail);
                });
            } catch (RuntimeException e) {
                log.warn("Ticket {} reinvestigate state update failed after investigation task {} was created: {}",
                        ticketId, task.id(), e.getClass().getSimpleName());
                if (!startFailed) {
                    compensateOrphanTask(task.id());
                }
                throw e;
            }
        }
    }

    public void reject(Long ticketId, RejectTicketRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_PARAMETER, "请求体不能为空");
        }
        String operator = textProcessor.requireActor(request.operator(), "操作者 operator");
        String reason = textProcessor.requireText(request.reason(), "驳回原因 reason", TicketService.REASON_MAX_CHARS);
        synchronized (actionLock) {
            transactionTemplate.executeWithoutResult(status -> {
                BugTicket ticket = ticketService.requireActive(ticketId);
                Status current = TicketStateMachine.parse(ticket.getStatus());
                Status target = TicketStateMachine.next(current, Action.REJECT);
                int rows = ticketMapper.transitionStatus(ticketId, current.name(), target.name(),
                        ticket.getLockVersion(), reason);
                if (rows != 1) {
                    throw ticketService.conflictOrTransition(ticketId, current);
                }
                Long commentId = insertComment(ticketId, operator, "REJECT_NOTE", reason);
                TicketInvestigation latest = investigationMapper.findLatestByTicketId(ticketId);
                Map<String, Object> detail = TicketService.detail(
                        "reason", reason,
                        "commentId", commentId,
                        "latestTaskId", latest == null ? null : latest.getInvestigationTaskId());
                auditService.record(ticketId, "TICKET", ticketId, "REJECT",
                        current.name(), target.name(), "HUMAN", operator, detail);
            });
        }
    }

    public void deleteTicket(Long ticketId, String rawOperator) {
        String operator = textProcessor.requireActor(rawOperator, "操作者 operator");
        synchronized (actionLock) {
            transactionTemplate.executeWithoutResult(status -> {
                BugTicket ticket = ticketService.requireActive(ticketId);
                if (!Status.OPEN.name().equals(ticket.getStatus())) {
                    throw new BizException(ErrorCode.INVALID_STATE_TRANSITION,
                            "仅 OPEN 状态工单允许删除，当前状态 " + ticket.getStatus() + "（非法状态迁移）");
                }
                int links = investigationMapper.countByTicketId(ticketId);
                if (links > 0) {
                    throw new BizException(ErrorCode.INVALID_STATE_TRANSITION,
                            "工单已存在 " + links + " 条关联调查记录，不允许删除");
                }
                int rows = ticketMapper.softDelete(ticketId, ticket.getLockVersion(), LocalDateTime.now());
                if (rows != 1) {
                    throw ticketService.conflictOrTransition(ticketId, Status.OPEN);
                }
                auditService.record(ticketId, "TICKET", ticketId, "TICKET_DELETED",
                        Status.OPEN.name(), null, "HUMAN", operator,
                        TicketService.detail("ticketNo", ticket.getTicketNo()));
            });
        }
    }

    /**
     * Reconcile entry: advances an INVESTIGATING ticket to WAITING_REVIEW only when its latest
     * linked investigation task is CONCLUDED. Idempotent; returns true only when the ticket moved.
     */
    public boolean applyInvestigationConcluded(Long ticketId, Long taskId) {
        if (ticketId == null || taskId == null) {
            return false;
        }
        synchronized (actionLock) {
            Boolean moved = transactionTemplate.execute(status -> {
                BugTicket ticket = ticketMapper.findById(ticketId);
                if (ticket == null || ticket.getDeletedAt() != null
                        || !Status.INVESTIGATING.name().equals(ticket.getStatus())) {
                    return false;
                }
                TicketInvestigation latest = investigationMapper.findLatestByTicketId(ticketId);
                if (latest == null || !taskId.equals(latest.getInvestigationTaskId())) {
                    return false;
                }
                InvestigationTask task = taskMapper.findById(taskId);
                if (task == null || !"CONCLUDED".equals(task.getStatus())) {
                    return false;
                }
                Status current = TicketStateMachine.parse(ticket.getStatus());
                Status target = TicketStateMachine.next(current, Action.INVESTIGATION_CONCLUDED);
                int rows = ticketMapper.transitionStatus(ticketId, current.name(), target.name(),
                        ticket.getLockVersion(), null);
                if (rows != 1) {
                    return false;
                }
                auditService.record(ticketId, "INVESTIGATION", taskId, "INVESTIGATION_CONCLUDED",
                        current.name(), target.name(), "SYSTEM", RECONCILE_ACTOR,
                        TicketService.detail("taskId", taskId));
                return true;
            });
            return Boolean.TRUE.equals(moved);
        }
    }

    /**
     * Best-effort compensation for a task created outside the DB transaction when the following
     * ticket state update fails: mark the task FAILED so it does not linger as an unlinked task.
     * Only PENDING/INVESTIGATING tasks are touched; a task already finished is left unchanged.
     */
    private void compensateOrphanTask(Long taskId) {
        try {
            int rows = taskMapper.markTerminated(taskId, "FAILED", "TICKET_STATE_CONFLICT",
                    "工单状态更新失败，调查任务已取消", null, LocalDateTime.now());
            if (rows != 1) {
                log.warn("Orphan investigation task {} could not be terminated (rows={})", taskId, rows);
            }
        } catch (RuntimeException ex) {
            log.warn("Failed to compensate orphan investigation task {}: {}", taskId,
                    ex.getClass().getSimpleName());
        }
    }

    private boolean latestTaskRetryable(Long ticketId) {
        InvestigationTask latest = latestLinkedTask(ticketId);
        return latest != null
                && ("FAILED".equals(latest.getStatus()) || "BUDGET_EXCEEDED".equals(latest.getStatus()));
    }

    private InvestigationTask latestLinkedTask(Long ticketId) {
        TicketInvestigation latest = investigationMapper.findLatestByTicketId(ticketId);
        if (latest == null || latest.getInvestigationTaskId() == null) {
            return null;
        }
        return taskMapper.findById(latest.getInvestigationTaskId());
    }

    private RepositorySnapshot requireTicketSnapshot(BugTicket ticket) {
        if (ticket.getSnapshotId() == null) {
            throw new BizException(ErrorCode.TICKET_NOT_READY,
                    "工单尚未关联可用快照，请先选择快照或提供匹配的 Commit");
        }
        RepositorySnapshot snapshot = snapshotMapper.findById(ticket.getSnapshotId());
        if (snapshot == null) {
            throw new BizException(ErrorCode.TICKET_NOT_READY, "工单关联的快照不存在，请编辑工单重新关联");
        }
        return snapshot;
    }

    private String buildQuestion(BugTicket ticket, RepositorySnapshot snapshot, String extraNote) {
        RepositoryEntity repo = repositoryMapper.findById(ticket.getRepositoryId());
        return textProcessor.buildInvestigationQuestion(
                ticket.getTicketNo(), ticket.getTitle(), ticket.getPriority(), ticket.getBugType(),
                repo == null ? null : repo.getFullName(), snapshot.getCommitSha(), ticket.getTraceId(),
                ticket.getDescription(), ticket.getStackLog(), extraNote,
                properties.getInvestigation().getMaxQuestionChars());
    }

    private TicketInvestigation linkInvestigation(Long ticketId, Long taskId, String relationType, String createdBy) {
        TicketInvestigation relation = new TicketInvestigation();
        relation.setTicketId(ticketId);
        relation.setInvestigationTaskId(taskId);
        relation.setRelationType(relationType);
        relation.setCreatedBy(createdBy);
        investigationMapper.insert(relation);
        return relation;
    }

    private Long insertComment(Long ticketId, String author, String commentType, String content) {
        TicketComment comment = new TicketComment();
        comment.setTicketId(ticketId);
        comment.setAuthor(author);
        comment.setCommentType(commentType);
        comment.setContent(content);
        commentMapper.insert(comment);
        return comment.getId();
    }
}
