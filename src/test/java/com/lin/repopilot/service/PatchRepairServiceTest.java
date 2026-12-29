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
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.PatchRepairLoopMapper;
import com.lin.repopilot.mapper.PatchRepairRoundMapper;
import com.lin.repopilot.mapper.PatchSuggestionMapper;
import com.lin.repopilot.mapper.PatchValidationMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.model.dto.PatchRepairTrajectoryView;
import com.lin.repopilot.model.dto.SandboxValidationView;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.InvestigationTask;
import com.lin.repopilot.model.entity.PatchRepairLoop;
import com.lin.repopilot.model.entity.PatchRepairRound;
import com.lin.repopilot.model.entity.PatchSuggestion;
import com.lin.repopilot.model.entity.PatchValidation;
import com.lin.repopilot.model.entity.TicketInvestigation;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class PatchRepairServiceTest {

    private static final long TICKET_ID = 23L;
    private static final long TASK_ID = 59L;
    private static final long LOOP_ID = 700L;
    private static final long INITIAL_PATCH_ID = 101L;
    private static final long INITIAL_VALIDATION_ID = 501L;
    private static final String DIFF = "--- a/src/main/java/a/A.java\n+++ b/src/main/java/a/A.java\n@@ -1 +1 @@\n-a\n+b\n";

    private TicketService ticketService;
    private BugTicketMapper ticketMapper;
    private TicketInvestigationMapper investigationMapper;
    private InvestigationTaskMapper taskMapper;
    private PatchSuggestionMapper patchMapper;
    private PatchValidationMapper validationMapper;
    private PatchRepairLoopMapper loopMapper;
    private PatchRepairRoundMapper roundMapper;
    private TestQualityService testQualityService;
    private PatchGenerationService generationService;
    private PatchValidationService validationService;
    private SandboxRunner sandboxRunner;
    private ThreadPoolTaskExecutor executor;
    private AppProperties properties;
    private PatchRepairService service;

    @BeforeEach
    void setUp() {
        ticketService = mock(TicketService.class);
        ticketMapper = mock(BugTicketMapper.class);
        investigationMapper = mock(TicketInvestigationMapper.class);
        taskMapper = mock(InvestigationTaskMapper.class);
        patchMapper = mock(PatchSuggestionMapper.class);
        validationMapper = mock(PatchValidationMapper.class);
        loopMapper = mock(PatchRepairLoopMapper.class);
        roundMapper = mock(PatchRepairRoundMapper.class);
        testQualityService = mock(TestQualityService.class);
        generationService = mock(PatchGenerationService.class);
        validationService = mock(PatchValidationService.class);
        sandboxRunner = mock(SandboxRunner.class);
        executor = mock(ThreadPoolTaskExecutor.class);
        properties = new AppProperties();
        ObjectMapper objectMapper = new ObjectMapper();
        service = new PatchRepairService(ticketService, ticketMapper, investigationMapper, taskMapper, patchMapper,
                validationMapper, loopMapper, roundMapper, testQualityService, generationService, validationService,
                new PatchRepairFeedbackBuilder(new SecretScanner(properties), properties, objectMapper),
                sandboxRunner, properties, executor, new RepositoryMutationLock(), objectMapper);
    }

    // ---------- start / trigger ----------

    @Test
    void startRejectsNonFixingTicket() {
        BugTicket ticket = ticket("WAITING_REVIEW");
        when(ticketService.requireActive(TICKET_ID)).thenReturn(ticket);
        stubResolved(ticket, patch("READY", 1, "glm-4-flash"), validation(INITIAL_VALIDATION_ID, "COMPILE_FAILED"));

        BizException error = assertThrows(BizException.class, () -> service.startRepair(TICKET_ID));
        assertEquals(ErrorCode.PATCH_REPAIR_NOT_ALLOWED, error.errorCode());
        assertTrue(error.getMessage().contains("FIXING"));
        verify(loopMapper, never()).insert(any());
        verify(executor, never()).execute(any(Runnable.class));
    }

    @Test
    void startRejectsManualPatchAndNeverCallsLlm() {
        BugTicket ticket = ticket("FIXING");
        when(ticketService.requireActive(TICKET_ID)).thenReturn(ticket);
        stubResolved(ticket, patch("READY", 1, "manual-pay-idempotency-fix"),
                validation(INITIAL_VALIDATION_ID, "TEST_FAILED"));

        BizException error = assertThrows(BizException.class, () -> service.startRepair(TICKET_ID));
        assertEquals(ErrorCode.PATCH_REPAIR_NOT_ALLOWED, error.errorCode());
        assertTrue(error.getMessage().contains("manual-"));
        verify(loopMapper, never()).insert(any());
        verify(generationService, never()).generateRepairVersion(anyLong(), any());
    }

    @Test
    void startRejectsPassedValidationAndNonRetryableFailures() {
        BugTicket ticket = ticket("FIXING");
        when(ticketService.requireActive(TICKET_ID)).thenReturn(ticket);

        stubResolved(ticket, patch("READY", 1, "glm-4-flash"), validation(501L, "PASSED"));
        assertTrue(assertThrows(BizException.class, () -> service.startRepair(TICKET_ID))
                .getMessage().contains("PASSED"));

        stubResolved(ticket, patch("READY", 1, "glm-4-flash"), validation(501L, "APPLY_FAILED"));
        assertTrue(assertThrows(BizException.class, () -> service.startRepair(TICKET_ID))
                .getMessage().contains("不可修复"));

        stubResolved(ticket, patch("READY", 1, "glm-4-flash"), validation(501L, "FAILED"));
        assertTrue(assertThrows(BizException.class, () -> service.startRepair(TICKET_ID))
                .getMessage().contains("不可修复"));

        stubResolved(ticket, patch("FAILED", 1, "glm-4-flash"), null);
        when(patchMapper.findLatestByTaskId(TASK_ID)).thenReturn(failedPatch("LLM_ERROR"));
        assertTrue(assertThrows(BizException.class, () -> service.startRepair(TICKET_ID))
                .getMessage().contains("不可修复"));
        verify(loopMapper, never()).insert(any());
    }

    @Test
    void startAcceptsCompileFailedAndSubmitsAsyncLoop() {
        BugTicket ticket = ticket("FIXING");
        when(ticketService.requireActive(TICKET_ID)).thenReturn(ticket);
        stubResolved(ticket, patch("READY", 1, "glm-4-flash"), validation(INITIAL_VALIDATION_ID, "COMPILE_FAILED"));
        stubInsertLoop();

        PatchRepairTrajectoryView view = service.startRepair(TICKET_ID);

        ArgumentCaptor<PatchRepairLoop> captor = ArgumentCaptor.forClass(PatchRepairLoop.class);
        verify(loopMapper).insert(captor.capture());
        PatchRepairLoop inserted = captor.getValue();
        assertEquals(TICKET_ID, inserted.getTicketId());
        assertEquals(TASK_ID, inserted.getInvestigationTaskId());
        assertEquals(INITIAL_PATCH_ID, inserted.getInitialPatchSuggestionId());
        assertEquals(1, inserted.getInitialPatchVersion());
        assertEquals(INITIAL_VALIDATION_ID, inserted.getInitialValidationId());
        assertEquals(3, inserted.getMaxRounds());
        assertEquals("PENDING", inserted.getStatus());
        verify(executor).execute(any(Runnable.class));
        assertEquals(LOOP_ID, view.loop().id());
        assertEquals(3, view.maxRounds());
    }

    @Test
    void startAcceptsGenerationStageRetryableFailureWithoutValidation() {
        BugTicket ticket = ticket("FIXING");
        when(ticketService.requireActive(TICKET_ID)).thenReturn(ticket);
        stubResolved(ticket, failedPatch("NO_VALID_EDITS"), null);
        stubInsertLoop();

        service.startRepair(TICKET_ID);

        ArgumentCaptor<PatchRepairLoop> captor = ArgumentCaptor.forClass(PatchRepairLoop.class);
        verify(loopMapper).insert(captor.capture());
        assertNull(captor.getValue().getInitialValidationId());
        verify(executor).execute(any(Runnable.class));
    }

    @Test
    void startIsIdempotentForSameInitialPatch() {
        BugTicket ticket = ticket("FIXING");
        when(ticketService.requireActive(TICKET_ID)).thenReturn(ticket);
        stubResolved(ticket, patch("READY", 1, "glm-4-flash"), validation(INITIAL_VALIDATION_ID, "COMPILE_FAILED"));
        PatchRepairLoop existing = loop("PASSED");
        when(loopMapper.findByInitialPatch(TICKET_ID, TASK_ID, INITIAL_PATCH_ID)).thenReturn(existing);

        PatchRepairTrajectoryView view = service.startRepair(TICKET_ID);

        assertEquals(existing.getId(), view.loop().id());
        verify(loopMapper, never()).insert(any());
        verify(executor, never()).execute(any(Runnable.class));
        verify(generationService, never()).generateRepairVersion(anyLong(), any());
    }

    @Test
    void startRejectsWhenRoundsConfiguredZero() {
        properties.getPatch().setMaxAutoRepairRounds(0);
        BugTicket ticket = ticket("FIXING");
        when(ticketService.requireActive(TICKET_ID)).thenReturn(ticket);
        stubResolved(ticket, patch("READY", 1, "glm-4-flash"), validation(INITIAL_VALIDATION_ID, "COMPILE_FAILED"));

        BizException error = assertThrows(BizException.class, () -> service.startRepair(TICKET_ID));
        assertEquals(ErrorCode.PATCH_REPAIR_NOT_ALLOWED, error.errorCode());
        assertTrue(error.getMessage().contains("上限为 0"));
        verify(loopMapper, never()).insert(any());
    }

    @Test
    void startRejectsAfterExhaustedLoop() {
        BugTicket ticket = ticket("FIXING");
        when(ticketService.requireActive(TICKET_ID)).thenReturn(ticket);
        stubResolved(ticket, patch("READY", 1, "glm-4-flash"), validation(INITIAL_VALIDATION_ID, "TEST_FAILED"));
        when(loopMapper.findLatestByTicketAndTask(TICKET_ID, TASK_ID)).thenReturn(loop("EXHAUSTED"));

        BizException error = assertThrows(BizException.class, () -> service.startRepair(TICKET_ID));
        assertTrue(error.getMessage().contains("EXHAUSTED"));
        verify(loopMapper, never()).insert(any());
    }

    @Test
    void startReturnsExistingActiveLoopWithoutStartingAnother() {
        BugTicket ticket = ticket("FIXING");
        when(ticketService.requireActive(TICKET_ID)).thenReturn(ticket);
        stubResolved(ticket, patch("READY", 1, "glm-4-flash"), validation(INITIAL_VALIDATION_ID, "COMPILE_FAILED"));
        PatchRepairLoop running = loop("RUNNING");
        when(loopMapper.findLatestByTicketAndTask(TICKET_ID, TASK_ID)).thenReturn(running);

        PatchRepairTrajectoryView view = service.startRepair(TICKET_ID);

        assertEquals(LOOP_ID, view.loop().id());
        verify(loopMapper, never()).insert(any());
        verify(executor, never()).execute(any(Runnable.class));
    }

    @Test
    void startMarksLoopFailedWhenQueueRejects() {
        BugTicket ticket = ticket("FIXING");
        when(ticketService.requireActive(TICKET_ID)).thenReturn(ticket);
        stubResolved(ticket, patch("READY", 1, "glm-4-flash"), validation(INITIAL_VALIDATION_ID, "COMPILE_FAILED"));
        stubInsertLoop();
        doThrow(new RejectedExecutionException("full")).when(executor).execute(any(Runnable.class));

        service.startRepair(TICKET_ID);

        verify(loopMapper).finish(eq(LOOP_ID), eq("FAILED"), eq(0), eq(INITIAL_PATCH_ID), eq(1),
                eq(INITIAL_VALIDATION_ID), eq("REPAIR_QUEUE_FULL"), anyString(), any(LocalDateTime.class));
        verify(generationService, never()).generateRepairVersion(anyLong(), any());
    }

    // ---------- runLoop ----------

    @Test
    void runLoopStopsWithZeroLlmCallsWhenSandboxUnavailable() {
        PatchRepairLoop loop = loop("PENDING");
        stubLoopBase(loop);
        when(sandboxRunner.preflight(any())).thenReturn("Docker 不可用（无法连接 Docker daemon）");

        service.runLoop(LOOP_ID);

        verify(generationService, never()).generateRepairVersion(anyLong(), any());
        verify(validationService, never()).validateForRepair(anyLong());
        verify(roundMapper, never()).insert(any());
        verify(loopMapper).finish(eq(LOOP_ID), eq("FAILED"), eq(0), eq(INITIAL_PATCH_ID), eq(1),
                eq(INITIAL_VALIDATION_ID), eq("SANDBOX_UNAVAILABLE"), anyString(), any(LocalDateTime.class));
    }

    @Test
    void runLoopCompileFailedThenPassedFinishesPassedAfterTwoRounds() {
        PatchRepairLoop loop = loop("PENDING");
        stubLoopBase(loop);
        when(sandboxRunner.preflight(any())).thenReturn(null);
        PatchSuggestion v2 = patch("READY", 2, "glm-4-flash");
        v2.setId(102L);
        PatchSuggestion v3 = patch("READY", 3, "glm-4-flash");
        v3.setId(103L);
        when(generationService.generateRepairVersion(eq(TASK_ID), any()))
                .thenReturn(new PatchGenerationService.GenerationOutcome(v2, 1),
                        new PatchGenerationService.GenerationOutcome(v3, 2));
        when(validationService.validateForRepair(102L))
                .thenReturn(validationView(601L, 102L, "COMPILE_FAILED", "COMPILE_FAILED", "mvn compile 失败"));
        when(validationService.validateForRepair(103L))
                .thenReturn(validationView(602L, 103L, "PASSED", null, null));
        stubRoundInsert();

        service.runLoop(LOOP_ID);

        verify(generationService, times(2)).generateRepairVersion(eq(TASK_ID), any());
        verify(validationService).validateForRepair(102L);
        verify(validationService).validateForRepair(103L);
        verify(loopMapper).finish(eq(LOOP_ID), eq("PASSED"), eq(2), eq(103L), eq(3), eq(602L), isNull(),
                isNull(), any(LocalDateTime.class));
        ArgumentCaptor<PatchRepairRound> rounds = ArgumentCaptor.forClass(PatchRepairRound.class);
        verify(roundMapper, times(2)).insert(rounds.capture());
        assertEquals(601L, rounds.getAllValues().get(1).getSourceValidationId());
        assertNotNull(rounds.getAllValues().get(1).getFeedbackJson());
        ArgumentCaptor<String> roundStatuses = ArgumentCaptor.forClass(String.class);
        verify(roundMapper, times(2)).markFinished(anyLong(), roundStatuses.capture(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), anyInt(), any(), any(), any());
        assertEquals(List.of("FAILED", "PASSED"), roundStatuses.getAllValues());
    }

    @Test
    void runLoopThreeTestFailuresStopsExhaustedWithoutFourthRound() {
        PatchRepairLoop loop = loop("PENDING");
        stubLoopBase(loop);
        when(sandboxRunner.preflight(any())).thenReturn(null);
        PatchSuggestion v2 = patchWithId(102L, "READY", 2, "glm-4-flash");
        PatchSuggestion v3 = patchWithId(103L, "READY", 3, "glm-4-flash");
        PatchSuggestion v4 = patchWithId(104L, "READY", 4, "glm-4-flash");
        when(generationService.generateRepairVersion(eq(TASK_ID), any()))
                .thenReturn(new PatchGenerationService.GenerationOutcome(v2, 2),
                        new PatchGenerationService.GenerationOutcome(v3, 2),
                        new PatchGenerationService.GenerationOutcome(v4, 2));
        when(validationService.validateForRepair(102L)).thenReturn(validationView(601L, 102L, "TEST_FAILED",
                "TEST_FAILED", "mvn -o test 失败"));
        when(validationService.validateForRepair(103L)).thenReturn(validationView(602L, 103L, "TEST_FAILED",
                "TEST_FAILED", "mvn -o test 失败"));
        when(validationService.validateForRepair(104L)).thenReturn(validationView(603L, 104L, "TEST_FAILED",
                "TEST_FAILED", "mvn -o test 失败"));
        stubRoundInsert();

        service.runLoop(LOOP_ID);

        verify(generationService, times(3)).generateRepairVersion(eq(TASK_ID), any());
        verify(validationService, times(3)).validateForRepair(anyLong());
        verify(loopMapper).finish(eq(LOOP_ID), eq("EXHAUSTED"), eq(3), eq(104L), eq(4), eq(603L),
                eq("REPAIR_ROUNDS_EXHAUSTED"), anyString(), any(LocalDateTime.class));
        verify(loopMapper, never()).finish(eq(LOOP_ID), eq("PASSED"), anyInt(), any(), any(), any(), any(), any(),
                any());
    }

    @Test
    void runLoopGenerationRetryableFailureThenPassed() {
        PatchRepairLoop loop = loop("PENDING");
        stubLoopBase(loop);
        when(sandboxRunner.preflight(any())).thenReturn(null);
        PatchSuggestion failed = patchWithId(102L, "FAILED", 2, "glm-4-flash");
        failed.setErrorCode("NO_VALID_EDITS");
        failed.setErrorMessage("全部编辑未通过校验");
        PatchSuggestion v3 = patchWithId(103L, "READY", 3, "glm-4-flash");
        when(generationService.generateRepairVersion(eq(TASK_ID), any()))
                .thenReturn(new PatchGenerationService.GenerationOutcome(failed, 1),
                        new PatchGenerationService.GenerationOutcome(v3, 1));
        when(validationService.validateForRepair(103L))
                .thenReturn(validationView(602L, 103L, "PASSED", null, null));
        stubRoundInsert();

        service.runLoop(LOOP_ID);

        verify(generationService, times(2)).generateRepairVersion(eq(TASK_ID), any());
        verify(validationService).validateForRepair(103L);
        verify(loopMapper).finish(eq(LOOP_ID), eq("PASSED"), eq(2), eq(103L), eq(3), eq(602L), isNull(),
                isNull(), any(LocalDateTime.class));
        ArgumentCaptor<PatchRepairRound> rounds = ArgumentCaptor.forClass(PatchRepairRound.class);
        verify(roundMapper, times(2)).insert(rounds.capture());
        assertNull(rounds.getAllValues().get(1).getSourceValidationId());
        verify(roundMapper).markFinished(anyLong(), eq("FAILED"), eq("GENERATION"), eq(102L), eq(2), eq("glm-4-flash"),
                isNull(), isNull(), isNull(), isNull(), isNull(), eq(1), eq("NO_VALID_EDITS"), anyString(),
                any(LocalDateTime.class));
    }

    @Test
    void runLoopNonRetryableGenerationFailureStopsImmediately() {
        PatchRepairLoop loop = loop("PENDING");
        stubLoopBase(loop);
        when(sandboxRunner.preflight(any())).thenReturn(null);
        PatchSuggestion failed = patchWithId(102L, "FAILED", 2, "glm-4-flash");
        failed.setErrorCode("LLM_ERROR");
        failed.setErrorMessage("模型调用失败：余额不足");
        when(generationService.generateRepairVersion(eq(TASK_ID), any()))
                .thenReturn(new PatchGenerationService.GenerationOutcome(failed, 1));
        stubRoundInsert();

        service.runLoop(LOOP_ID);

        verify(generationService, times(1)).generateRepairVersion(eq(TASK_ID), any());
        verify(validationService, never()).validateForRepair(anyLong());
        verify(loopMapper).finish(eq(LOOP_ID), eq("FAILED"), eq(1), eq(102L), eq(2), isNull(), eq("LLM_ERROR"),
                anyString(), any(LocalDateTime.class));
    }

    @Test
    void runLoopNonRetryableValidationFailureStopsImmediately() {
        PatchRepairLoop loop = loop("PENDING");
        stubLoopBase(loop);
        when(sandboxRunner.preflight(any())).thenReturn(null);
        PatchSuggestion v2 = patchWithId(102L, "READY", 2, "glm-4-flash");
        when(generationService.generateRepairVersion(eq(TASK_ID), any()))
                .thenReturn(new PatchGenerationService.GenerationOutcome(v2, 1));
        when(validationService.validateForRepair(102L))
                .thenReturn(validationView(601L, 102L, "APPLY_FAILED", "APPLY_FAILED", "git apply 失败"));
        stubRoundInsert();

        service.runLoop(LOOP_ID);

        verify(generationService, times(1)).generateRepairVersion(eq(TASK_ID), any());
        verify(validationService, times(1)).validateForRepair(102L);
        verify(loopMapper).finish(eq(LOOP_ID), eq("FAILED"), eq(1), eq(102L), eq(2), eq(601L),
                eq("APPLY_FAILED"), anyString(), any(LocalDateTime.class));
    }

    @Test
    void runLoopStopsWhenSandboxBecomesUnavailableMidValidation() {
        PatchRepairLoop loop = loop("PENDING");
        stubLoopBase(loop);
        when(sandboxRunner.preflight(any())).thenReturn(null);
        PatchSuggestion v2 = patchWithId(102L, "READY", 2, "glm-4-flash");
        when(generationService.generateRepairVersion(eq(TASK_ID), any()))
                .thenReturn(new PatchGenerationService.GenerationOutcome(v2, 1));
        when(validationService.validateForRepair(102L))
                .thenThrow(new BizException(ErrorCode.SANDBOX_UNAVAILABLE, "沙箱不可用，已拒绝执行"));
        stubRoundInsert();

        service.runLoop(LOOP_ID);

        verify(generationService, times(1)).generateRepairVersion(eq(TASK_ID), any());
        verify(loopMapper).finish(eq(LOOP_ID), eq("FAILED"), eq(1), eq(102L), eq(2), isNull(),
                eq("SANDBOX_UNAVAILABLE"), anyString(), any(LocalDateTime.class));
        verify(roundMapper).markFinished(anyLong(), eq("FAILED"), eq("VALIDATION"), eq(102L), eq(2), anyString(),
                isNull(), isNull(), isNull(), isNull(), isNull(), eq(1), eq("SANDBOX_UNAVAILABLE"), anyString(),
                any(LocalDateTime.class));
    }

    @Test
    void runLoopEnforcesHardLlmBudgetGuard() {
        PatchRepairLoop loop = loop("PENDING");
        stubLoopBase(loop);
        when(sandboxRunner.preflight(any())).thenReturn(null);
        PatchSuggestion v2 = patchWithId(102L, "READY", 2, "glm-4-flash");
        when(generationService.generateRepairVersion(eq(TASK_ID), any()))
                .thenReturn(new PatchGenerationService.GenerationOutcome(v2, 3));
        stubRoundInsert();

        service.runLoop(LOOP_ID);

        verify(validationService, never()).validateForRepair(anyLong());
        verify(loopMapper).finish(eq(LOOP_ID), eq("FAILED"), eq(1), eq(102L), eq(2), isNull(),
                eq("LLM_BUDGET_EXCEEDED"), anyString(), any(LocalDateTime.class));
    }

    @Test
    void runLoopStopsIfTicketLeavesFixingAndNeverChangesTicketState() {
        PatchRepairLoop loop = loop("PENDING");
        stubLoopBase(loop);
        BugTicket waiting = ticket("WAITING_REVIEW");
        when(ticketMapper.findById(TICKET_ID)).thenReturn(waiting);

        service.runLoop(LOOP_ID);

        verify(sandboxRunner, never()).preflight(any());
        verify(generationService, never()).generateRepairVersion(anyLong(), any());
        verify(loopMapper).finish(eq(LOOP_ID), eq("FAILED"), eq(0), eq(INITIAL_PATCH_ID), eq(1),
                eq(INITIAL_VALIDATION_ID), eq("TICKET_STATE_CHANGED"), anyString(), any(LocalDateTime.class));
        verify(ticketMapper, never()).transitionStatus(anyLong(), anyString(), anyString(), anyInt(), any());
    }

    @Test
    void startIsIdempotentWhenConcurrentInsertHitsUniqueKey() {
        BugTicket ticket = ticket("FIXING");
        when(ticketService.requireActive(TICKET_ID)).thenReturn(ticket);
        stubResolved(ticket, patch("READY", 1, "glm-4-flash"), validation(INITIAL_VALIDATION_ID, "COMPILE_FAILED"));
        doThrow(new DuplicateKeyException("duplicate loop")).when(loopMapper).insert(any(PatchRepairLoop.class));
        PatchRepairLoop existing = loop("RUNNING");
        when(loopMapper.findByInitialPatch(TICKET_ID, TASK_ID, INITIAL_PATCH_ID)).thenReturn(existing);

        PatchRepairTrajectoryView view = service.startRepair(TICKET_ID);

        assertEquals(LOOP_ID, view.loop().id());
        verify(executor, never()).execute(any(Runnable.class));
        verify(generationService, never()).generateRepairVersion(anyLong(), any());
    }

    @Test
    void runLoopMarksRoundGeneratedAndValidatingBeforeValidation() {
        PatchRepairLoop loop = loop("PENDING");
        stubLoopBase(loop);
        when(sandboxRunner.preflight(any())).thenReturn(null);
        PatchSuggestion v2 = patchWithId(102L, "READY", 2, "glm-4-flash");
        when(generationService.generateRepairVersion(eq(TASK_ID), any()))
                .thenReturn(new PatchGenerationService.GenerationOutcome(v2, 1));
        when(validationService.validateForRepair(102L))
                .thenReturn(validationView(601L, 102L, "PASSED", null, null));
        stubRoundInsert();

        service.runLoop(LOOP_ID);

        InOrder order = inOrder(roundMapper, validationService);
        order.verify(roundMapper).markGenerating(eq(800L), any(LocalDateTime.class));
        order.verify(roundMapper).markGenerated(eq(800L), eq(102L), eq(2), eq("glm-4-flash"), eq(1));
        order.verify(validationService).validateForRepair(102L);
        verify(roundMapper).markFinished(eq(800L), eq("PASSED"), isNull(), eq(102L), eq(2), eq("glm-4-flash"),
                eq(601L), eq("PASSED"), isNull(), isNull(), isNull(), eq(1), isNull(), isNull(),
                any(LocalDateTime.class));
    }

    @Test
    void runLoopSanitizesGenerationExceptionBeforePersisting() {
        SecretScanner scanner = mock(SecretScanner.class);
        when(scanner.redactText(anyString(), anyInt())).thenThrow(new RuntimeException("redact boom"));
        PatchRepairService sanitizingService = serviceWith(
                new PatchRepairFeedbackBuilder(scanner, properties, new ObjectMapper()));
        PatchRepairLoop loop = loop("PENDING");
        stubLoopBase(loop);
        when(sandboxRunner.preflight(any())).thenReturn(null);
        when(generationService.generateRepairVersion(eq(TASK_ID), any()))
                .thenThrow(new RuntimeException("模型调用失败 password=supersecretvalue"));
        stubRoundInsert();

        sanitizingService.runLoop(LOOP_ID);

        ArgumentCaptor<String> roundMessage = ArgumentCaptor.forClass(String.class);
        verify(roundMapper).markFinished(anyLong(), eq("FAILED"), eq("GENERATION"), any(), any(), any(), any(),
                any(), any(), any(), any(), eq(0), eq("PATCH_REPAIR_ERROR"), roundMessage.capture(),
                any(LocalDateTime.class));
        assertEquals(PatchRepairFeedbackBuilder.REDACT_FAILED_PLACEHOLDER, roundMessage.getValue());
        assertFalse(roundMessage.getValue().contains("supersecretvalue"));
        ArgumentCaptor<String> loopMessage = ArgumentCaptor.forClass(String.class);
        verify(loopMapper).finish(eq(LOOP_ID), eq("FAILED"), eq(0), eq(INITIAL_PATCH_ID), eq(1),
                eq(INITIAL_VALIDATION_ID), eq("PATCH_REPAIR_ERROR"), loopMessage.capture(),
                any(LocalDateTime.class));
        assertEquals(PatchRepairFeedbackBuilder.REDACT_FAILED_PLACEHOLDER, loopMessage.getValue());
        assertFalse(loopMessage.getValue().contains("supersecretvalue"));
    }

    // ---------- trajectory ----------

    @Test
    void trajectoryEmptyLoopReportsCanStartForCompileFailedModelPatch() {
        BugTicket ticket = ticket("FIXING");
        when(ticketService.requireActive(TICKET_ID)).thenReturn(ticket);
        stubResolved(ticket, patch("READY", 1, "glm-4-flash"), validation(INITIAL_VALIDATION_ID, "COMPILE_FAILED"));
        when(loopMapper.findLatestByTicketId(TICKET_ID)).thenReturn(null);

        PatchRepairTrajectoryView view = service.getTrajectory(TICKET_ID);

        assertNull(view.loop());
        assertTrue(view.rounds().isEmpty());
        assertTrue(view.canStart());
        assertNull(view.startBlockReason());
        assertEquals(3, view.maxRounds());
        assertEquals("READY", view.latestPatchStatus());
    }

    @Test
    void trajectoryManualPatchIsNotStartable() {
        BugTicket ticket = ticket("FIXING");
        when(ticketService.requireActive(TICKET_ID)).thenReturn(ticket);
        stubResolved(ticket, patch("READY", 1, "manual-pay-fix"), validation(501L, "TEST_FAILED"));
        when(loopMapper.findLatestByTicketId(TICKET_ID)).thenReturn(null);

        PatchRepairTrajectoryView view = service.getTrajectory(TICKET_ID);

        assertFalse(view.canStart());
        assertTrue(view.startBlockReason().contains("manual-"));
    }

    @Test
    void trajectoryMapsRoundsFeedbackAndDiff() {
        BugTicket ticket = ticket("FIXING");
        when(ticketService.requireActive(TICKET_ID)).thenReturn(ticket);
        PatchSuggestion latest = patchWithId(103L, "READY", 3, "glm-4-flash");
        stubResolved(ticket, latest, validation(602L, "PASSED"));
        PatchRepairLoop loop = loop("PASSED");
        loop.setFinalPatchSuggestionId(103L);
        loop.setFinalPatchVersion(3);
        loop.setFinalValidationId(602L);
        loop.setRoundsUsed(2);
        when(loopMapper.findLatestByTicketId(TICKET_ID)).thenReturn(loop);
        PatchRepairRound round = new PatchRepairRound();
        round.setId(800L);
        round.setLoopId(LOOP_ID);
        round.setRoundNo(2);
        round.setStatus("PASSED");
        round.setSourcePatchSuggestionId(102L);
        round.setSourcePatchVersion(2);
        round.setSourceValidationId(601L);
        round.setFeedbackSummary("v2 TEST_FAILED");
        round.setFeedbackJson("{\"round\":2,\"sourcePatchVersion\":2,\"compileErrors\":[],\"failedTests\":[],"
                + "\"editRejections\":[]}");
        round.setGeneratedPatchSuggestionId(103L);
        round.setGeneratedPatchVersion(3);
        round.setPatchModelName("glm-4-flash");
        round.setValidationId(602L);
        round.setValidationStatus("PASSED");
        round.setLlmCallCount(2);
        when(roundMapper.findByLoopId(LOOP_ID)).thenReturn(List.of(round));
        when(patchMapper.findById(103L)).thenReturn(latest);

        PatchRepairTrajectoryView view = service.getTrajectory(TICKET_ID);

        assertFalse(view.canStart());
        assertTrue(view.startBlockReason().contains("PASSED"));
        assertEquals("PASSED", view.loop().status());
        assertEquals(1, view.rounds().size());
        assertEquals(DIFF, view.rounds().get(0).generatedPatchDiff());
        assertEquals("glm-4-flash", view.rounds().get(0).patchModelName());
        assertNotNull(view.rounds().get(0).feedback());
        assertEquals(2, view.rounds().get(0).llmCallCount());
    }

    // ---------- helpers ----------

    private PatchRepairService serviceWith(PatchRepairFeedbackBuilder feedbackBuilder) {
        return new PatchRepairService(ticketService, ticketMapper, investigationMapper, taskMapper, patchMapper,
                validationMapper, loopMapper, roundMapper, testQualityService, generationService, validationService,
                feedbackBuilder, sandboxRunner, properties, executor, new RepositoryMutationLock(),
                new ObjectMapper());
    }

    private void stubInsertLoop() {
        doAnswer(inv -> {
            PatchRepairLoop row = inv.getArgument(0);
            row.setId(LOOP_ID);
            return 1;
        }).when(loopMapper).insert(any(PatchRepairLoop.class));
        when(loopMapper.findById(LOOP_ID)).thenReturn(loop("PENDING"));
    }

    private void stubLoopBase(PatchRepairLoop loop) {
        when(loopMapper.findById(LOOP_ID)).thenReturn(loop);
        when(loopMapper.markRunning(eq(LOOP_ID), any(LocalDateTime.class))).thenReturn(1);
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING"));
        PatchSuggestion source = patchWithId(INITIAL_PATCH_ID, "READY", 1, "glm-4-flash");
        when(patchMapper.findById(INITIAL_PATCH_ID)).thenReturn(source);
        PatchValidation sourceValidation = validation(INITIAL_VALIDATION_ID, "COMPILE_FAILED");
        sourceValidation.setLogText("[ERROR] /work/src/main/java/a/A.java:[70,25] cannot find symbol\n");
        when(validationMapper.findById(INITIAL_VALIDATION_ID)).thenReturn(sourceValidation);
        when(testQualityService.getByValidationId(INITIAL_VALIDATION_ID)).thenReturn(null);
    }

    private void stubRoundInsert() {
        AtomicInteger ids = new AtomicInteger(800);
        doAnswer(inv -> {
            PatchRepairRound row = inv.getArgument(0);
            row.setId((long) ids.getAndIncrement());
            return 1;
        }).when(roundMapper).insert(any(PatchRepairRound.class));
        when(roundMapper.markGenerated(anyLong(), any(), any(), anyString(), anyInt())).thenReturn(1);
    }

    private void stubResolved(BugTicket ticket, PatchSuggestion patch, PatchValidation validation) {
        TicketInvestigation relation = new TicketInvestigation();
        relation.setTicketId(TICKET_ID);
        relation.setInvestigationTaskId(TASK_ID);
        when(investigationMapper.findLatestByTicketId(TICKET_ID)).thenReturn(relation);
        InvestigationTask task = new InvestigationTask();
        task.setId(TASK_ID);
        task.setStatus("CONCLUDED");
        task.setIndexJobId(18L);
        when(taskMapper.findById(TASK_ID)).thenReturn(task);
        when(patchMapper.findLatestByTaskId(TASK_ID)).thenReturn(patch);
        if (patch != null) {
            when(validationMapper.findLatestByPatchId(patch.getId())).thenReturn(validation);
        }
    }

    private static BugTicket ticket(String status) {
        BugTicket ticket = new BugTicket();
        ticket.setId(TICKET_ID);
        ticket.setStatus(status);
        ticket.setLockVersion(3);
        return ticket;
    }

    private static PatchRepairLoop loop(String status) {
        PatchRepairLoop loop = new PatchRepairLoop();
        loop.setId(LOOP_ID);
        loop.setTicketId(TICKET_ID);
        loop.setInvestigationTaskId(TASK_ID);
        loop.setInitialPatchSuggestionId(INITIAL_PATCH_ID);
        loop.setInitialPatchVersion(1);
        loop.setInitialValidationId(INITIAL_VALIDATION_ID);
        loop.setStatus(status);
        loop.setMaxRounds(3);
        loop.setRoundsUsed(0);
        return loop;
    }

    private static PatchSuggestion patch(String status, int version, String modelName) {
        PatchSuggestion patch = patchWithId(INITIAL_PATCH_ID, status, version, modelName);
        return patch;
    }

    private static PatchSuggestion patchWithId(Long id, String status, int version, String modelName) {
        PatchSuggestion patch = new PatchSuggestion();
        patch.setId(id);
        patch.setInvestigationTaskId(TASK_ID);
        patch.setVersion(version);
        patch.setStatus(status);
        patch.setModelName(modelName);
        patch.setDiffText(DIFF);
        return patch;
    }

    private static PatchSuggestion failedPatch(String errorCode) {
        PatchSuggestion patch = patchWithId(INITIAL_PATCH_ID, "FAILED", 1, "glm-4-flash");
        patch.setErrorCode(errorCode);
        patch.setErrorMessage("生成失败");
        patch.setDiffText(null);
        return patch;
    }

    private static PatchValidation validation(Long id, String status) {
        PatchValidation validation = new PatchValidation();
        validation.setId(id);
        validation.setStatus(status);
        return validation;
    }

    private static SandboxValidationView validationView(Long id, Long patchId, String status, String errorCode,
                                                        String errorMessage) {
        return new SandboxValidationView(id, patchId, 1, status, errorCode, errorMessage, null, 0, "image",
                1000L, null, null, null);
    }
}
