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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.InvestigationStepMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.CreateInvestigationRequest;
import com.lin.repopilot.model.dto.EvidenceRef;
import com.lin.repopilot.model.dto.EvidenceSummary;
import com.lin.repopilot.model.dto.InvestigationReport;
import com.lin.repopilot.model.dto.InvestigationStepView;
import com.lin.repopilot.model.dto.InvestigationSummaryView;
import com.lin.repopilot.model.dto.InvestigationTaskView;
import com.lin.repopilot.model.dto.RootCauseHypothesis;
import com.lin.repopilot.model.entity.IndexJob;
import com.lin.repopilot.model.entity.InvestigationStep;
import com.lin.repopilot.model.entity.InvestigationTask;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class InvestigationServiceTest {

    private SnapshotMapper snapshotMapper;
    private IndexJobMapper indexJobMapper;
    private InvestigationTaskMapper taskMapper;
    private InvestigationStepMapper stepMapper;
    private InvestigationLlmClient llmClient;
    private ThreadPoolTaskExecutor executor;
    private InvestigationWorker worker;
    private AppProperties properties;
    private ObjectMapper objectMapper;
    private InvestigationService service;

    @BeforeEach
    void setUp() {
        snapshotMapper = mock(SnapshotMapper.class);
        indexJobMapper = mock(IndexJobMapper.class);
        taskMapper = mock(InvestigationTaskMapper.class);
        stepMapper = mock(InvestigationStepMapper.class);
        llmClient = mock(InvestigationLlmClient.class);
        executor = mock(ThreadPoolTaskExecutor.class);
        worker = mock(InvestigationWorker.class);
        properties = new AppProperties();
        objectMapper = new ObjectMapper();
        when(llmClient.modelName()).thenReturn("glm-4-flash");
        when(llmClient.isConfigured()).thenReturn(true);
        service = new InvestigationService(snapshotMapper, indexJobMapper, taskMapper, stepMapper,
                properties, llmClient, executor, worker, new RepositoryMutationLock(), objectMapper);
    }

    @Test
    void createsTaskAndSubmitsWorker() {
        stubSnapshotAndIndex();
        AtomicReference<InvestigationTask> saved = new AtomicReference<>();
        doAnswer(inv -> {
            InvestigationTask task = inv.getArgument(0);
            task.setId(77L);
            saved.set(task);
            return 1;
        }).when(taskMapper).insert(any(InvestigationTask.class));
        when(taskMapper.findById(77L)).thenAnswer(inv -> saved.get());
        AtomicReference<Runnable> submitted = new AtomicReference<>();
        doAnswer(inv -> {
            submitted.set(inv.getArgument(0));
            return null;
        }).when(executor).execute(any(Runnable.class));

        InvestigationTaskView view = service.startInvestigation(new CreateInvestigationRequest(6L, "  为什么返回 NOT_FOUND  "));

        assertEquals(77L, view.id());
        assertEquals(6L, view.snapshotId());
        assertEquals(3L, view.indexJobId());
        assertEquals("PENDING", view.status());
        assertEquals("为什么返回 NOT_FOUND", view.question());
        assertEquals("glm-4-flash", view.modelName());
        assertEquals(10, view.maxSteps());
        assertEquals(120, view.maxDurationSeconds());
        assertNull(view.report());
        assertNotNull(submitted.get());
        verify(worker, never()).runJob(anyLong());
        submitted.get().run();
        verify(worker).runJob(77L);
    }

    @Test
    void validatesRequestParameters() {
        BizException nullRequest = assertThrows(BizException.class, () -> service.startInvestigation(null));
        assertEquals(ErrorCode.INVALID_PARAMETER, nullRequest.errorCode());
        BizException nullSnapshot = assertThrows(BizException.class,
                () -> service.startInvestigation(new CreateInvestigationRequest(null, "q")));
        assertEquals(ErrorCode.INVALID_PARAMETER, nullSnapshot.errorCode());
        BizException blank = assertThrows(BizException.class,
                () -> service.startInvestigation(new CreateInvestigationRequest(6L, "   ")));
        assertEquals(ErrorCode.INVALID_PARAMETER, blank.errorCode());
        String tooLong = "x".repeat(2001);
        BizException tooLongError = assertThrows(BizException.class,
                () -> service.startInvestigation(new CreateInvestigationRequest(6L, tooLong)));
        assertEquals(ErrorCode.INVALID_PARAMETER, tooLongError.errorCode());
        assertTrue(tooLongError.getMessage().contains("2000"));
        verify(taskMapper, never()).insert(any());
    }

    @Test
    void requiresExistingSnapshotAndUsableIndex() {
        when(snapshotMapper.findById(6L)).thenReturn(null);
        BizException missing = assertThrows(BizException.class,
                () -> service.startInvestigation(new CreateInvestigationRequest(6L, "q")));
        assertEquals(ErrorCode.NOT_FOUND, missing.errorCode());

        when(snapshotMapper.findById(6L)).thenReturn(snapshot());
        when(indexJobMapper.findLatestSuccessBySnapshotId(6L)).thenReturn(null);
        BizException noIndex = assertThrows(BizException.class,
                () -> service.startInvestigation(new CreateInvestigationRequest(6L, "q")));
        assertEquals(ErrorCode.INDEX_NOT_READY, noIndex.errorCode());
        verify(taskMapper, never()).insert(any());
    }

    @Test
    void missingApiKeyMarksTaskFailedImmediately() {
        stubSnapshotAndIndex();
        when(llmClient.isConfigured()).thenReturn(false);
        AtomicReference<InvestigationTask> saved = new AtomicReference<>();
        doAnswer(inv -> {
            InvestigationTask task = inv.getArgument(0);
            task.setId(78L);
            saved.set(task);
            return 1;
        }).when(taskMapper).insert(any(InvestigationTask.class));
        when(taskMapper.findById(78L)).thenAnswer(inv -> saved.get());
        doAnswer(inv -> {
            InvestigationTask t = saved.get();
            t.setStatus(inv.getArgument(1));
            t.setErrorCode(inv.getArgument(2));
            t.setErrorMessage(inv.getArgument(3));
            return 1;
        }).when(taskMapper).markTerminated(eq(78L), anyString(), anyString(), anyString(), anyLong(), any());

        InvestigationTaskView view = service.startInvestigation(new CreateInvestigationRequest(6L, "q"));

        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(taskMapper).markTerminated(eq(78L), eq("FAILED"), eq("LLM_NOT_CONFIGURED"),
                messageCaptor.capture(), eq(0L), any());
        assertTrue(messageCaptor.getValue().contains("BIGMODEL_API_KEY"));
        assertEquals("FAILED", view.status());
        assertEquals("LLM_NOT_CONFIGURED", view.errorCode());
        assertTrue(view.errorMessage().contains("BIGMODEL_API_KEY"));
        assertNull(view.report());
        verify(executor, never()).execute(any(Runnable.class));
        verify(worker, never()).runJob(anyLong());
    }

    @Test
    void rejectedQueueMarksTaskFailedWithReason() {
        stubSnapshotAndIndex();
        doAnswer(inv -> {
            InvestigationTask task = inv.getArgument(0);
            task.setId(79L);
            return 1;
        }).when(taskMapper).insert(any(InvestigationTask.class));
        when(taskMapper.findById(79L)).thenAnswer(inv -> {
            InvestigationTask t = new InvestigationTask();
            t.setId(79L);
            t.setSnapshotId(6L);
            t.setQuestion("q");
            t.setModelName("glm-4-flash");
            t.setMaxSteps(10);
            t.setMaxDurationSeconds(120);
            t.setStatus("FAILED");
            t.setErrorCode("INVESTIGATION_FAILED");
            t.setErrorMessage("调查任务队列已满（队列容量 10），任务被拒绝执行");
            return t;
        });
        doThrow(new RejectedExecutionException("full")).when(executor).execute(any(Runnable.class));

        InvestigationTaskView view = service.startInvestigation(new CreateInvestigationRequest(6L, "q"));

        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(taskMapper).markTerminated(eq(79L), eq("FAILED"), eq("INVESTIGATION_FAILED"),
                messageCaptor.capture(), eq(0L), any());
        assertTrue(messageCaptor.getValue().contains("队列容量 10"));
        assertEquals("FAILED", view.status());
        assertEquals("INVESTIGATION_FAILED", view.errorCode());
        assertTrue(view.errorMessage().contains("队列容量 10"));
    }

    @Test
    void getTaskReturnsParsedReportOnlyWhenConcluded() throws Exception {
        when(taskMapper.findById(99L)).thenReturn(null);
        BizException missing = assertThrows(BizException.class, () -> service.getTask(99L));
        assertEquals(ErrorCode.NOT_FOUND, missing.errorCode());

        InvestigationTask task = new InvestigationTask();
        task.setId(1L);
        task.setSnapshotId(6L);
        task.setQuestion("q");
        task.setStatus("CONCLUDED");
        task.setModelName("glm-4-flash");
        task.setMaxSteps(10);
        task.setMaxDurationSeconds(120);
        task.setStepCount(3);
        task.setLlmRounds(2);
        task.setToolCallCount(1);
        task.setDuplicateCallCount(0);
        InvestigationReport report = new InvestigationReport("问题复述",
                List.of(new RootCauseHypothesis("根因", "HIGH")), List.of(), "影响", List.of("修复"),
                "HIGH", List.of(), new EvidenceSummary(0, 0, 0), List.of(), List.of(), false, 0);
        task.setReportJson(objectMapper.writeValueAsString(report));
        when(taskMapper.findById(1L)).thenReturn(task);

        InvestigationTaskView view = service.getTask(1L);

        assertEquals("CONCLUDED", view.status());
        assertNotNull(view.report());
        assertEquals("问题复述", view.report().problemRestatement());
        assertEquals(3, view.stepCount());
        assertEquals(2, view.llmRounds());
        assertEquals(false, view.report().confidenceAdjusted());

        task.setStatus("INVESTIGATING");
        assertNull(service.getTask(1L).report());
    }

    @Test
    void listTasksMapsSummariesAndChecksSnapshot() {
        InvestigationSummaryView summary = new InvestigationSummaryView(1L, 6L, 3L, "q", "FAILED",
                "glm-4-flash", 3, 2, 1, 0, 100L, "LLM_ERROR", "err",
                null, null, null);
        when(taskMapper.findSummaries(null, 50)).thenReturn(List.of(summary));
        List<InvestigationSummaryView> all = service.listTasks(null);
        assertEquals(1, all.size());
        assertEquals("LLM_ERROR", all.get(0).errorCode());

        when(snapshotMapper.findById(6L)).thenReturn(snapshot());
        service.listTasks(6L);
        verify(taskMapper).findSummaries(6L, 50);

        when(snapshotMapper.findById(404L)).thenReturn(null);
        BizException missing = assertThrows(BizException.class, () -> service.listTasks(404L));
        assertEquals(ErrorCode.NOT_FOUND, missing.errorCode());
    }

    @Test
    void getStepsValidatesAndParsesEvidenceRefs() {
        BizException bad = assertThrows(BizException.class, () -> service.getSteps(1L, -1));
        assertEquals(ErrorCode.INVALID_PARAMETER, bad.errorCode());
        when(taskMapper.findById(1L)).thenReturn(null);
        BizException missing = assertThrows(BizException.class, () -> service.getSteps(1L, 0));
        assertEquals(ErrorCode.NOT_FOUND, missing.errorCode());

        InvestigationTask task = new InvestigationTask();
        task.setId(1L);
        when(taskMapper.findById(1L)).thenReturn(task);
        InvestigationStep step = new InvestigationStep();
        step.setId(10L);
        step.setTaskId(1L);
        step.setSeq(2);
        step.setStepType("TOOL_RESULT");
        step.setToolName("get_source");
        step.setResultSummary("{}");
        step.setResultStatus("OK");
        step.setEvidenceRefs("[{\"file\":\"src/A.java\",\"startLine\":1,\"endLine\":2}]");
        InvestigationStep emptyRefs = new InvestigationStep();
        emptyRefs.setId(11L);
        emptyRefs.setTaskId(1L);
        emptyRefs.setSeq(3);
        emptyRefs.setStepType("THOUGHT");
        when(stepMapper.findByTaskIdAfter(1L, 0)).thenReturn(List.of(step, emptyRefs));

        List<InvestigationStepView> views = service.getSteps(1L, 0);

        assertEquals(2, views.size());
        assertEquals(1, views.get(0).evidenceRefs().size());
        EvidenceRef ref = views.get(0).evidenceRefs().get(0);
        assertEquals("src/A.java", ref.file());
        assertEquals(1, ref.startLine());
        assertEquals(2, ref.endLine());
        assertFalse(views.get(1).evidenceRefs().iterator().hasNext());
    }

    private void stubSnapshotAndIndex() {
        when(snapshotMapper.findById(6L)).thenReturn(snapshot());
        IndexJob job = new IndexJob();
        job.setId(3L);
        job.setSnapshotId(6L);
        job.setStatus("SUCCESS");
        when(indexJobMapper.findLatestSuccessBySnapshotId(6L)).thenReturn(job);
    }

    private static RepositorySnapshot snapshot() {
        RepositorySnapshot snapshot = new RepositorySnapshot();
        snapshot.setId(6L);
        snapshot.setRepositoryId(9L);
        snapshot.setCommitSha("sha");
        return snapshot;
    }
}
