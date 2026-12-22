package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.CallEdgeMapper;
import com.lin.repopilot.mapper.CodeSymbolMapper;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.SymbolDefinitionView;
import com.lin.repopilot.model.entity.IndexJob;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class IndexJobServiceTest {

    private SnapshotMapper snapshotMapper;
    private IndexJobMapper indexJobMapper;
    private IndexedFileMapper indexedFileMapper;
    private CodeSymbolMapper codeSymbolMapper;
    private CallEdgeMapper callEdgeMapper;
    private ThreadPoolTaskExecutor indexJobExecutor;
    private IndexWorker indexWorker;
    private IndexJobService service;

    @BeforeEach
    void setUp() {
        snapshotMapper = mock(SnapshotMapper.class);
        indexJobMapper = mock(IndexJobMapper.class);
        indexedFileMapper = mock(IndexedFileMapper.class);
        codeSymbolMapper = mock(CodeSymbolMapper.class);
        callEdgeMapper = mock(CallEdgeMapper.class);
        indexJobExecutor = mock(ThreadPoolTaskExecutor.class);
        indexWorker = mock(IndexWorker.class);
        service = new IndexJobService(snapshotMapper, indexJobMapper, indexedFileMapper, codeSymbolMapper,
                callEdgeMapper, new AppProperties(), mock(WorkspaceManager.class), indexJobExecutor,
                indexWorker, new RepositoryMutationLock());
    }

    @Test
    void startIndexReusesActiveJobInsteadOfInsertingAnother() {
        when(snapshotMapper.findById(3L)).thenReturn(snapshot(3L));
        IndexJob active = job(7L, 3L, "INDEXING");
        when(indexJobMapper.findActiveBySnapshotId(3L)).thenReturn(active);
        when(indexJobMapper.findLatestSuccessBySnapshotId(3L)).thenReturn(job(5L, 3L, "SUCCESS"));

        var view = service.startIndex(3L);

        assertEquals(7L, view.id());
        assertEquals("INDEXING", view.status());
        assertEquals(5L, view.latestSuccessJobId());
        verify(indexJobMapper, never()).insert(any(IndexJob.class));
        verify(indexJobExecutor, never()).execute(any(Runnable.class));
    }

    @Test
    void readQueriesOnlyUseLatestSuccessJobAndNeverFallBackToOlderOnes() {
        when(snapshotMapper.findById(3L)).thenReturn(snapshot(3L));
        when(indexJobMapper.findLatestSuccessBySnapshotId(3L)).thenReturn(null);

        BizException error = assertThrows(BizException.class,
                () -> service.getDefinitions(3L, "run", true, null, 1, 20));
        assertEquals(ErrorCode.INDEX_NOT_READY, error.errorCode());
        verify(codeSymbolMapper, never()).findDefinitions(anyLong(), any(), any(), any(), anyInt(), anyLong());
        verify(codeSymbolMapper, never()).countDefinitions(anyLong(), any(), any(), any());
    }

    @Test
    void invalidQueryParametersAreRejectedBeforeAnyLookup() {
        assertCode(ErrorCode.INVALID_PARAMETER, () -> service.search(3L, "   "));
        assertCode(ErrorCode.INVALID_PARAMETER, () -> service.search(3L, "x".repeat(201)));
        assertCode(ErrorCode.INVALID_PARAMETER, () -> service.getDefinitions(3L, "run", true, null, 0, 20));
        assertCode(ErrorCode.INVALID_PARAMETER, () -> service.getDefinitions(3L, "run", true, null, 1, 101));
        assertCode(ErrorCode.INVALID_PARAMETER, () -> service.getDefinitions(3L, "run", true, "BAD", 1, 20));
        verify(indexJobMapper, never()).findLatestSuccessBySnapshotId(anyLong());
    }

    @Test
    void symbolMustBelongToLatestSuccessJob() {
        when(snapshotMapper.findById(3L)).thenReturn(snapshot(3L));
        when(indexJobMapper.findLatestSuccessBySnapshotId(3L)).thenReturn(job(5L, 3L, "SUCCESS"));
        when(codeSymbolMapper.findViewInJob(5L, 99L)).thenReturn(null);

        BizException error = assertThrows(BizException.class, () -> service.getSymbol(3L, 99L));
        assertEquals(ErrorCode.NOT_FOUND, error.errorCode());
        assertTrue(error.getMessage().contains("符号不存在"));

        when(codeSymbolMapper.findViewInJob(5L, 12L)).thenReturn(new SymbolDefinitionView(
                12L, 5L, 1L, "src/A.java", null, "METHOD", "run", "com.demo.A.run", "run()",
                "com.demo.A.run()", "public", 3, 5));
        assertEquals("run", service.getSymbol(3L, 12L).name());
    }

    private static RepositorySnapshot snapshot(Long id) {
        RepositorySnapshot snapshot = new RepositorySnapshot();
        snapshot.setId(id);
        snapshot.setRepositoryId(1L);
        snapshot.setCommitSha("0123456789012345678901234567890123456789");
        snapshot.setWorkspacePath("snapshots/x");
        return snapshot;
    }

    private static IndexJob job(Long id, Long snapshotId, String status) {
        IndexJob job = new IndexJob();
        job.setId(id);
        job.setSnapshotId(snapshotId);
        job.setStatus(status);
        return job;
    }

    private static void assertCode(ErrorCode expected, org.junit.jupiter.api.function.Executable executable) {
        BizException error = assertThrows(BizException.class, executable);
        assertEquals(expected, error.errorCode());
    }
}
