package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.RepositoryMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.mapper.TicketCommentMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.model.dto.AddTicketCommentRequest;
import com.lin.repopilot.model.dto.CreateTicketRequest;
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.model.dto.TicketAuditView;
import com.lin.repopilot.model.dto.TicketCommentView;
import com.lin.repopilot.model.dto.TicketDetailView;
import com.lin.repopilot.model.dto.TicketInvestigationView;
import com.lin.repopilot.model.dto.TicketSummaryView;
import com.lin.repopilot.model.dto.UpdateTicketRequest;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.RepositoryEntity;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import com.lin.repopilot.model.entity.TicketComment;
import com.lin.repopilot.model.entity.TicketInvestigation;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ticket CRUD, filtering, comments and audit queries. All external text is cleaned, secret-masked
 * and range-checked before storage; state transitions live in {@link TicketWorkflowService}.
 */
@Service
public class TicketService {

    public static final Set<String> PRIORITIES = Set.of("P0", "P1", "P2", "P3");
    public static final Set<String> BUG_TYPES = Set.of(
            "FUNCTIONAL", "DATA", "PERFORMANCE", "SECURITY", "COMPATIBILITY", "CONFIG", "OTHER");
    public static final int TITLE_MAX_CHARS = 200;
    public static final int DESCRIPTION_MAX_CHARS = 10000;
    public static final int STACK_LOG_MAX_CHARS = 20000;
    public static final int TRACE_ID_MAX_CHARS = 128;
    public static final int ENVIRONMENT_MAX_CHARS = 64;
    public static final int ACTOR_MAX_CHARS = 64;
    public static final int COMMENT_MAX_CHARS = 2000;
    public static final int REASON_MAX_CHARS = 500;
    public static final int KEYWORD_MAX_CHARS = 100;

    private static final Pattern COMMIT_SHA = Pattern.compile("^[0-9a-fA-F]{7,40}$");
    private static final DateTimeFormatter TICKET_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final int LIST_MAX_PAGE_SIZE = 100;
    private static final int AUDIT_MAX_LIMIT = 200;
    private static final int CREATE_RETRY = 3;

    private final BugTicketMapper ticketMapper;
    private final RepositoryMapper repositoryMapper;
    private final SnapshotMapper snapshotMapper;
    private final TicketInvestigationMapper investigationMapper;
    private final TicketCommentMapper commentMapper;
    private final TicketTextProcessor textProcessor;
    private final TicketAuditService auditService;
    private final TransactionTemplate transactionTemplate;
    private final RepositoryMutationLock repoLock;
    private final TicketMutationLock ticketLock;
    private final BusinessModuleService businessModuleService;
    private final Object ticketNoLock = new Object();

    public TicketService(BugTicketMapper ticketMapper, RepositoryMapper repositoryMapper,
                         SnapshotMapper snapshotMapper, TicketInvestigationMapper investigationMapper,
                         TicketCommentMapper commentMapper, TicketTextProcessor textProcessor,
                         TicketAuditService auditService, PlatformTransactionManager transactionManager,
                         RepositoryMutationLock repoLock, TicketMutationLock ticketLock,
                         BusinessModuleService businessModuleService) {
        this.ticketMapper = ticketMapper;
        this.repositoryMapper = repositoryMapper;
        this.snapshotMapper = snapshotMapper;
        this.investigationMapper = investigationMapper;
        this.commentMapper = commentMapper;
        this.textProcessor = textProcessor;
        this.auditService = auditService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.repoLock = repoLock;
        this.ticketLock = ticketLock;
        this.businessModuleService = businessModuleService;
    }

    public TicketDetailView createTicket(CreateTicketRequest request) {
        return createInternal(request, "HUMAN", null);
    }

    /** Creates an OPEN ticket from an accepted ingest event with an explicit EVENT_INGEST audit actor. */
    public TicketDetailView createTicketFromEvent(CreateTicketRequest request) {
        return createTicketFromEvent(request, null);
    }

    /**
     * The optional fingerprint override preserves the event's canonical business-anomaly fingerprint
     * on the ticket without fabricating Java stack frames.
     */
    public TicketDetailView createTicketFromEvent(CreateTicketRequest request, String errorFingerprintOverride) {
        return createInternal(request, EventTicketRules.TICKET_AUDIT_ACTOR, errorFingerprintOverride);
    }

    private TicketDetailView createInternal(CreateTicketRequest request, String actorType,
                                            String errorFingerprintOverride) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String reporter = textProcessor.requireActor(request.reporter(), "提交人 reporter");
        Long id;
        synchronized (repoLock) {
            ResolvedFields fields = resolveFields(request.repositoryId(), request.snapshotId(), request.commitSha(),
                    request.title(), request.description(), request.priority(), request.bugType(), request.stackLog(),
                    request.traceId(), request.environment(), request.assignee());
            synchronized (ticketNoLock) {
                int attempt = 0;
                while (true) {
                    try {
                        id = transactionTemplate.execute(status -> {
                            BugTicket ticket = new BugTicket();
                            applyFields(ticket, fields);
                            if (errorFingerprintOverride != null && !errorFingerprintOverride.isBlank()) {
                                ticket.setErrorFingerprint(errorFingerprintOverride);
                            }
                            ticket.setTicketNo(nextTicketNo());
                            ticket.setStatus(TicketStateMachine.Status.OPEN.name());
                            ticket.setReporter(reporter);
                            ticket.setLockVersion(0);
                            ticketMapper.insert(ticket);
                            Map<String, Object> detail = detail(
                                    "ticketNo", ticket.getTicketNo(),
                                    "repositoryId", fields.repositoryId(),
                                    "snapshotId", fields.snapshotId(),
                                    "commitSha", fields.commitSha());
                            auditService.record(ticket.getId(), "TICKET", ticket.getId(), "TICKET_CREATED",
                                    null, ticket.getStatus(), actorType, reporter, detail);
                            return ticket.getId();
                        });
                        break;
                    } catch (DuplicateKeyException e) {
                        attempt++;
                        if (attempt >= CREATE_RETRY) {
                            throw new BizException(ErrorCode.TICKET_CONFLICT, "工单号生成冲突，请重试");
                        }
                    }
                }
            }
        }
        return getTicket(id);
    }

    public TicketDetailView updateTicket(Long id, UpdateTicketRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String operator = textProcessor.requireActor(request.operator(), "操作者 operator");
        if (request.lockVersion() != null && request.lockVersion() < 0) {
            throw invalid("参数 lockVersion 不能为负数");
        }
        Long updatedId;
        synchronized (ticketLock) {
            synchronized (repoLock) {
                updatedId = transactionTemplate.execute(status -> {
                    BugTicket existing = requireActive(id);
                    if (!TicketStateMachine.Status.OPEN.name().equals(existing.getStatus())) {
                        throw new BizException(ErrorCode.INVALID_STATE_TRANSITION,
                                "仅 OPEN 状态工单允许编辑，当前状态 " + existing.getStatus() + "（非法状态迁移）");
                    }
                    Long repositoryId = request.repositoryId() == null ? existing.getRepositoryId()
                            : request.repositoryId();
                    if (!repositoryId.equals(existing.getRepositoryId())
                            && businessModuleService.hasLinkedModules(id)) {
                        throw new BizException(ErrorCode.INVALID_PARAMETER,
                                "工单已关联业务模块，不能更改所属仓库；请先解除业务模块关联");
                    }
                    ResolvedFields fields = resolveFields(repositoryId, request.snapshotId(), request.commitSha(),
                            request.title(), request.description(), request.priority(), request.bugType(),
                            request.stackLog(), request.traceId(), request.environment(), request.assignee());
                    BugTicket patch = new BugTicket();
                    patch.setId(existing.getId());
                    applyFields(patch, fields);
                    int currentVersion = existing.getLockVersion() == null ? 0 : existing.getLockVersion();
                    int expectedVersion = request.lockVersion() == null ? currentVersion : request.lockVersion();
                    int rows = ticketMapper.updateOpen(patch, expectedVersion);
                    if (rows != 1) {
                        throw conflictOrTransition(id, TicketStateMachine.Status.OPEN);
                    }
                    Map<String, Object> detail = detail(
                            "repositoryId", fields.repositoryId(),
                            "snapshotId", fields.snapshotId(),
                            "commitSha", fields.commitSha(),
                            "priority", fields.priority(),
                            "bugType", fields.bugType(),
                            "expectedLockVersion", expectedVersion);
                    auditService.record(id, "TICKET", id, "TICKET_UPDATED", "OPEN", "OPEN", "HUMAN", operator,
                            detail);
                    return id;
                });
            }
        }
        return getTicket(updatedId);
    }

    public TicketDetailView getTicket(Long id) {
        BugTicket ticket = requireActive(id);
        RepositoryEntity repository = repositoryMapper.findById(ticket.getRepositoryId());
        RepositorySnapshot snapshot = ticket.getSnapshotId() == null ? null
                : snapshotMapper.findById(ticket.getSnapshotId());
        List<TicketInvestigationView> investigations = investigationMapper.findViewsByTicketId(id);
        List<TicketCommentView> comments = commentMapper.findByTicketId(id).stream()
                .map(TicketService::toCommentView).toList();
        return new TicketDetailView(
                ticket.getId(), ticket.getTicketNo(), ticket.getTitle(), ticket.getDescription(),
                ticket.getPriority(), ticket.getBugType(), ticket.getStatus(),
                ticket.getRepositoryId(), repository == null ? null : repository.getFullName(),
                ticket.getSnapshotId(), ticket.getCommitSha(), ticket.getBranch(),
                snapshot == null ? null : snapshot.getCommitSha(),
                snapshot == null ? null : snapshot.getBranch(),
                ticket.getEnvironment(), ticket.getTraceId(), ticket.getErrorFingerprint(),
                ticket.getStackLog(), ticket.getReporter(), ticket.getAssignee(),
                ticket.getResolutionCode(), ticket.getResolutionSummary(), ticket.getResolvedAt(),
                ticket.getRejectedReason(), ticket.getLockVersion(),
                ticket.getCreatedAt(), ticket.getUpdatedAt(),
                investigations, investigations.isEmpty() ? null : investigations.get(0), comments,
                businessModuleService.listModulesForTicket(id));
    }

    public PageView<TicketSummaryView> listTickets(String status, String priority, String bugType,
                                                   Long repositoryId, String keyword, int page, int size) {
        if (page < 1) {
            throw invalid("参数 page 必须 >= 1");
        }
        if (size < 1 || size > LIST_MAX_PAGE_SIZE) {
            throw invalid("参数 size 必须在 1 到 " + LIST_MAX_PAGE_SIZE + " 之间");
        }
        String statusFilter = blankToNull(status);
        if (statusFilter != null) {
            try {
                TicketStateMachine.Status.valueOf(statusFilter);
            } catch (IllegalArgumentException e) {
                throw invalid("参数 status 不合法：" + statusFilter);
            }
        }
        String priorityFilter = blankToNull(priority);
        if (priorityFilter != null && !PRIORITIES.contains(priorityFilter)) {
            throw invalid("参数 priority 不合法：" + priorityFilter);
        }
        String bugTypeFilter = blankToNull(bugType);
        if (bugTypeFilter != null && !BUG_TYPES.contains(bugTypeFilter)) {
            throw invalid("参数 bugType 不合法：" + bugTypeFilter);
        }
        String keywordFilter = textProcessor.sanitizeSingleLine(keyword, KEYWORD_MAX_CHARS);
        if (keywordFilter != null && keywordFilter.isBlank()) {
            keywordFilter = null;
        }
        long offset = (long) (page - 1) * size;
        long total = ticketMapper.countPage(statusFilter, priorityFilter, bugTypeFilter, repositoryId, keywordFilter);
        List<BugTicket> rows = ticketMapper.findPage(statusFilter, priorityFilter, bugTypeFilter, repositoryId,
                keywordFilter, offset, size);
        Map<Long, String> repoNames = new HashMap<>();
        List<TicketSummaryView> items = rows.stream().map(t -> {
            String repoName = repoNames.computeIfAbsent(t.getRepositoryId(), repoId -> {
                RepositoryEntity repo = repositoryMapper.findById(repoId);
                return repo == null ? null : repo.getFullName();
            });
            return new TicketSummaryView(t.getId(), t.getTicketNo(), t.getTitle(), t.getPriority(), t.getBugType(),
                    t.getStatus(), t.getRepositoryId(), repoName, t.getSnapshotId(), t.getCommitSha(),
                    t.getTraceId(), t.getReporter(), t.getAssignee(), t.getCreatedAt(), t.getUpdatedAt());
        }).toList();
        return PageView.of(items, total, page, size);
    }

    public TicketCommentView addComment(Long ticketId, AddTicketCommentRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String author = textProcessor.requireActor(request.author(), "评论作者 author");
        String content = textProcessor.requireText(request.content(), "评论内容 content", COMMENT_MAX_CHARS);
        return transactionTemplate.execute(status -> {
            BugTicket ticket = requireActive(ticketId);
            TicketComment comment = new TicketComment();
            comment.setTicketId(ticketId);
            comment.setAuthor(author);
            comment.setCommentType("COMMENT");
            comment.setContent(content);
            commentMapper.insert(comment);
            TicketComment saved = commentMapper.findById(comment.getId());
            TicketComment result = saved == null ? comment : saved;
            auditService.record(ticketId, "COMMENT", comment.getId(), "COMMENT_ADDED",
                    ticket.getStatus(), ticket.getStatus(), "HUMAN", author,
                    detail("commentId", comment.getId()));
            return toCommentView(result);
        });
    }

    public List<TicketCommentView> listComments(Long ticketId) {
        requireActive(ticketId);
        return commentMapper.findByTicketId(ticketId).stream().map(TicketService::toCommentView).toList();
    }

    public List<TicketAuditView> listAudits(Long ticketId, int limit) {
        if (limit < 1 || limit > AUDIT_MAX_LIMIT) {
            throw invalid("参数 limit 必须在 1 到 " + AUDIT_MAX_LIMIT + " 之间");
        }
        requireActive(ticketId);
        return auditService.list(ticketId, limit);
    }

    BugTicket requireActive(Long ticketId) {
        if (ticketId == null) {
            throw new BizException(ErrorCode.TICKET_NOT_FOUND, "工单不存在");
        }
        BugTicket ticket = ticketMapper.findById(ticketId);
        if (ticket == null || ticket.getDeletedAt() != null) {
            throw new BizException(ErrorCode.TICKET_NOT_FOUND, "工单不存在");
        }
        return ticket;
    }

    BizException conflictOrTransition(Long ticketId, TicketStateMachine.Status expectedStatus) {
        BugTicket now = ticketMapper.findById(ticketId);
        if (now == null || now.getDeletedAt() != null) {
            return new BizException(ErrorCode.TICKET_NOT_FOUND, "工单不存在");
        }
        if (!expectedStatus.name().equals(now.getStatus())) {
            return new BizException(ErrorCode.INVALID_STATE_TRANSITION,
                    "工单状态已变更为 " + now.getStatus() + "，无法执行该操作（非法状态迁移）");
        }
        return new BizException(ErrorCode.TICKET_CONFLICT, "工单已被其他操作修改，请刷新后重试");
    }

    private ResolvedFields resolveFields(Long repositoryId, Long snapshotId, String rawCommitSha, String rawTitle,
                                         String rawDescription, String rawPriority, String rawBugType,
                                         String rawStackLog, String rawTraceId, String rawEnvironment,
                                         String rawAssignee) {
        if (repositoryId == null) {
            throw invalid("参数 repositoryId 不能为空");
        }
        RepositoryEntity repository = repositoryMapper.findById(repositoryId);
        if (repository == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "仓库不存在");
        }
        String priority = rawPriority == null ? null : rawPriority.trim();
        if (priority == null || !PRIORITIES.contains(priority)) {
            throw invalid("参数 priority 必须是 P0/P1/P2/P3 之一");
        }
        String bugType = rawBugType == null ? null : rawBugType.trim();
        if (bugType == null || !BUG_TYPES.contains(bugType)) {
            throw invalid("参数 bugType 不合法，可选值：" + String.join("/", BUG_TYPES));
        }
        String title = textProcessor.requireText(rawTitle, "标题 title", TITLE_MAX_CHARS);
        String description = textProcessor.requireText(rawDescription, "描述 description", DESCRIPTION_MAX_CHARS);
        String stackLog = textProcessor.optionalMultiLine(rawStackLog, "堆栈日志 stackLog", STACK_LOG_MAX_CHARS);
        String traceId = textProcessor.optionalSingleLine(rawTraceId, "TraceId", TRACE_ID_MAX_CHARS);
        String environment = textProcessor.optionalSingleLine(rawEnvironment, "环境 environment",
                ENVIRONMENT_MAX_CHARS);
        String assignee = textProcessor.optionalSingleLine(rawAssignee, "负责人 assignee", ACTOR_MAX_CHARS);
        String errorFingerprint = stackLog == null ? null : textProcessor.fingerprint(stackLog);

        Long resolvedSnapshotId = null;
        String resolvedCommitSha = null;
        String resolvedBranch = null;
        if (snapshotId != null) {
            RepositorySnapshot snapshot = snapshotMapper.findById(snapshotId);
            if (snapshot == null || !repositoryId.equals(snapshot.getRepositoryId())) {
                throw invalid("快照不存在或不属于所选仓库");
            }
            resolvedSnapshotId = snapshot.getId();
            resolvedCommitSha = snapshot.getCommitSha();
            resolvedBranch = snapshot.getBranch();
        } else if (rawCommitSha != null && !rawCommitSha.isBlank()) {
            String commitInput = rawCommitSha.trim();
            if (!COMMIT_SHA.matcher(commitInput).matches()) {
                throw invalid("参数 commitSha 必须是 7-40 位十六进制 Commit 前缀");
            }
            String prefix = commitInput.toLowerCase();
            List<RepositorySnapshot> matches = snapshotMapper.findByRepositoryIdAndCommitPrefix(repositoryId, prefix);
            if (matches.size() > 1) {
                throw invalid("Commit 前缀匹配到多个快照，请提供更长前缀或直接选择快照");
            }
            if (matches.size() == 1) {
                RepositorySnapshot snapshot = matches.get(0);
                resolvedSnapshotId = snapshot.getId();
                resolvedCommitSha = snapshot.getCommitSha();
                resolvedBranch = snapshot.getBranch();
            } else {
                resolvedCommitSha = prefix;
            }
        }
        return new ResolvedFields(title, description, priority, bugType, traceId, environment, stackLog,
                assignee, repositoryId, resolvedSnapshotId, resolvedCommitSha, resolvedBranch, errorFingerprint);
    }

    private static void applyFields(BugTicket ticket, ResolvedFields fields) {
        ticket.setTitle(fields.title());
        ticket.setDescription(fields.description());
        ticket.setPriority(fields.priority());
        ticket.setBugType(fields.bugType());
        ticket.setTraceId(fields.traceId());
        ticket.setEnvironment(fields.environment());
        ticket.setStackLog(fields.stackLog());
        ticket.setAssignee(fields.assignee());
        ticket.setRepositoryId(fields.repositoryId());
        ticket.setSnapshotId(fields.snapshotId());
        ticket.setCommitSha(fields.commitSha());
        ticket.setBranch(fields.branch());
        ticket.setErrorFingerprint(fields.errorFingerprint());
    }

    private String nextTicketNo() {
        String prefix = "BUG-" + LocalDate.now().format(TICKET_DATE) + "-";
        String max = ticketMapper.findMaxTicketNoByPrefix(prefix);
        long next = 1;
        if (max != null && max.length() > prefix.length()) {
            try {
                next = Long.parseLong(max.substring(prefix.length())) + 1;
            } catch (NumberFormatException ignored) {
                next = 1;
            }
        }
        return String.format("%s%04d", prefix, next);
    }

    private static TicketCommentView toCommentView(TicketComment c) {
        return new TicketCommentView(c.getId(), c.getTicketId(), c.getAuthor(), c.getCommentType(),
                c.getContent(), c.getCreatedAt());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    static Map<String, Object> detail(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_PARAMETER, message);
    }

    private record ResolvedFields(String title, String description, String priority, String bugType,
                                  String traceId, String environment, String stackLog, String assignee,
                                  Long repositoryId, Long snapshotId, String commitSha, String branch,
                                  String errorFingerprint) {
    }
}
