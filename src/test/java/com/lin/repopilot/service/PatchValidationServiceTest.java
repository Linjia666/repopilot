package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.PatchSuggestionMapper;
import com.lin.repopilot.mapper.PatchValidationMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.SandboxValidationView;
import com.lin.repopilot.model.entity.InvestigationTask;
import com.lin.repopilot.model.entity.PatchSuggestion;
import com.lin.repopilot.model.entity.PatchValidation;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class PatchValidationServiceTest {

    private static final long TASK_ID = 30L;
    private static final long SNAPSHOT_ID = 6L;
    private static final long PATCH_ID = 101L;
    private static final long VALIDATION_ID = 500L;
    private static final String DIFF = "--- a/src/A.java\n+++ b/src/A.java\n@@ -1 +1 @@\n-a\n+b\n";

    @TempDir
    Path tempDir;

    private PatchValidationMapper validationMapper;
    private PatchSuggestionMapper patchMapper;
    private InvestigationTaskMapper taskMapper;
    private SnapshotMapper snapshotMapper;
    private WorkspaceManager workspaceManager;
    private SandboxRunner runner;
    private ThreadPoolTaskExecutor executor;
    private AppProperties properties;
    private Path workspaceRoot;
    private Path snapshotDir;
    private Path mavenRepo;
    private PatchValidationService service;

    @BeforeEach
    void setUp() throws Exception {
        validationMapper = mock(PatchValidationMapper.class);
        patchMapper = mock(PatchSuggestionMapper.class);
        taskMapper = mock(InvestigationTaskMapper.class);
        snapshotMapper = mock(SnapshotMapper.class);
        workspaceManager = mock(WorkspaceManager.class);
        runner = mock(SandboxRunner.class);
        executor = mock(ThreadPoolTaskExecutor.class);
        properties = new AppProperties();
        workspaceRoot = tempDir.resolve("workspace");
        snapshotDir = workspaceRoot.resolve("snapshots/x");
        Files.createDirectories(snapshotDir);
        mavenRepo = tempDir.resolve("m2");
        Files.createDirectories(mavenRepo);
        properties.getSandbox().setMavenRepoPath(mavenRepo.toString());
        when(workspaceManager.root()).thenReturn(workspaceRoot);
        service = new PatchValidationService(validationMapper, patchMapper, taskMapper, snapshotMapper,
                workspaceManager, runner, properties, executor, new RepositoryMutationLock(),
                new SecretScanner(properties));
    }

    @Test
    void startValidationCreatesPendingRowAndSubmitsAsyncJob() {
        stubStartablePatch();
        AtomicReference<PatchValidation> saved = new AtomicReference<>();
        doAnswer(invocation -> {
            PatchValidation row = invocation.getArgument(0);
            row.setId(VALIDATION_ID);
            saved.set(row);
            return 1;
        }).when(validationMapper).insert(any(PatchValidation.class));
        when(validationMapper.findById(VALIDATION_ID)).thenAnswer(invocation -> saved.get());

        SandboxValidationView view = service.startValidation(TASK_ID, 2);

        assertEquals("PENDING", view.status());
        assertEquals(2, view.patchVersion());
        assertEquals(PATCH_ID, view.patchSuggestionId());
        assertEquals("repopilot-sandbox-maven:17", view.image());
        verify(validationMapper).insert(any(PatchValidation.class));
        verify(executor).execute(any(Runnable.class));
        verify(runner, never()).run(any());
        assertEquals("PENDING", saved.get().getStatus());
    }

    @Test
    void reusesActiveValidationWithoutSubmittingAnother() {
        when(taskMapper.findById(TASK_ID)).thenReturn(task());
        when(patchMapper.findByTaskIdAndVersion(TASK_ID, 2)).thenReturn(patch("READY", DIFF));
        PatchValidation active = new PatchValidation();
        active.setId(400L);
        active.setPatchSuggestionId(PATCH_ID);
        active.setStatus("RUNNING");
        active.setImage("repopilot-sandbox-maven:17");
        when(validationMapper.findActiveByPatchId(PATCH_ID)).thenReturn(active);

        SandboxValidationView view = service.startValidation(TASK_ID, 2);

        assertEquals(400L, view.id());
        assertEquals("RUNNING", view.status());
        assertEquals(2, view.patchVersion());
        verify(runner, never()).preflight(any());
        verify(validationMapper, never()).insert(any(PatchValidation.class));
        verify(executor, never()).execute(any(Runnable.class));
    }

    @Test
    void rejectsInvalidStartRequestsBeforeAnyDockerCheck() {
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BizException.class, () -> service.startValidation(TASK_ID, null)).errorCode());
        when(taskMapper.findById(TASK_ID)).thenReturn(task());
        assertEquals(ErrorCode.INVALID_PARAMETER,
                assertThrows(BizException.class, () -> service.startValidation(TASK_ID, 0)).errorCode());
        assertEquals(ErrorCode.PATCH_NOT_FOUND,
                assertThrows(BizException.class, () -> service.startValidation(TASK_ID, null)).errorCode());

        when(patchMapper.findLatestByTaskId(TASK_ID)).thenReturn(patch("GENERATING", null));
        assertEquals(ErrorCode.PATCH_NOT_READY,
                assertThrows(BizException.class, () -> service.startValidation(TASK_ID, null)).errorCode());

        when(patchMapper.findLatestByTaskId(TASK_ID)).thenReturn(patch("READY", " "));
        assertEquals(ErrorCode.PATCH_NOT_READY,
                assertThrows(BizException.class, () -> service.startValidation(TASK_ID, null)).errorCode());
        verify(validationMapper, never()).insert(any(PatchValidation.class));
        verify(runner, never()).preflight(any());
    }

    @Test
    void refusesWithoutCreatingRowWhenDockerIsUnavailable() {
        stubStartablePatch();
        when(runner.preflight(any())).thenReturn("Docker 不可用（无法连接 Docker daemon）");

        BizException error = assertThrows(BizException.class, () -> service.startValidation(TASK_ID, 2));

        assertEquals(ErrorCode.SANDBOX_UNAVAILABLE, error.errorCode());
        assertTrue(error.getMessage().contains("不会在宿主机执行"));
        verify(validationMapper, never()).insert(any(PatchValidation.class));
        verify(executor, never()).execute(any(Runnable.class));
        verify(runner, never()).run(any());
    }

    @Test
    void marksFailedWhenQueueRejectsSubmission() {
        stubStartablePatch();
        AtomicReference<PatchValidation> saved = new AtomicReference<>();
        doAnswer(invocation -> {
            PatchValidation row = invocation.getArgument(0);
            row.setId(VALIDATION_ID);
            saved.set(row);
            return 1;
        }).when(validationMapper).insert(any(PatchValidation.class));
        when(validationMapper.findById(VALIDATION_ID)).thenAnswer(invocation -> saved.get());
        doThrow(new RejectedExecutionException()).when(executor).execute(any(Runnable.class));

        service.startValidation(TASK_ID, 2);

        verify(validationMapper).markFinished(eq(VALIDATION_ID), eq("FAILED"), eq("SANDBOX_ERROR"),
                org.mockito.ArgumentMatchers.contains("队列已满"), isNull(), isNull(), eq(0L),
                any(LocalDateTime.class));
    }

    @Test
    void passedRunSanitizesSecretsAndHostPaths() {
        stubRun("READY", DIFF, new SandboxRunResult(true, false, 0, null, null,
                "[INFO] BUILD SUCCESS\npassword=FakeSecret12345\n" + workspaceRoot + "\\snapshots\\x\n"
                        + workspaceRoot.toString().replace('\\', '/') + "/snapshots/x\n"
                        + mavenRepo + "\n"));

        service.runJob(VALIDATION_ID);

        CapturedFinish captured = captureFinish();
        assertEquals("PASSED", captured.status());
        assertNull(captured.errorCode());
        assertNull(captured.errorMessage());
        assertEquals(0, captured.exitCode());
        assertNotNull(captured.log());
        assertTrue(captured.log().contains("[INFO] BUILD SUCCESS"));
        assertTrue(captured.log().contains("password=Fa***45"));
        assertFalse(captured.log().contains("FakeSecret12345"));
        assertTrue(captured.log().contains("<workspace>"));
        assertTrue(captured.log().contains("<maven-repo>"));
        assertFalse(captured.log().contains(workspaceRoot.toString()));
        assertNotNull(captured.finishedAt());
        assertTrue(captured.durationMs() >= 0);
    }

    @Test
    void mapsApplyFailureAndCompileFailureAndTestFailure() {
        stubRun("READY", DIFF, new SandboxRunResult(true, false, 10, null, null,
                "error: patch failed: src/A.java:1\nerror: src/A.java: patch does not apply"));
        service.runJob(VALIDATION_ID);
        CapturedFinish captured = captureFinish();
        assertEquals("APPLY_FAILED", captured.status());
        assertEquals(10, captured.exitCode());
        assertTrue(captured.errorMessage().contains("git apply"));
        assertTrue(captured.log().contains("patch does not apply"));

        stubRun("READY", DIFF, new SandboxRunResult(true, false, 12, null, null,
                "[ERROR] COMPILATION ERROR : src/A.java:[1,1]"));
        service.runJob(VALIDATION_ID);
        captured = captureFinish();
        assertEquals("COMPILE_FAILED", captured.status());
        assertTrue(captured.errorMessage().contains("compile"));

        stubRun("READY", DIFF, new SandboxRunResult(true, false, 14, null, null,
                "Tests run: 1, Failures: 1, Errors: 0"));
        service.runJob(VALIDATION_ID);
        captured = captureFinish();
        assertEquals("TEST_FAILED", captured.status());
        assertTrue(captured.errorMessage().contains("test"));
    }

    @Test
    void mapsOfflineDependencyFailureAndTimeouts() {
        stubRun("READY", DIFF, new SandboxRunResult(true, false, 12, null, null,
                "[ERROR] Failed to execute goal: Could not resolve dependencies for project fixture:demo"));
        service.runJob(VALIDATION_ID);
        CapturedFinish captured = captureFinish();
        assertEquals("DEPENDENCY_UNAVAILABLE", captured.status());
        assertTrue(captured.errorMessage().contains("离线"));

        stubRun("READY", DIFF, new SandboxRunResult(true, false, 14, null, null,
                "[ERROR] Cannot access central (https://repo.maven.apache.org/maven2) in offline mode"));
        service.runJob(VALIDATION_ID);
        captured = captureFinish();
        assertEquals("DEPENDENCY_UNAVAILABLE", captured.status());

        stubRun("READY", DIFF, new SandboxRunResult(true, false, 11, null, null, "[INFO] compiling"));
        service.runJob(VALIDATION_ID);
        captured = captureFinish();
        assertEquals("TIMEOUT", captured.status());
        assertTrue(captured.errorMessage().contains("编译超时"));

        stubRun("READY", DIFF, new SandboxRunResult(true, true, null, null, null, "partial output"));
        service.runJob(VALIDATION_ID);
        captured = captureFinish();
        assertEquals("TIMEOUT", captured.status());
        assertTrue(captured.errorMessage().contains("硬超时"));
    }

    @Test
    void mapsDockerRuntimeFailuresAndSanitizesExceptions() {
        stubRun("READY", DIFF, SandboxRunResult.notStarted("SANDBOX_UNAVAILABLE", "Docker 不可用，沙箱容器无法启动"));
        service.runJob(VALIDATION_ID);
        CapturedFinish captured = captureFinish();
        assertEquals("FAILED", captured.status());
        assertEquals("SANDBOX_UNAVAILABLE", captured.errorCode());

        stubRun("READY", DIFF, null);
        when(runner.run(any())).thenThrow(new RuntimeException("boom\npassword=FakeSecret12345"));
        service.runJob(VALIDATION_ID);
        captured = captureFinish();
        assertEquals("FAILED", captured.status());
        assertEquals("SANDBOX_ERROR", captured.errorCode());
        assertTrue(captured.errorMessage().contains("沙箱执行异常"));
        assertFalse(captured.errorMessage().contains("FakeSecret12345"));
        assertFalse(captured.errorMessage().contains("\n"));
    }

    @Test
    void skipsWhenNotPendingAndFailsWhenPatchNoLongerReady() {
        PatchValidation row = validationRow();
        when(validationMapper.findById(VALIDATION_ID)).thenReturn(row);
        when(validationMapper.markRunning(eq(VALIDATION_ID), any(LocalDateTime.class))).thenReturn(0);

        service.runJob(VALIDATION_ID);

        verify(runner, never()).run(any());
        verify(validationMapper, never()).markFinished(anyLong(), any(), any(), any(), any(), any(), any(), any());

        when(validationMapper.markRunning(eq(VALIDATION_ID), any(LocalDateTime.class))).thenReturn(1);
        when(patchMapper.findById(PATCH_ID)).thenReturn(patch("FAILED", null));
        service.runJob(VALIDATION_ID);
        CapturedFinish captured = captureFinish();
        assertEquals("FAILED", captured.status());
        assertEquals("SANDBOX_ERROR", captured.errorCode());
        assertTrue(captured.errorMessage().contains("不是 READY"));
        verify(runner, never()).run(any());
    }

    @Test
    void truncatesOversizedLogs() {
        properties.getSandbox().setMaxLogChars(1000);
        stubRun("READY", DIFF, new SandboxRunResult(true, false, 0, null, null, "x".repeat(2000)));
        service.runJob(VALIDATION_ID);
        CapturedFinish captured = captureFinish();
        assertEquals("PASSED", captured.status());
        assertTrue(captured.log().startsWith("x".repeat(200)));
        assertTrue(captured.log().contains("日志已截断"));
        assertTrue(captured.log().contains("原长度 2000 字符"));
        assertTrue(captured.log().length() <= 1000);
    }

    @Test
    void getLatestEnforcesTaskPatchAndValidationExistence() {
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BizException.class, () -> service.getLatest(TASK_ID, null)).errorCode());
        when(taskMapper.findById(TASK_ID)).thenReturn(task());
        assertEquals(ErrorCode.INVALID_PARAMETER,
                assertThrows(BizException.class, () -> service.getLatest(TASK_ID, 0)).errorCode());
        assertEquals(ErrorCode.PATCH_NOT_FOUND,
                assertThrows(BizException.class, () -> service.getLatest(TASK_ID, 2)).errorCode());

        when(patchMapper.findByTaskIdAndVersion(TASK_ID, 2)).thenReturn(patch("READY", DIFF));
        assertEquals(ErrorCode.PATCH_VALIDATION_NOT_FOUND,
                assertThrows(BizException.class, () -> service.getLatest(TASK_ID, 2)).errorCode());

        PatchValidation row = validationRow();
        row.setStatus("TIMEOUT");
        row.setErrorCode(null);
        row.setErrorMessage("编译超时，已终止");
        when(validationMapper.findLatestByPatchId(PATCH_ID)).thenReturn(row);
        SandboxValidationView view = service.getLatest(TASK_ID, 2);
        assertEquals(VALIDATION_ID, view.id());
        assertEquals(2, view.patchVersion());
        assertEquals("TIMEOUT", view.status());
        assertEquals("编译超时，已终止", view.errorMessage());
    }

    @Test
    void rejectsInvalidSandboxConfig() {
        AppProperties.Sandbox cfg = new AppProperties().getSandbox();
        assertEquals("repopilot-sandbox-maven:17", cfg.getImage());
        PatchValidationService.validateConfig(cfg);

        AppProperties.Sandbox badImage = new AppProperties().getSandbox();
        badImage.setImage("bad image!");
        assertThrows(IllegalStateException.class, () -> PatchValidationService.validateConfig(badImage));
        AppProperties.Sandbox badDocker = new AppProperties().getSandbox();
        badDocker.setDockerCommand(" ");
        assertThrows(IllegalStateException.class, () -> PatchValidationService.validateConfig(badDocker));
        AppProperties.Sandbox badMemory = new AppProperties().getSandbox();
        badMemory.setMemoryMb(100);
        assertThrows(IllegalStateException.class, () -> PatchValidationService.validateConfig(badMemory));
        AppProperties.Sandbox badHard = new AppProperties().getSandbox();
        badHard.setHardTimeoutSeconds(10);
        assertThrows(IllegalStateException.class, () -> PatchValidationService.validateConfig(badHard));
        AppProperties.Sandbox badLog = new AppProperties().getSandbox();
        badLog.setMaxLogChars(10);
        assertThrows(IllegalStateException.class, () -> PatchValidationService.validateConfig(badLog));
        AppProperties.Sandbox badQueue = new AppProperties().getSandbox();
        badQueue.setQueueCapacity(-1);
        assertThrows(IllegalStateException.class, () -> PatchValidationService.validateConfig(badQueue));
    }

    private void stubStartablePatch() {
        when(taskMapper.findById(TASK_ID)).thenReturn(task());
        when(patchMapper.findByTaskIdAndVersion(TASK_ID, 2)).thenReturn(patch("READY", DIFF));
        when(validationMapper.findActiveByPatchId(PATCH_ID)).thenReturn(null);
        when(snapshotMapper.findById(SNAPSHOT_ID)).thenReturn(snapshot());
        when(workspaceManager.resolveWithinRoot("snapshots/x")).thenReturn(snapshotDir);
        when(runner.preflight(any())).thenReturn(null);
    }

    private void stubRun(String patchStatus, String diff, SandboxRunResult result) {
        PatchValidation row = validationRow();
        when(validationMapper.findById(VALIDATION_ID)).thenReturn(row);
        when(validationMapper.markRunning(eq(VALIDATION_ID), any(LocalDateTime.class))).thenReturn(1);
        when(validationMapper.markFinished(eq(VALIDATION_ID), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);
        when(patchMapper.findById(PATCH_ID)).thenReturn(patch(patchStatus, diff));
        when(taskMapper.findById(TASK_ID)).thenReturn(task());
        when(snapshotMapper.findById(SNAPSHOT_ID)).thenReturn(snapshot());
        when(workspaceManager.resolveWithinRoot("snapshots/x")).thenReturn(snapshotDir);
        if (result != null) {
            when(runner.run(any())).thenReturn(result);
        }
    }

    private CapturedFinish captureFinish() {
        ArgumentCaptor<String> status = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> log = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Integer> exit = ArgumentCaptor.forClass(Integer.class);
        ArgumentCaptor<Long> duration = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<LocalDateTime> finishedAt = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(validationMapper).markFinished(eq(VALIDATION_ID), status.capture(), code.capture(),
                message.capture(), log.capture(), exit.capture(), duration.capture(), finishedAt.capture());
        CapturedFinish captured = new CapturedFinish(status.getValue(), code.getValue(), message.getValue(),
                log.getValue(), exit.getValue(), duration.getValue(), finishedAt.getValue());
        org.mockito.Mockito.clearInvocations(validationMapper);
        return captured;
    }

    private record CapturedFinish(String status, String errorCode, String errorMessage, String log,
                                  Integer exitCode, Long durationMs, LocalDateTime finishedAt) {
    }

    private static InvestigationTask task() {
        InvestigationTask task = new InvestigationTask();
        task.setId(TASK_ID);
        task.setSnapshotId(SNAPSHOT_ID);
        task.setStatus("CONCLUDED");
        return task;
    }

    private static RepositorySnapshot snapshot() {
        RepositorySnapshot snapshot = new RepositorySnapshot();
        snapshot.setId(SNAPSHOT_ID);
        snapshot.setWorkspacePath("snapshots/x");
        return snapshot;
    }

    private static PatchSuggestion patch(String status, String diff) {
        PatchSuggestion patch = new PatchSuggestion();
        patch.setId(PATCH_ID);
        patch.setInvestigationTaskId(TASK_ID);
        patch.setVersion(2);
        patch.setStatus(status);
        patch.setDiffText(diff);
        return patch;
    }

    private static PatchValidation validationRow() {
        PatchValidation row = new PatchValidation();
        row.setId(VALIDATION_ID);
        row.setPatchSuggestionId(PATCH_ID);
        row.setStatus("PENDING");
        row.setImage("repopilot-sandbox-maven:17");
        return row;
    }

    @Test
    void persistsTestQualityAfterValidationFinishedWithSurefireFrame() {
        TestQualityService tq = mock(TestQualityService.class);
        service.setTestQualityService(tq);
        stubRun("READY", DIFF, new SandboxRunResult(true, false, 14, null, null,
                "Tests run: 1, Failures: 1", "\nM 0 0 1\nE\n"));

        service.runJob(VALIDATION_ID);

        verify(validationMapper).markFinished(eq(VALIDATION_ID), eq("TEST_FAILED"), any(), any(), any(),
                eq(14), any(), any(LocalDateTime.class));
        verify(tq).persistAfterValidation(VALIDATION_ID, "TEST_FAILED", 14, "\nM 0 0 1\nE\n");
    }

    @Test
    void doesNotPersistTestQualityWhenValidationLostTerminalUpdateRace() {
        TestQualityService tq = mock(TestQualityService.class);
        service.setTestQualityService(tq);
        stubRun("READY", DIFF, new SandboxRunResult(true, false, 0, null, null, "[INFO] ok", "frame"));
        when(validationMapper.markFinished(eq(VALIDATION_ID), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(0);

        service.runJob(VALIDATION_ID);

        verify(tq, never()).persistAfterValidation(anyLong(), any(), any(), any());
    }

    @Test
    void testQualityHookExceptionDoesNotCorruptStoredValidationStatus() {
        TestQualityService tq = mock(TestQualityService.class);
        doThrow(new RuntimeException("db down")).when(tq)
                .persistAfterValidation(anyLong(), any(), any(), any());
        service.setTestQualityService(tq);
        stubRun("READY", DIFF, new SandboxRunResult(true, false, 0, null, null, "[INFO] ok", "frame"));

        service.runJob(VALIDATION_ID);

        verify(validationMapper, times(1)).markFinished(eq(VALIDATION_ID), eq("PASSED"), isNull(), isNull(),
                any(), eq(0), any(), any(LocalDateTime.class));
    }
}
