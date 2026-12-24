package com.lin.repopilot.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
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
import com.lin.repopilot.mapper.PatchSuggestionMapper;
import com.lin.repopilot.mapper.PatchValidationMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

class StartupRecoveryTest {

    @Test
    void startupMarksStaleInferenceFailedAndKeepsStaticFacts() {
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
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(indexJobMapper.findStaleIds()).thenReturn(List.of());
        when(cloneJobMapper.failStaleJobs(anyString(), any(LocalDateTime.class))).thenReturn(0);
        when(investigationTaskMapper.failStaleTasks(anyString(), any(LocalDateTime.class))).thenReturn(0);
        when(patchSuggestionMapper.failStale(anyString(), any(LocalDateTime.class))).thenReturn(0);
        when(patchValidationMapper.failStale(anyString(), any(LocalDateTime.class))).thenReturn(0);
        when(impactAnalysisMapper.failStaleInference(anyString())).thenReturn(1);
        when(indexJobMapper.failStaleJobs(anyString(), any(LocalDateTime.class))).thenReturn(0);
        when(snapshotMapper.findAllWorkspacePaths()).thenReturn(List.of());

        StartupRecovery recovery = new StartupRecovery(cloneJobMapper, snapshotMapper, workspaceManager,
                indexJobMapper, indexedFileMapper, codeSymbolMapper, callEdgeMapper, investigationTaskMapper,
                patchSuggestionMapper, patchValidationMapper, impactAnalysisMapper, txManager);
        recovery.afterSingletonsInstantiated();

        verify(impactAnalysisMapper).failStaleInference("服务重启导致模型推断中断，静态事实保留");
        verify(workspaceManager).cleanOrphanWorkspaces(any());
    }
}
