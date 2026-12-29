package com.lin.repopilot.service;

import com.lin.repopilot.mapper.CallEdgeMapper;
import com.lin.repopilot.mapper.CloneJobMapper;
import com.lin.repopilot.mapper.CodeSymbolMapper;
import com.lin.repopilot.mapper.ImpactAnalysisMapper;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.PatchRepairLoopMapper;
import com.lin.repopilot.mapper.PatchRepairRoundMapper;
import com.lin.repopilot.mapper.PatchSuggestionMapper;
import com.lin.repopilot.mapper.PatchValidationMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * On startup, marks jobs left in PENDING/CLONING (or PENDING/INDEXING for indexing) by a previous
 * process as FAILED. Stale index jobs keep their job row (with progress and every statistic column
 * zeroed) while their partial indexed_file / code_symbol / call_edge rows are deleted; previously
 * committed SUCCESS index versions are untouched. Stale investigation tasks keep their task row
 * (counters preserved), are marked FAILED / INVESTIGATION_FAILED and keep every recorded step so
 * evidence collected before the restart remains visible. Orphaned snapshot workspaces are removed.
 * Runs when singletons are ready but before the embedded web server accepts requests, so jobs
 * created by new requests can never be mistaken for stale jobs.
 */
@Component
public class StartupRecovery implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(StartupRecovery.class);

    private final CloneJobMapper cloneJobMapper;
    private final SnapshotMapper snapshotMapper;
    private final WorkspaceManager workspaceManager;
    private final IndexJobMapper indexJobMapper;
    private final IndexedFileMapper indexedFileMapper;
    private final CodeSymbolMapper codeSymbolMapper;
    private final CallEdgeMapper callEdgeMapper;
    private final InvestigationTaskMapper investigationTaskMapper;
    private final PatchSuggestionMapper patchSuggestionMapper;
    private final PatchValidationMapper patchValidationMapper;
    private final ImpactAnalysisMapper impactAnalysisMapper;
    private final TransactionTemplate transactionTemplate;

    /** Optional Phase 15 mappers injected via setters so the original 12-arg constructor stays compatible. */
    private PatchRepairLoopMapper patchRepairLoopMapper;
    private PatchRepairRoundMapper patchRepairRoundMapper;

    @Autowired(required = false)
    public void setPatchRepairLoopMapper(PatchRepairLoopMapper patchRepairLoopMapper) {
        this.patchRepairLoopMapper = patchRepairLoopMapper;
    }

    @Autowired(required = false)
    public void setPatchRepairRoundMapper(PatchRepairRoundMapper patchRepairRoundMapper) {
        this.patchRepairRoundMapper = patchRepairRoundMapper;
    }

    public StartupRecovery(CloneJobMapper cloneJobMapper, SnapshotMapper snapshotMapper,
                           WorkspaceManager workspaceManager, IndexJobMapper indexJobMapper,
                           IndexedFileMapper indexedFileMapper, CodeSymbolMapper codeSymbolMapper,
                           CallEdgeMapper callEdgeMapper, InvestigationTaskMapper investigationTaskMapper,
                           PatchSuggestionMapper patchSuggestionMapper,
                           PatchValidationMapper patchValidationMapper,
                           ImpactAnalysisMapper impactAnalysisMapper,
                           PlatformTransactionManager transactionManager) {
        this.cloneJobMapper = cloneJobMapper;
        this.snapshotMapper = snapshotMapper;
        this.workspaceManager = workspaceManager;
        this.indexJobMapper = indexJobMapper;
        this.indexedFileMapper = indexedFileMapper;
        this.codeSymbolMapper = codeSymbolMapper;
        this.callEdgeMapper = callEdgeMapper;
        this.investigationTaskMapper = investigationTaskMapper;
        this.patchSuggestionMapper = patchSuggestionMapper;
        this.patchValidationMapper = patchValidationMapper;
        this.impactAnalysisMapper = impactAnalysisMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Override
    public void afterSingletonsInstantiated() {
        try {
            Integer failedIndex = transactionTemplate.execute(status -> recoverJobs(LocalDateTime.now()));
            if (failedIndex != null && failedIndex > 0) {
                log.warn("Marked {} stale index jobs as FAILED on startup and cleared their partial index rows",
                        failedIndex);
            }
            workspaceManager.cleanOrphanWorkspaces(new HashSet<>(snapshotMapper.findAllWorkspacePaths()));
        } catch (Exception e) {
            log.warn("Startup recovery failed: {}", e.getClass().getSimpleName());
        }
    }

    private Integer recoverJobs(LocalDateTime now) {
        int failed = cloneJobMapper.failStaleJobs("服务重启导致任务中断，未完成的克隆已作废", now);
        if (failed > 0) {
            log.warn("Marked {} stale clone jobs as FAILED on startup", failed);
        }
        List<Long> staleIndexIds = indexJobMapper.findStaleIds();
        for (Long staleId : staleIndexIds) {
            callEdgeMapper.deleteByIndexJobId(staleId);
            codeSymbolMapper.deleteByIndexJobId(staleId);
            indexedFileMapper.deleteByIndexJobId(staleId);
        }
        int failedInvestigations = investigationTaskMapper.failStaleTasks(
                "服务重启导致调查任务中断，未完成的调查已作废，已记录的步骤保留", now);
        if (failedInvestigations > 0) {
            log.warn("Marked {} stale investigation tasks as FAILED on startup; recorded steps were kept",
                    failedInvestigations);
        }
        int failedPatches = patchSuggestionMapper.failStale(
                "服务重启导致修复建议生成中断，未完成的生成已作废", now);
        if (failedPatches > 0) {
            log.warn("Marked {} stale patch suggestions as FAILED on startup", failedPatches);
        }
        int failedValidations = patchValidationMapper.failStale(
                "服务重启导致沙箱验证中断，未完成的验证已作废", now);
        if (failedValidations > 0) {
            log.warn("Marked {} stale patch validations as FAILED on startup", failedValidations);
        }
        int failedInferences = impactAnalysisMapper.failStaleInference(
                "服务重启导致模型推断中断，静态事实保留");
        if (failedInferences > 0) {
            log.warn("Marked {} stale impact analyses as FAILED (model inference interrupted); static facts kept",
                    failedInferences);
        }
        if (patchRepairRoundMapper != null) {
            int failedRounds = patchRepairRoundMapper.failStale(
                    "服务重启导致自动修复轮次中断，未完成的轮次已作废，已完成轮次保留", now);
            if (failedRounds > 0) {
                log.warn("Marked {} stale patch repair rounds as FAILED on startup; finished rounds kept",
                        failedRounds);
            }
        }
        if (patchRepairLoopMapper != null) {
            int failedLoops = patchRepairLoopMapper.failStale(
                    "服务重启导致自动修复循环中断，未完成的循环已作废，已完成轮次保留", now);
            if (failedLoops > 0) {
                log.warn("Marked {} stale patch repair loops as FAILED on startup; finished rounds kept",
                        failedLoops);
            }
        }
        return indexJobMapper.failStaleJobs(
                "服务重启导致索引任务中断，未完成的索引已作废，部分索引行已清理", now);
    }
}
