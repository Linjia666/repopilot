package com.lin.repopilot.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.KnowledgeEntryMapper;
import com.lin.repopilot.mapper.KnowledgeRefMapper;
import com.lin.repopilot.mapper.PatchSuggestionMapper;
import com.lin.repopilot.mapper.PatchValidationMapper;
import com.lin.repopilot.mapper.RepositoryMapper;
import com.lin.repopilot.mapper.TestQualitySummaryMapper;
import com.lin.repopilot.mapper.TicketCommentMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.mapper.TicketPatchDeliveryMapper;
import com.lin.repopilot.mapper.TicketPatchReviewMapper;
import com.lin.repopilot.model.dto.InvestigationReport;
import com.lin.repopilot.model.dto.KnowledgeEntryView;
import com.lin.repopilot.model.dto.KnowledgeRefView;
import com.lin.repopilot.model.dto.KnowledgeSearchResultView;
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.model.dto.PublishKnowledgeRequest;
import com.lin.repopilot.model.dto.RootCauseHypothesis;
import com.lin.repopilot.model.dto.SimilarKnowledgeItemView;
import com.lin.repopilot.model.dto.SimilarKnowledgeView;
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
import com.lin.repopilot.service.KnowledgeKeywordExtractor.MatchScore;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Phase 11 knowledge distillation. RESOLVED tickets produce DRAFT entries that a human edits and
 * explicitly publishes; only PUBLISHED entries are ever returned by similarity/public search.
 * Knowledge is reference material for humans only: nothing here is wired into investigation
 * prompts, evidence validation or the investigation toolbox, and no LLM is called anywhere here.
 * Local operator fields (editedBy / publishedBy) are local labels, not authenticated identities.
 */
@Service
public class KnowledgeService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeService.class);

    public static final String STATUS_DRAFT = "DRAFT";
    public static final String STATUS_PUBLISHED = "PUBLISHED";

    public static final String REF_TASK = "INVESTIGATION_TASK";
    public static final String REF_PATCH_SUGGESTION = "PATCH_SUGGESTION";
    public static final String REF_PATCH_VALIDATION = "PATCH_VALIDATION";
    public static final String REF_PATCH_REVIEW = "PATCH_REVIEW";
    public static final String REF_PATCH_DELIVERY = "PATCH_DELIVERY";
    public static final String REF_TEST_QUALITY = "TEST_QUALITY_SUMMARY";
    public static final String REF_G1_COMMENT = "G1_COMMENT";

    public static final int TITLE_MAX_CHARS = 200;
    public static final int SUMMARY_MAX_CHARS = 4000;
    public static final int REF_LABEL_MAX_CHARS = 500;
    public static final int LIST_KEYWORD_MAX_CHARS = 100;
    public static final int PUBLIC_KEYWORD_RAW_MAX_CHARS = 500;
    public static final int LIST_MAX_PAGE_SIZE = 100;
    public static final int SIMILAR_MAX_LIMIT = 20;
    private static final int EXCERPT_MAX_CHARS = 300;
    private static final int CANDIDATE_LIMIT = 200;
    private static final int MAX_RATIONALES = 10;
    private static final Pattern FINGERPRINT_PATTERN = Pattern.compile("^[0-9a-f]{64}$");

    private final KnowledgeEntryMapper entryMapper;
    private final KnowledgeRefMapper refMapper;
    private final BugTicketMapper ticketMapper;
    private final RepositoryMapper repositoryMapper;
    private final InvestigationTaskMapper taskMapper;
    private final TicketInvestigationMapper investigationMapper;
    private final PatchSuggestionMapper patchMapper;
    private final PatchValidationMapper validationMapper;
    private final TicketPatchReviewMapper reviewMapper;
    private final TicketPatchDeliveryMapper deliveryMapper;
    private final TestQualitySummaryMapper testQualityMapper;
    private final TicketCommentMapper commentMapper;
    private final TicketAuditService auditService;
    private final TicketTextProcessor textProcessor;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final TicketMutationLock ticketLock;

    public KnowledgeService(KnowledgeEntryMapper entryMapper, KnowledgeRefMapper refMapper,
                            BugTicketMapper ticketMapper, RepositoryMapper repositoryMapper,
                            InvestigationTaskMapper taskMapper, TicketInvestigationMapper investigationMapper,
                            PatchSuggestionMapper patchMapper, PatchValidationMapper validationMapper,
                            TicketPatchReviewMapper reviewMapper, TicketPatchDeliveryMapper deliveryMapper,
                            TestQualitySummaryMapper testQualityMapper, TicketCommentMapper commentMapper,
                            TicketAuditService auditService, TicketTextProcessor textProcessor,
                            ObjectMapper objectMapper, PlatformTransactionManager transactionManager,
                            TicketMutationLock ticketLock) {
        this.entryMapper = entryMapper;
        this.refMapper = refMapper;
        this.ticketMapper = ticketMapper;
        this.repositoryMapper = repositoryMapper;
        this.taskMapper = taskMapper;
        this.investigationMapper = investigationMapper;
        this.patchMapper = patchMapper;
        this.validationMapper = validationMapper;
        this.reviewMapper = reviewMapper;
        this.deliveryMapper = deliveryMapper;
        this.testQualityMapper = testQualityMapper;
        this.commentMapper = commentMapper;
        this.auditService = auditService;
        this.textProcessor = textProcessor;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.ticketLock = ticketLock;
    }

    /**
     * Idempotently creates the DRAFT knowledge entry for a RESOLVED ticket, or returns the existing
     * entry untouched (human edits and PUBLISHED state are never overwritten). Non-RESOLVED tickets
     * are rejected with 409 KNOWLEDGE_TICKET_NOT_RESOLVED.
     */
    public KnowledgeEntryView ensureDraftFromResolvedTicket(Long ticketId) {
        synchronized (ticketLock) {
            BugTicket ticket = requireTicket(ticketId);
            if (!TicketStateMachine.Status.RESOLVED.name().equals(ticket.getStatus())) {
                throw new BizException(ErrorCode.KNOWLEDGE_TICKET_NOT_RESOLVED,
                        "工单当前状态 " + ticket.getStatus() + " 不是 RESOLVED，不能生成知识草稿");
            }
            KnowledgeEntry existing = entryMapper.findBySourceTicketId(ticketId);
            if (existing != null) {
                return viewWithLookups(existing, refMapper.findByKnowledgeId(existing.getId()));
            }
            try {
                return transactionTemplate.execute(status -> {
                    KnowledgeEntry again = entryMapper.findBySourceTicketId(ticketId);
                    if (again != null) {
                        return viewWithLookups(again, refMapper.findByKnowledgeId(again.getId()));
                    }
                    DraftData draft = buildDraft(ticket);
                    KnowledgeEntry entry = draft.entry();
                    entryMapper.insert(entry);
                    if (entry.getId() == null) {
                        throw new BizException(ErrorCode.INTERNAL_ERROR, "知识条目写入失败");
                    }
                    List<KnowledgeRef> refs = draft.refs();
                    for (KnowledgeRef ref : refs) {
                        ref.setKnowledgeId(entry.getId());
                    }
                    if (!refs.isEmpty()) {
                        refMapper.insertBatch(refs);
                    }
                    Map<String, Object> detail = new LinkedHashMap<>();
                    detail.put("knowledgeEntryId", entry.getId());
                    detail.put("sourceTicketId", ticketId);
                    detail.put("refCount", refs.size());
                    auditService.record(ticketId, "KNOWLEDGE_ENTRY", entry.getId(), "KNOWLEDGE_DRAFT_CREATED",
                            null, STATUS_DRAFT, "SYSTEM", "knowledge-service", detail);
                    RepositoryEntity repo = repositoryMapper.findById(ticket.getRepositoryId());
                    return toView(entry, refs, ticket, repo);
                });
            } catch (DuplicateKeyException e) {
                // Another request/instance created the draft concurrently: return it untouched.
                KnowledgeEntry concurrent = entryMapper.findBySourceTicketId(ticketId);
                if (concurrent != null) {
                    return viewWithLookups(concurrent, refMapper.findByKnowledgeId(concurrent.getId()));
                }
                throw e;
            }
        }
    }

    public KnowledgeEntryView getById(Long id) {
        KnowledgeEntry entry = entryMapper.findById(id);
        if (entry == null) {
            throw new BizException(ErrorCode.KNOWLEDGE_ENTRY_NOT_FOUND, "知识条目不存在：" + id);
        }
        return viewWithLookups(entry, refMapper.findByKnowledgeId(id));
    }

    /** Management list: the only endpoint that can list DRAFT entries (for human editing). */
    public PageView<KnowledgeEntryView> listManagement(String status, Long repositoryId, String keyword,
                                                       int page, int size) {
        if (page < 1) {
            throw invalid("参数 page 必须 >= 1");
        }
        if (size < 1 || size > LIST_MAX_PAGE_SIZE) {
            throw invalid("参数 size 必须在 1 到 " + LIST_MAX_PAGE_SIZE + " 之间");
        }
        String statusFilter = null;
        if (status != null && !status.isBlank()) {
            statusFilter = status.trim().toUpperCase(Locale.ROOT);
            if (!STATUS_DRAFT.equals(statusFilter) && !STATUS_PUBLISHED.equals(statusFilter)) {
                throw invalid("参数 status 只能是 DRAFT 或 PUBLISHED");
            }
        }
        String keywordFilter = textProcessor.optionalSingleLine(keyword, "参数 keyword", LIST_KEYWORD_MAX_CHARS);
        long total = entryMapper.countPage(statusFilter, repositoryId, keywordFilter);
        long offset = (long) (page - 1) * size;
        List<KnowledgeEntry> rows = entryMapper.findPage(statusFilter, repositoryId, keywordFilter, offset, size);
        if (rows == null || rows.isEmpty()) {
            return PageView.of(List.of(), total, page, size);
        }
        List<Long> ids = rows.stream().map(KnowledgeEntry::getId).toList();
        List<KnowledgeRef> allRefs = refMapper.findByKnowledgeIds(ids);
        Map<Long, List<KnowledgeRef>> refsByEntry = groupRefs(allRefs);
        List<KnowledgeEntryView> views = rows.stream()
                .map(e -> viewWithLookups(e, refsByEntry.getOrDefault(e.getId(), List.of())))
                .toList();
        return PageView.of(views, total, page, size);
    }

    /** Public reference search: SQL and service both force status = PUBLISHED. */
    public KnowledgeSearchResultView searchPublished(String keyword, String errorFingerprint,
                                                     Long repositoryId, int limit) {
        validateLimit(limit);
        String fp = normalizeExplicitFingerprint(errorFingerprint);
        List<String> keywords = extractExplicitKeywords(keyword);
        if (fp == null && keywords.isEmpty()) {
            return new KnowledgeSearchResultView(false, null, 0, List.of(), List.of());
        }
        List<KnowledgeEntry> candidates = entryMapper.searchPublishedCandidates(repositoryId, null, fp, keywords,
                CANDIDATE_LIMIT);
        List<ScoredEntry> scored = scoreAndSort(candidates, fp, keywords, limit);
        List<KnowledgeEntryView> views = toViewsWithRefs(scored);
        return new KnowledgeSearchResultView(fp != null, fp, keywords.size(), keywords, views);
    }

    /**
     * Similar published knowledge for one ticket: strictly same repository, excludes the ticket
     * itself, requires fingerprint equality or at least one keyword hit, and returns an empty list
     * when neither exists (never pads with unrelated entries).
     */
    public SimilarKnowledgeView similarForTicket(Long ticketId, int limit) {
        validateLimit(limit);
        BugTicket ticket = requireTicket(ticketId);
        String fp = ticket.getErrorFingerprint();
        if (fp != null) {
            fp = fp.trim().toLowerCase(Locale.ROOT);
            if (fp.isEmpty()) {
                fp = null;
            }
        }
        // Historical tickets may predate input redaction: redact again before keywords are echoed
        // back to the UI so no raw credential can ever leave through query metadata.
        List<String> keywords = KnowledgeKeywordExtractor.extract(
                redactForKeywords(ticket.getTitle()) + " " + redactForKeywords(ticket.getDescription()));
        if (fp == null && keywords.isEmpty()) {
            return new SimilarKnowledgeView(ticketId, false, null, 0, List.of(), List.of());
        }
        List<KnowledgeEntry> candidates = entryMapper.searchPublishedCandidates(ticket.getRepositoryId(), ticketId,
                fp, keywords, CANDIDATE_LIMIT);
        List<ScoredEntry> scored = scoreAndSort(candidates, fp, keywords, limit);
        Map<Long, BugTicket> sourceTickets = new HashMap<>();
        List<SimilarKnowledgeItemView> items = new ArrayList<>();
        for (ScoredEntry scoredEntry : scored) {
            KnowledgeEntry e = scoredEntry.entry();
            BugTicket source = sourceTickets.computeIfAbsent(e.getSourceTicketId(), id -> ticketMapper.findById(id));
            items.add(new SimilarKnowledgeItemView(
                    e.getId(), e.getTitle(), e.getSourceTicketId(), source == null ? null : source.getTicketNo(),
                    e.getErrorFingerprint(), scoredEntry.score().matchType(),
                    scoredEntry.score().fingerprintMatched(), scoredEntry.score().matchedKeywords(),
                    scoredEntry.score().keywordScore(),
                    excerpt(e.getRootCause()), excerpt(e.getFixSummary()), excerpt(e.getVerificationSummary()),
                    e.getPublishedBy(), e.getPublishedAt()));
        }
        return new SimilarKnowledgeView(ticketId, fp != null, fp, keywords.size(), keywords, items);
    }

    /** Edits a DRAFT entry with optimistic lock; PUBLISHED entries are immutable here. */
    public KnowledgeEntryView updateDraft(Long id, UpdateKnowledgeRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        if (request.lockVersion() == null) {
            throw invalid("lockVersion 不能为空");
        }
        String editedBy = textProcessor.requireActor(request.editedBy(), "编辑人 editedBy");
        boolean[] newRedaction = {false};
        String title = textProcessor.requireText(request.title(), "标题 title", TITLE_MAX_CHARS);
        String rootCause = textProcessor.requireText(request.rootCause(), "根因 rootCause", SUMMARY_MAX_CHARS);
        String fixSummary = textProcessor.requireText(request.fixSummary(), "修复摘要 fixSummary", SUMMARY_MAX_CHARS);
        String verificationSummary = textProcessor.requireText(request.verificationSummary(),
                "验证结论 verificationSummary", SUMMARY_MAX_CHARS);
        newRedaction[0] = textProcessor.containsRedactableSecret(request.title())
                || textProcessor.containsRedactableSecret(request.rootCause())
                || textProcessor.containsRedactableSecret(request.fixSummary())
                || textProcessor.containsRedactableSecret(request.verificationSummary());
        synchronized (ticketLock) {
            return transactionTemplate.execute(status -> {
                KnowledgeEntry entry = requireEntry(id);
                if (!STATUS_DRAFT.equals(entry.getStatus())) {
                    throw new BizException(ErrorCode.KNOWLEDGE_STATE_INVALID, "已发布知识不可编辑，仅 DRAFT 草稿可编辑");
                }
                int expectedLock = request.lockVersion();
                if (entry.getLockVersion() == null || entry.getLockVersion() != expectedLock) {
                    throw new BizException(ErrorCode.KNOWLEDGE_CONFLICT, "知识条目已被修改（版本冲突），请刷新后重试");
                }
                entry.setTitle(title);
                entry.setRootCause(rootCause);
                entry.setFixSummary(fixSummary);
                entry.setVerificationSummary(verificationSummary);
                entry.setRedactionApplied(Boolean.TRUE.equals(entry.getRedactionApplied()) || newRedaction[0]);
                entry.setEditedBy(editedBy);
                entry.setUpdatedAt(LocalDateTime.now());
                int rows = entryMapper.updateDraft(entry, expectedLock);
                if (rows != 1) {
                    KnowledgeEntry latest = requireEntry(id);
                    if (!STATUS_DRAFT.equals(latest.getStatus())) {
                        throw new BizException(ErrorCode.KNOWLEDGE_STATE_INVALID, "已发布知识不可编辑，仅 DRAFT 草稿可编辑");
                    }
                    throw new BizException(ErrorCode.KNOWLEDGE_CONFLICT, "知识条目已被修改（版本冲突），请刷新后重试");
                }
                entry.setLockVersion(expectedLock + 1);
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("knowledgeEntryId", entry.getId());
                detail.put("title", entry.getTitle());
                detail.put("redactionApplied", entry.getRedactionApplied());
                auditService.record(entry.getSourceTicketId(), "KNOWLEDGE_ENTRY", entry.getId(), "KNOWLEDGE_UPDATED",
                        STATUS_DRAFT, STATUS_DRAFT, "HUMAN", editedBy, detail);
                return viewWithLookups(entry, refMapper.findByKnowledgeId(id));
            });
        }
    }

    /** Publishes a DRAFT entry: re-checks required fields, re-checks redaction and writes an audit. */
    public KnowledgeEntryView publish(Long id, PublishKnowledgeRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        if (request.lockVersion() == null) {
            throw invalid("lockVersion 不能为空");
        }
        String operator = textProcessor.requireActor(request.operator(), "发布人 operator");
        synchronized (ticketLock) {
            return transactionTemplate.execute(status -> {
                KnowledgeEntry entry = requireEntry(id);
                if (!STATUS_DRAFT.equals(entry.getStatus())) {
                    throw new BizException(ErrorCode.KNOWLEDGE_STATE_INVALID, "知识条目已发布，不能重复发布");
                }
                int expectedLock = request.lockVersion();
                if (entry.getLockVersion() == null || entry.getLockVersion() != expectedLock) {
                    throw new BizException(ErrorCode.KNOWLEDGE_CONFLICT, "知识条目已被修改（版本冲突），请刷新后重试");
                }
                if (isBlank(entry.getTitle()) || isBlank(entry.getRootCause())
                        || isBlank(entry.getFixSummary()) || isBlank(entry.getVerificationSummary())) {
                    throw invalid("发布前必须填写标题、根因、修复摘要与验证结论");
                }
                // Defence in depth: content written before this phase or bypassing sanitization must
                // never be published with an unmasked credential.
                if (containsUnmaskedSecret(entry)) {
                    throw invalid("发布前脱敏校验未通过：内容中仍检测到未脱敏敏感信息，请重新编辑保存后再发布");
                }
                LocalDateTime now = LocalDateTime.now();
                entry.setStatus(STATUS_PUBLISHED);
                entry.setPublishedBy(operator);
                entry.setPublishedAt(now);
                entry.setUpdatedAt(now);
                int rows = entryMapper.publish(entry, expectedLock);
                if (rows != 1) {
                    KnowledgeEntry latest = requireEntry(id);
                    if (!STATUS_DRAFT.equals(latest.getStatus())) {
                        throw new BizException(ErrorCode.KNOWLEDGE_STATE_INVALID, "知识条目已发布，不能重复发布");
                    }
                    throw new BizException(ErrorCode.KNOWLEDGE_CONFLICT, "知识条目已被修改（版本冲突），请刷新后重试");
                }
                entry.setLockVersion(expectedLock + 1);
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("knowledgeEntryId", entry.getId());
                detail.put("sourceTicketId", entry.getSourceTicketId());
                detail.put("title", entry.getTitle());
                auditService.record(entry.getSourceTicketId(), "KNOWLEDGE_ENTRY", entry.getId(), "KNOWLEDGE_PUBLISHED",
                        STATUS_DRAFT, STATUS_PUBLISHED, "HUMAN", operator, detail);
                return viewWithLookups(entry, refMapper.findByKnowledgeId(id));
            });
        }
    }

    private boolean containsUnmaskedSecret(KnowledgeEntry entry) {
        return redactionWouldChange(entry.getTitle()) || redactionWouldChange(entry.getRootCause())
                || redactionWouldChange(entry.getFixSummary()) || redactionWouldChange(entry.getVerificationSummary());
    }

    private boolean redactionWouldChange(String value) {
        if (value == null) {
            return false;
        }
        String rechecked = textProcessor.redactStored(value);
        return rechecked != null && !rechecked.equals(value);
    }

    private List<ScoredEntry> scoreAndSort(List<KnowledgeEntry> candidates, String fp, List<String> keywords,
                                           int limit) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        List<ScoredEntry> scored = new ArrayList<>();
        for (KnowledgeEntry e : candidates) {
            if (e == null || !STATUS_PUBLISHED.equals(e.getStatus())) {
                continue;
            }
            MatchScore score = KnowledgeKeywordExtractor.score(fp, keywords, e.getErrorFingerprint(), e.getTitle(),
                    e.getRootCause(), e.getFixSummary(), e.getVerificationSummary());
            if (score.eligible()) {
                scored.add(new ScoredEntry(e, score));
            }
        }
        scored.sort(Comparator
                .comparing((ScoredEntry s) -> s.score().fingerprintMatched() ? 0 : 1)
                .thenComparing(s -> -s.score().keywordScore())
                .thenComparing(s -> s.entry().getPublishedAt(),
                        Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(s -> s.entry().getId() == null ? Long.MIN_VALUE : -s.entry().getId()));
        return scored.size() > limit ? new ArrayList<>(scored.subList(0, limit)) : scored;
    }

    private List<KnowledgeEntryView> toViewsWithRefs(List<ScoredEntry> scored) {
        if (scored.isEmpty()) {
            return List.of();
        }
        List<Long> ids = scored.stream().map(s -> s.entry().getId()).toList();
        Map<Long, List<KnowledgeRef>> refsByEntry = groupRefs(refMapper.findByKnowledgeIds(ids));
        return scored.stream()
                .map(s -> viewWithLookups(s.entry(), refsByEntry.getOrDefault(s.entry().getId(), List.of())))
                .toList();
    }

    private DraftData buildDraft(BugTicket ticket) {
        boolean[] redaction = {false};
        Long ticketId = ticket.getId();
        TicketInvestigation relation = investigationMapper.findLatestByTicketId(ticketId);
        Long taskId = relation == null ? null : relation.getInvestigationTaskId();
        InvestigationTask task = taskId == null ? null : taskMapper.findById(taskId);
        TicketPatchDelivery delivery = deliveryMapper.findLatestByTicketId(ticketId);
        PatchSuggestion patch = delivery == null ? null : patchMapper.findById(delivery.getPatchSuggestionId());
        PatchValidation validation = delivery == null ? null
                : validationMapper.findById(delivery.getPatchValidationId());
        TestQualitySummary testQuality = delivery == null ? null
                : testQualityMapper.findByValidationId(delivery.getPatchValidationId());
        TicketPatchReview review = delivery == null || delivery.getReviewId() == null ? null
                : reviewMapper.findById(delivery.getReviewId());

        InvestigationReport report = parseReport(investigationMapper.findLatestConcludedReportJson(ticketId), ticketId);
        TicketComment g1Comment = findLatestG1Comment(ticketId);

        String title = sanitizeForStorage(ticket.getTitle(), TITLE_MAX_CHARS, redaction);
        if (title.isEmpty()) {
            title = "工单 " + ticket.getTicketNo() + " 知识草稿";
        }
        String rootCause = sanitizeForStorage(buildRootCause(report, g1Comment), SUMMARY_MAX_CHARS, redaction);
        String fixSummary = sanitizeForStorage(buildFixSummary(delivery, patch), SUMMARY_MAX_CHARS, redaction);
        String verificationSummary = sanitizeForStorage(
                buildVerificationSummary(delivery, validation, testQuality), SUMMARY_MAX_CHARS, redaction);

        List<KnowledgeRef> refs = new ArrayList<>();
        if (taskId != null) {
            String taskLabel = "调查任务 #" + taskId + (task == null ? ""
                    : "（" + nullToDash(task.getModelName()) + " / " + nullToDash(task.getStatus()) + "）");
            addRef(refs, REF_TASK, taskId, taskLabel, redaction);
        }
        if (delivery != null) {
            String patchLabel = "补丁 v" + delivery.getPatchVersion() + (patch == null || isBlank(patch.getModelName())
                    ? "" : "（来源：" + patch.getModelName() + "）");
            addRef(refs, REF_PATCH_SUGGESTION, delivery.getPatchSuggestionId(), patchLabel, redaction);
            addRef(refs, REF_PATCH_VALIDATION, delivery.getPatchValidationId(),
                    "沙箱验证 #" + delivery.getPatchValidationId()
                            + (validation == null ? "" : "（" + validation.getStatus() + "）"), redaction);
            if (delivery.getReviewId() != null) {
                addRef(refs, REF_PATCH_REVIEW, delivery.getReviewId(), "补丁审核 #" + delivery.getReviewId()
                        + (review == null ? "" : "（" + review.getDecision() + "）"), redaction);
            }
            if (delivery.getId() != null) {
                addRef(refs, REF_PATCH_DELIVERY, delivery.getId(),
                        "交付记录 #" + delivery.getId() + "（" + nullToDash(delivery.getFilename()) + "）", redaction);
            }
            if (testQuality != null && testQuality.getId() != null) {
                addRef(refs, REF_TEST_QUALITY, testQuality.getId(),
                        "测试质量 #" + testQuality.getId() + "（" + nullToDash(testQuality.getTestVerdict()) + "）",
                        redaction);
            }
        }
        if (g1Comment != null && g1Comment.getId() != null) {
            addRef(refs, REF_G1_COMMENT, g1Comment.getId(), "根因确认评论 #" + g1Comment.getId(), redaction);
        }

        KnowledgeEntry entry = new KnowledgeEntry();
        entry.setSourceTicketId(ticketId);
        entry.setSourceTaskId(taskId);
        entry.setRepositoryId(ticket.getRepositoryId());
        entry.setErrorFingerprint(normalizeStoredFingerprint(ticket.getErrorFingerprint()));
        entry.setTitle(title);
        entry.setRootCause(rootCause);
        entry.setFixSummary(fixSummary);
        entry.setVerificationSummary(verificationSummary);
        entry.setStatus(STATUS_DRAFT);
        entry.setRedactionApplied(redaction[0]);
        entry.setLockVersion(0);
        LocalDateTime now = LocalDateTime.now();
        entry.setCreatedAt(now);
        entry.setUpdatedAt(now);
        return new DraftData(entry, refs);
    }

    private InvestigationReport parseReport(String reportJson, Long ticketId) {
        if (isBlank(reportJson)) {
            return null;
        }
        try {
            return objectMapper.readValue(reportJson, InvestigationReport.class);
        } catch (Exception e) {
            log.warn("Knowledge draft ignored unparsable investigation report for ticket {}", ticketId);
            return null;
        }
    }

    private TicketComment findLatestG1Comment(Long ticketId) {
        List<TicketComment> comments = commentMapper.findByTicketId(ticketId);
        if (comments == null) {
            return null;
        }
        TicketComment latest = null;
        for (TicketComment comment : comments) {
            if (comment != null && "ROOT_CAUSE_CONFIRM".equals(comment.getCommentType())
                    && !isBlank(comment.getContent())) {
                latest = comment;
            }
        }
        return latest;
    }

    private String buildRootCause(InvestigationReport report, TicketComment g1Comment) {
        StringBuilder sb = new StringBuilder();
        if (report != null) {
            if (!isBlank(report.problemRestatement())) {
                sb.append("问题重述：").append(report.problemRestatement().trim()).append('\n');
            }
            List<RootCauseHypothesis> hypotheses = report.rootCauseHypotheses();
            if (hypotheses != null && !hypotheses.isEmpty()) {
                sb.append("根因假设：\n");
                int count = 0;
                for (RootCauseHypothesis h : hypotheses) {
                    if (h == null || isBlank(h.hypothesis())) {
                        continue;
                    }
                    if (count++ >= 5) {
                        break;
                    }
                    sb.append("- [").append(isBlank(h.confidence()) ? "UNKNOWN" : h.confidence()).append("] ")
                            .append(h.hypothesis().trim()).append('\n');
                }
            }
        }
        if (g1Comment != null && !isBlank(g1Comment.getContent())) {
            sb.append("根因确认补充：").append(g1Comment.getContent().trim());
        }
        return sb.toString().trim();
    }

    private String buildFixSummary(TicketPatchDelivery delivery, PatchSuggestion patch) {
        if (delivery == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("交付补丁：v").append(delivery.getPatchVersion());
        if (patch != null && !isBlank(patch.getModelName())) {
            sb.append("（来源：").append(patch.getModelName()).append("）");
        }
        sb.append("，关联沙箱验证 #").append(delivery.getPatchValidationId()).append('\n');
        List<String> rationales = extractEditRationales(patch == null ? null : patch.getEditsJson());
        if (!rationales.isEmpty()) {
            sb.append("修复要点：\n");
            for (String rationale : rationales) {
                sb.append("- ").append(rationale).append('\n');
            }
        } else {
            List<String> files = extractFilesChanged(patch == null ? null : patch.getValidationJson());
            if (!files.isEmpty()) {
                sb.append("涉及文件：\n");
                for (String file : files) {
                    sb.append("- ").append(file).append('\n');
                }
            }
        }
        return sb.toString().trim();
    }

    private List<String> extractEditRationales(String editsJson) {
        if (isBlank(editsJson)) {
            return List.of();
        }
        try {
            JsonNode root = objectMapper.readTree(editsJson);
            JsonNode edits = root == null ? null : root.path("edits");
            if (edits == null || !edits.isArray()) {
                return List.of();
            }
            List<String> rationales = new ArrayList<>();
            for (JsonNode edit : edits) {
                String rationale = edit.path("rationale").asText(null);
                if (!isBlank(rationale)) {
                    rationales.add(rationale.trim());
                    if (rationales.size() >= MAX_RATIONALES) {
                        break;
                    }
                }
            }
            return rationales;
        } catch (Exception e) {
            return List.of();
        }
    }

    private List<String> extractFilesChanged(String validationJson) {
        if (isBlank(validationJson)) {
            return List.of();
        }
        try {
            JsonNode root = objectMapper.readTree(validationJson);
            JsonNode files = root == null ? null : root.path("filesChanged");
            if (files == null || !files.isArray()) {
                return List.of();
            }
            List<String> paths = new ArrayList<>();
            for (JsonNode file : files) {
                String path = file.asText(null);
                if (!isBlank(path)) {
                    paths.add(path.trim());
                    if (paths.size() >= MAX_RATIONALES) {
                        break;
                    }
                }
            }
            return paths;
        } catch (Exception e) {
            return List.of();
        }
    }

    private String buildVerificationSummary(TicketPatchDelivery delivery, PatchValidation validation,
                                            TestQualitySummary testQuality) {
        if (delivery == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (validation == null) {
            sb.append("沙箱验证：记录缺失");
        } else {
            sb.append("沙箱验证：").append(nullToDash(validation.getStatus()));
            if (validation.getExitCode() != null) {
                sb.append("（退出码 ").append(validation.getExitCode()).append("）");
            }
        }
        sb.append('\n');
        if (testQuality == null) {
            sb.append("测试质量：NOT_AVAILABLE（无测试质量摘要，未据此判定通过）");
        } else if ("NOT_AVAILABLE".equals(testQuality.getReportStatus())) {
            sb.append("测试质量：NOT_AVAILABLE（")
                    .append(firstNonBlank(testQuality.getReason(), testQuality.getReasonCode(), "原因未记录"))
                    .append("），未据此判定通过");
        } else {
            sb.append("测试质量：").append(firstNonBlank(testQuality.getTestVerdict(), "UNKNOWN"));
            if (testQuality.getTotalCount() != null && testQuality.getPassedCount() != null
                    && testQuality.getFailedCount() != null && testQuality.getErrorCount() != null
                    && testQuality.getSkippedCount() != null) {
                sb.append("（总数 ").append(testQuality.getTotalCount())
                        .append("，通过 ").append(testQuality.getPassedCount())
                        .append("，失败 ").append(testQuality.getFailedCount())
                        .append("，错误 ").append(testQuality.getErrorCount())
                        .append("，跳过 ").append(testQuality.getSkippedCount()).append("）");
            } else {
                sb.append("（用例计数缺失）");
            }
            if ("COMPARED".equals(testQuality.getCompareStatus())) {
                sb.append("；相对基线 #").append(testQuality.getBaselineValidationId())
                        .append(" 新增失败 ").append(nullSafe(testQuality.getNewFailureCount()))
                        .append(" / 修复失败 ").append(nullSafe(testQuality.getFixedFailureCount()))
                        .append(" / 持续失败 ").append(nullSafe(testQuality.getUnchangedFailureCount()));
            }
        }
        sb.append("\n交付时间：").append(delivery.getDeliveredAt() == null ? "未记录"
                : delivery.getDeliveredAt().toString().replace('T', ' '));
        return sb.toString();
    }

    private void addRef(List<KnowledgeRef> refs, String refType, Long refId, String label, boolean[] redaction) {
        if (refId == null) {
            return;
        }
        KnowledgeRef ref = new KnowledgeRef();
        ref.setRefType(refType);
        ref.setRefId(refId);
        ref.setRefLabel(sanitizeForStorage(label, REF_LABEL_MAX_CHARS, redaction));
        ref.setSortOrder(refs.size());
        refs.add(ref);
    }

    private String sanitizeForStorage(String raw, int maxChars, boolean[] redactionFlag) {
        if (raw == null) {
            return "";
        }
        String cleaned = textProcessor.clean(raw);
        if (cleaned == null || cleaned.isBlank()) {
            return "";
        }
        String redacted = textProcessor.redactStored(cleaned);
        if (!redacted.equals(cleaned)) {
            redactionFlag[0] = true;
        }
        String trimmed = redacted.trim();
        return trimmed.length() > maxChars ? textProcessor.truncate(trimmed, maxChars) : trimmed;
    }

    private KnowledgeEntry requireEntry(Long id) {
        KnowledgeEntry entry = id == null ? null : entryMapper.findById(id);
        if (entry == null) {
            throw new BizException(ErrorCode.KNOWLEDGE_ENTRY_NOT_FOUND, "知识条目不存在：" + id);
        }
        return entry;
    }

    private BugTicket requireTicket(Long ticketId) {
        if (ticketId == null) {
            throw new BizException(ErrorCode.TICKET_NOT_FOUND, "工单不存在");
        }
        BugTicket ticket = ticketMapper.findById(ticketId);
        if (ticket == null || ticket.getDeletedAt() != null) {
            throw new BizException(ErrorCode.TICKET_NOT_FOUND, "工单不存在");
        }
        return ticket;
    }

    private KnowledgeEntryView viewWithLookups(KnowledgeEntry entry, List<KnowledgeRef> refs) {
        BugTicket ticket = entry.getSourceTicketId() == null ? null : ticketMapper.findById(entry.getSourceTicketId());
        RepositoryEntity repo = entry.getRepositoryId() == null ? null
                : repositoryMapper.findById(entry.getRepositoryId());
        return toView(entry, refs, ticket, repo);
    }

    private KnowledgeEntryView toView(KnowledgeEntry e, List<KnowledgeRef> refs, BugTicket ticket,
                                      RepositoryEntity repo) {
        List<KnowledgeRef> safeRefs = refs == null ? List.of() : refs;
        List<KnowledgeRefView> refViews = safeRefs.stream()
                .map(r -> new KnowledgeRefView(r.getId(), r.getRefType(), r.getRefId(), r.getRefLabel(),
                        r.getSortOrder()))
                .toList();
        Long taskId = findRefId(safeRefs, REF_TASK);
        if (taskId == null) {
            taskId = e.getSourceTaskId();
        }
        return new KnowledgeEntryView(e.getId(), e.getSourceTicketId(), ticket == null ? null : ticket.getTicketNo(),
                e.getSourceTaskId(), e.getRepositoryId(), repo == null ? null : repo.getFullName(),
                e.getErrorFingerprint(), e.getTitle(), e.getRootCause(), e.getFixSummary(),
                e.getVerificationSummary(), e.getStatus(), Boolean.TRUE.equals(e.getRedactionApplied()),
                e.getEditedBy(), e.getPublishedBy(), e.getPublishedAt(), e.getLockVersion(), e.getCreatedAt(),
                e.getUpdatedAt(), refViews, taskId, findRefId(safeRefs, REF_PATCH_SUGGESTION),
                findRefId(safeRefs, REF_PATCH_VALIDATION));
    }

    private static Long findRefId(List<KnowledgeRef> refs, String refType) {
        for (KnowledgeRef ref : refs) {
            if (ref != null && refType.equals(ref.getRefType())) {
                return ref.getRefId();
            }
        }
        return null;
    }

    private static Map<Long, List<KnowledgeRef>> groupRefs(List<KnowledgeRef> refs) {
        Map<Long, List<KnowledgeRef>> grouped = new HashMap<>();
        if (refs == null) {
            return grouped;
        }
        for (KnowledgeRef ref : refs) {
            if (ref != null && ref.getKnowledgeId() != null) {
                grouped.computeIfAbsent(ref.getKnowledgeId(), k -> new ArrayList<>()).add(ref);
            }
        }
        return grouped;
    }

    private void validateLimit(int limit) {
        if (limit < 1 || limit > SIMILAR_MAX_LIMIT) {
            throw invalid("参数 limit 必须在 1 到 " + SIMILAR_MAX_LIMIT + " 之间");
        }
    }

    private String normalizeExplicitFingerprint(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (!FINGERPRINT_PATTERN.matcher(normalized).matches()) {
            throw invalid("参数 errorFingerprint 必须是 64 位十六进制 SHA-256 指纹");
        }
        return normalized;
    }

    private List<String> extractExplicitKeywords(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return List.of();
        }
        String cleaned = textProcessor.clean(keyword);
        if (cleaned == null || cleaned.isBlank()) {
            return List.of();
        }
        String redacted = textProcessor.redactStored(cleaned);
        String bounded = textProcessor.truncate(redacted.trim(), PUBLIC_KEYWORD_RAW_MAX_CHARS);
        return KnowledgeKeywordExtractor.extract(bounded);
    }

    private String redactForKeywords(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String cleaned = textProcessor.clean(raw);
        if (cleaned == null || cleaned.isBlank()) {
            return "";
        }
        return textProcessor.truncate(textProcessor.redactStored(cleaned), 2000);
    }

    private static String normalizeStoredFingerprint(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private String excerpt(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String collapsed = value.replace('\n', ' ').replace('\r', ' ').trim();
        return textProcessor.truncateWithEllipsis(collapsed, EXCERPT_MAX_CHARS);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String nullToDash(String value) {
        return isBlank(value) ? "-" : value;
    }

    private static String nullSafe(Integer value) {
        return value == null ? "-" : String.valueOf(value);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_PARAMETER, message);
    }

    private record DraftData(KnowledgeEntry entry, List<KnowledgeRef> refs) {
    }

    private record ScoredEntry(KnowledgeEntry entry, MatchScore score) {
    }
}
