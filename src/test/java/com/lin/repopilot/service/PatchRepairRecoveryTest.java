package com.lin.repopilot.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

class PatchRepairRecoveryTest {

    @Test
    void startupMarksStaleRepairLoopsAndRoundsFailedWhileKeepingOldConstructorCompatible() {
        CloneJobMapper cloneJobMapper = mock(CloneJobMapper.class);
        SnapshotMapper snapshotMapper = mock(SnapshotMapper.class);
        WorkspaceManager workspaceManager = mock(WorkspaceManager.class);
        IndexJobMapper indexJobMapper = mock(IndexJobMapper.class);
        IndexedFileMapper indexedFileMapper = mock(IndexedFileMapper.class);
        CodeSymbolMapper codeSymbolMapper = mock(CodeSymbolMapper.class);
        CallEdgeMapper callEdgeMapper = mock(CallEdgeMapper.class);
        InvestigationTaskMapper investigationTaskMapper = mock(InvestigationTaskMapper.class);
        PatchSuggestionMapper patchSuggestionMapper = mock(PatchSuggestionMapper.class);
        PatchValidationMapper patchValidationMapper = mock(PatchValidationMapper.class);
        ImpactAnalysisMapper impactAnalysisMapper = mock(ImpactAnalysisMapper.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        PatchRepairLoopMapper loopMapper = mock(PatchRepairLoopMapper.class);
        PatchRepairRoundMapper roundMapper = mock(PatchRepairRoundMapper.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(indexJobMapper.findStaleIds()).thenReturn(List.of());
        when(cloneJobMapper.failStaleJobs(anyString(), any(LocalDateTime.class))).thenReturn(0);
        when(investigationTaskMapper.failStaleTasks(anyString(), any(LocalDateTime.class))).thenReturn(0);
        when(patchSuggestionMapper.failStale(anyString(), any(LocalDateTime.class))).thenReturn(0);
        when(patchValidationMapper.failStale(anyString(), any(LocalDateTime.class))).thenReturn(0);
        when(impactAnalysisMapper.failStaleInference(anyString())).thenReturn(0);
        when(indexJobMapper.failStaleJobs(anyString(), any(LocalDateTime.class))).thenReturn(0);
        when(snapshotMapper.findAllWorkspacePaths()).thenReturn(List.of());
        when(roundMapper.failStale(anyString(), any(LocalDateTime.class))).thenReturn(1);
        when(loopMapper.failStale(anyString(), any(LocalDateTime.class))).thenReturn(1);

        StartupRecovery recovery = new StartupRecovery(cloneJobMapper, snapshotMapper, workspaceManager,
                indexJobMapper, indexedFileMapper, codeSymbolMapper, callEdgeMapper, investigationTaskMapper,
                patchSuggestionMapper, patchValidationMapper, impactAnalysisMapper, txManager);
        recovery.setPatchRepairLoopMapper(loopMapper);
        recovery.setPatchRepairRoundMapper(roundMapper);
        recovery.afterSingletonsInstantiated();

        verify(roundMapper).failStale(eq("服务重启导致自动修复轮次中断，未完成的轮次已作废，已完成轮次保留"),
                any(LocalDateTime.class));
        verify(loopMapper).failStale(eq("服务重启导致自动修复循环中断，未完成的循环已作废，已完成轮次保留"),
                any(LocalDateTime.class));
    }
}
