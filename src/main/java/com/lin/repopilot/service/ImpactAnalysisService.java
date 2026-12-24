package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Impact analysis orchestration: deterministic static generation (bound to the ticket's own
 * snapshot + latest SUCCESS index), read views, and human confirmation of LLM_INFERENCE items.
 * Static facts never come from a model and UNRESOLVED call edges are never treated as facts.
 * None of these operations changes the ticket state machine or lock_version.
 */
@Service
public class ImpactAnalysisService {

    private final ImpactAnalysisMapper analysisMapper;
    private final ImpactItemMapper itemMapper;
    private final SnapshotMapper snapshotMapper;
    private final IndexJobMapper indexJobMapper;
    private final ImpactStaticAnalyzer staticAnalyzer;
    private final TicketService ticketService;
    private final TicketAuditService auditService;
    private final BusinessContextSupport support;
    private final TicketMutationLock ticketLock;
    private final TransactionTemplate transactionTemplate;
    private final TransactionTemplate readOnlyTransactionTemplate;

    public ImpactAnalysisService(ImpactAnalysisMapper analysisMapper, ImpactItemMapper itemMapper,
                                 SnapshotMapper snapshotMapper, IndexJobMapper indexJobMapper,
                                 ImpactStaticAnalyzer staticAnalyzer, TicketService ticketService,
                                 TicketAuditService auditService, BusinessContextSupport support,
                                 TicketMutationLock ticketLock, PlatformTransactionManager transactionManager) {
        this.analysisMapper = analysisMapper;
        this.itemMapper = itemMapper;
        this.snapshotMapper = snapshotMapper;
        this.indexJobMapper = indexJobMapper;
        this.staticAnalyzer = staticAnalyzer;
        this.ticketService = ticketService;
        this.auditService = auditService;
        this.support = support;
        this.ticketLock = ticketLock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        // Static analysis reads many baseline tables (indexed_file, code_symbol, call_edge, ...) and
        // must see one consistent snapshot of the chosen index job, so all reads run in a single
        // read-only transaction before the write transaction starts.
        this.readOnlyTransactionTemplate = new TransactionTemplate(transactionManager);
        this.readOnlyTransactionTemplate.setReadOnly(true);
    }

    public ImpactAnalysisView generateStatic(Long ticketId, ImpactOperatorRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String operator = support.requireActor(request.operator(), "操作者 operator");
        GenerationInput input = readOnlyTransactionTemplate.execute(status -> {
            BugTicket ticket = ticketService.requireActive(ticketId);
            if (ticket.getSnapshotId() == null) {
                throw new BizException(ErrorCode.TICKET_NOT_READY, "工单未关联快照，无法生成影响分析");
            }
            RepositorySnapshot snapshot = snapshotMapper.findById(ticket.getSnapshotId());
            if (snapshot == null || !ticket.getRepositoryId().equals(snapshot.getRepositoryId())) {
                throw new BizException(ErrorCode.TICKET_NOT_READY, "工单关联的快照不存在，无法生成影响分析");
            }
            IndexJob indexJob = indexJobMapper.findLatestSuccessBySnapshotId(snapshot.getId());
            if (indexJob == null) {
                throw new BizException(ErrorCode.INDEX_NOT_READY,
                        "工单快照尚无可用索引（SUCCESS），无法生成影响分析");
            }
            List<ImpactStaticAnalyzer.StaticDraft> drafts =
                    staticAnalyzer.analyze(ticket.getRepositoryId(), ticket.getId(), indexJob.getId());
            return new GenerationInput(ticket, snapshot, indexJob, drafts);
        });
        if (input == null) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "生成影响分析失败");
        }
        BugTicket ticket = input.ticket();
        RepositorySnapshot snapshot = input.snapshot();
        IndexJob indexJob = input.indexJob();
        List<ImpactStaticAnalyzer.StaticDraft> drafts = input.drafts();
        Long analysisId = transactionTemplate.execute(status -> {
            ImpactAnalysis analysis = new ImpactAnalysis();
            analysis.setTicketId(ticket.getId());
            analysis.setRepositoryId(ticket.getRepositoryId());
            analysis.setBaseSnapshotId(snapshot.getId());
            analysis.setBaseIndexJobId(indexJob.getId());
            analysis.setGeneratedBy(operator);
            analysis.setInferenceStatus("NOT_REQUESTED");
            analysis.setStaticCount(0);
            analysis.setInferenceCount(0);
            analysis.setConfirmedCount(0);
            analysisMapper.insert(analysis);
            if (drafts != null && !drafts.isEmpty()) {
                List<ImpactItem> items = new ArrayList<>();
                for (ImpactStaticAnalyzer.StaticDraft draft : drafts) {
                    items.add(toStaticItem(analysis.getId(), draft));
                }
                itemMapper.batchInsert(items);
            }
            analysisMapper.refreshCounts(analysis.getId());
            auditService.record(ticket.getId(), "IMPACT_ANALYSIS", analysis.getId(), "IMPACT_ANALYSIS_GENERATED",
                    ticket.getStatus(), ticket.getStatus(), "HUMAN", operator,
                    BusinessContextSupport.detail(
                            "analysisId", analysis.getId(),
                            "baseSnapshotId", snapshot.getId(),
                            "baseIndexJobId", indexJob.getId(),
                            "staticCount", drafts == null ? 0 : drafts.size(),
                            "inferenceStatus", "NOT_REQUESTED"));
            return analysis.getId();
        });
        return getAnalysisView(analysisId);
    }

    public ImpactAnalysisView getLatestForTicket(Long ticketId) {
        ticketService.requireActive(ticketId);
        ImpactAnalysis analysis = analysisMapper.findLatestByTicketId(ticketId);
        if (analysis == null) {
            throw new BizException(ErrorCode.IMPACT_ANALYSIS_NOT_FOUND, "尚未生成影响分析");
        }
        return toView(analysis);
    }

    public ImpactAnalysisView getAnalysisView(Long id) {
        return toView(requireAnalysis(id));
    }

    public ImpactAnalysis requireAnalysis(Long id) {
        ImpactAnalysis analysis = id == null ? null : analysisMapper.findById(id);
        if (analysis == null) {
            throw new BizException(ErrorCode.IMPACT_ANALYSIS_NOT_FOUND, "影响分析不存在");
        }
        return analysis;
    }

    /** Resolves the analysis and verifies its ticket is still active (not logically deleted). */
    public ImpactAnalysis requireActiveAnalysis(Long id) {
        ImpactAnalysis analysis = requireAnalysis(id);
        ticketService.requireActive(analysis.getTicketId());
        return analysis;
    }

    public ImpactAnalysisView confirmInferenceItem(Long analysisId, Long itemId, ImpactOperatorRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String operator = support.requireActor(request.operator(), "操作者 operator");
        synchronized (ticketLock) {
            ImpactAnalysis analysis = requireAnalysis(analysisId);
            BugTicket ticket = ticketService.requireActive(analysis.getTicketId());
            ImpactItem item = itemId == null ? null : itemMapper.findByIdAndAnalysisId(itemId, analysisId);
            if (item == null) {
                throw new BizException(ErrorCode.IMPACT_ITEM_NOT_FOUND, "影响分析条目不存在");
            }
            if ("HUMAN_CONFIRMED".equals(item.getItemStatus())) {
                return getAnalysisView(analysisId);
            }
            if (!"LLM_INFERENCE".equals(item.getItemStatus())) {
                throw new BizException(ErrorCode.IMPACT_ITEM_NOT_CONFIRMABLE,
                        "仅 LLM_INFERENCE 推断项可人工确认（静态事实无需确认）");
            }
            transactionTemplate.executeWithoutResult(status -> {
                int rows = itemMapper.confirm(itemId, analysisId, operator, LocalDateTime.now());
                if (rows != 1) {
                    ImpactItem now = itemMapper.findByIdAndAnalysisId(itemId, analysisId);
                    if (now != null && "HUMAN_CONFIRMED".equals(now.getItemStatus())) {
                        return;
                    }
                    throw new BizException(ErrorCode.IMPACT_ITEM_NOT_CONFIRMABLE,
                            "仅 LLM_INFERENCE 推断项可人工确认（静态事实无需确认）");
                }
                analysisMapper.refreshCounts(analysisId);
                auditService.record(ticket.getId(), "IMPACT_ITEM", itemId, "IMPACT_INFERENCE_CONFIRMED",
                        ticket.getStatus(), ticket.getStatus(), "HUMAN", operator,
                        BusinessContextSupport.detail(
                                "analysisId", analysisId,
                                "itemId", itemId,
                                "category", item.getCategory(),
                                "title", item.getTitle()));
            });
            return getAnalysisView(analysisId);
        }
    }

    private ImpactItem toStaticItem(Long analysisId, ImpactStaticAnalyzer.StaticDraft draft) {
        ImpactItem item = new ImpactItem();
        item.setAnalysisId(analysisId);
        item.setItemStatus("STATIC_FACT");
        item.setCategory(draft.category());
        item.setTitle(draft.title());
        item.setDetail(draft.detail());
        item.setEvidenceFile(draft.evidenceFile());
        item.setEvidenceStartLine(draft.evidenceStartLine());
        item.setEvidenceEndLine(draft.evidenceEndLine());
        item.setEvidenceIndexJobId(draft.evidenceIndexJobId());
        item.setEvidenceRef(draft.evidenceRef());
        item.setRelatedModuleId(draft.relatedModuleId());
        item.setRelatedModuleName(draft.relatedModuleName());
        item.setRelatedAssetId(draft.relatedAssetId());
        item.setRelatedAssetName(draft.relatedAssetName());
        return item;
    }

    private ImpactAnalysisView toView(ImpactAnalysis analysis) {
        List<ImpactItem> items = itemMapper.findByAnalysisId(analysis.getId());
        if (items == null) {
            items = List.of();
        }
        RepositorySnapshot snapshot = analysis.getBaseSnapshotId() == null ? null
                : snapshotMapper.findById(analysis.getBaseSnapshotId());
        String commitSha = snapshot == null ? null : snapshot.getCommitSha();
        long staticCount = 0;
        long inferenceCount = 0;
        long confirmedCount = 0;
        List<ImpactItemView> itemViews = new ArrayList<>();
        for (ImpactItem item : items) {
            if ("STATIC_FACT".equals(item.getItemStatus())) {
                staticCount++;
            } else if ("LLM_INFERENCE".equals(item.getItemStatus())
                    || "HUMAN_CONFIRMED".equals(item.getItemStatus())) {
                inferenceCount++;
                if ("HUMAN_CONFIRMED".equals(item.getItemStatus())) {
                    confirmedCount++;
                }
            }
            itemViews.add(new ImpactItemView(item.getId(), item.getAnalysisId(), item.getItemStatus(),
                    item.getCategory(), item.getTitle(), item.getDetail(), item.getEvidenceFile(),
                    item.getEvidenceStartLine(), item.getEvidenceEndLine(), item.getEvidenceIndexJobId(),
                    item.getEvidenceRef(), item.getRelatedModuleId(), item.getRelatedModuleName(),
                    item.getRelatedAssetId(), item.getRelatedAssetName(), item.getConfirmedBy(),
                    item.getConfirmedAt()));
        }
        return new ImpactAnalysisView(analysis.getId(), analysis.getTicketId(), analysis.getRepositoryId(),
                analysis.getBaseSnapshotId(), commitSha, analysis.getBaseIndexJobId(), analysis.getGeneratedBy(),
                analysis.getInferenceStatus(), analysis.getModelName(), analysis.getInferenceErrorCode(),
                analysis.getInferenceErrorMessage(), analysis.getInferenceNote(), analysis.getInferenceGeneratedAt(),
                staticCount, inferenceCount, confirmedCount, analysis.getCreatedAt(), analysis.getUpdatedAt(),
                itemViews);
    }

    private record GenerationInput(BugTicket ticket, RepositorySnapshot snapshot, IndexJob indexJob,
                                   List<ImpactStaticAnalyzer.StaticDraft> drafts) {
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_PARAMETER, message);
    }
}
