package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.PatchSuggestionMapper;
import com.lin.repopilot.model.dto.InvestigationReport;
import com.lin.repopilot.model.dto.PatchRepairFeedback;
import com.lin.repopilot.model.dto.ReportEvidenceItem;
import com.lin.repopilot.model.dto.RuntimeBusinessRecordView;
import com.lin.repopilot.model.dto.RuntimeEvidenceBundleView;
import com.lin.repopilot.model.dto.RuntimeLogView;
import com.lin.repopilot.model.entity.IndexedFile;
import com.lin.repopilot.model.entity.InvestigationTask;
import com.lin.repopilot.model.entity.PatchSuggestion;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class PatchGenerationRepairTest {

    private static final long TASK_ID = 59L;
    private static final long SNAPSHOT_ID = 16L;
    private static final long INDEX_JOB_ID = 18L;
    private static final long PATCH_ID = 101L;
    private static final String JAVA_PATH = "src/main/java/a/A.java";
    private static final String A_JAVA = "package a;\n\npublic class A {\n    int x = 1;\n}\n";
    private static final String VALID_JSON = "{\"edits\":[{\"file\":\"src/main/java/a/A.java\","
            + "\"originalSnippet\":\"    int x = 1;\",\"replacementSnippet\":\"    int x = 2;\","
            + "\"rationale\":\"将默认值改为 2\"}]}";

    private PatchSuggestionMapper patchMapper;
    private InvestigationTaskMapper taskMapper;
    private IndexedFileMapper indexedFileMapper;
    private SourceService sourceService;
    private InvestigationLlmClient llmClient;
    private ThreadPoolTaskExecutor executor;
    private AppProperties properties;
    private ObjectMapper objectMapper;
    private RuntimeEvidenceService runtimeEvidenceService;
    private PatchSymbolValidator symbolValidator;
    private PatchGenerationService service;
    private AtomicReference<PatchSuggestion> stored;

    @BeforeEach
    void setUp() throws Exception {
        patchMapper = mock(PatchSuggestionMapper.class);
        taskMapper = mock(InvestigationTaskMapper.class);
        indexedFileMapper = mock(IndexedFileMapper.class);
        sourceService = mock(SourceService.class);
        llmClient = mock(InvestigationLlmClient.class);
        executor = mock(ThreadPoolTaskExecutor.class);
        properties = new AppProperties();
        objectMapper = new ObjectMapper();
        runtimeEvidenceService = mock(RuntimeEvidenceService.class);
        symbolValidator = mock(PatchSymbolValidator.class);
        when(llmClient.modelName()).thenReturn("glm-4-flash");
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.sanitize(anyString())).thenAnswer(inv -> inv.getArgument(0));
        service = new PatchGenerationService(patchMapper, taskMapper, indexedFileMapper, sourceService,
                new PatchEditValidator(), new UnifiedDiffGenerator(), new PatchPromptBuilder(), llmClient,
                properties, executor, new RepositoryMutationLock(), objectMapper,
                new JavaParserSettings(properties));
        service.setRuntimeEvidenceService(runtimeEvidenceService);
        service.setSymbolValidator(symbolValidator);

        InvestigationReport report = new InvestigationReport("问题复述", List.of(),
                List.of(new ReportEvidenceItem(JAVA_PATH, 3, 5, "x 赋值错误", null, null, null)),
                "影响范围", List.of("修复方向"), "HIGH", List.of(), null, List.of(), List.of(), false, 0);
        InvestigationTask task = new InvestigationTask();
        task.setId(TASK_ID);
        task.setSnapshotId(SNAPSHOT_ID);
        task.setIndexJobId(INDEX_JOB_ID);
        task.setStatus("CONCLUDED");
        task.setReportJson(objectMapper.writeValueAsString(report));
        when(taskMapper.findById(TASK_ID)).thenReturn(task);
        IndexedFile indexed = new IndexedFile();
        indexed.setPath(JAVA_PATH);
        indexed.setLanguage("JAVA");
        indexed.setParseStatus("PARSED");
        when(indexedFileMapper.findByJobIdAndPath(INDEX_JOB_ID, JAVA_PATH)).thenReturn(indexed);
        when(sourceService.readSourceText(SNAPSHOT_ID, JAVA_PATH)).thenReturn(A_JAVA);
        when(patchMapper.nextVersion(TASK_ID)).thenReturn(2);
        when(symbolValidator.validate(anyString(), anyString(), any())).thenReturn(List.of());
        stored = new AtomicReference<>();
        doAnswer(inv -> {
            PatchSuggestion row = inv.getArgument(0);
            row.setId(PATCH_ID);
            row.setCreatedAt(LocalDateTime.now());
            stored.set(row);
            return 1;
        }).when(patchMapper).insert(any(PatchSuggestion.class));
        when(patchMapper.findById(PATCH_ID)).thenAnswer(inv -> stored.get());
        when(patchMapper.markGenerating(eq(PATCH_ID), any(LocalDateTime.class))).thenAnswer(inv -> {
            stored.get().setStatus("GENERATING");
            return 1;
        });
        when(patchMapper.markReady(eq(PATCH_ID), anyString(), anyString(), anyString(), any(), any()))
                .thenAnswer(inv -> {
                    stored.get().setStatus("READY");
                    stored.get().setDiffText(inv.getArgument(1));
                    return 1;
                });
        when(patchMapper.markFailed(eq(PATCH_ID), anyString(), anyString(), any(), any(), any(), any()))
                .thenAnswer(inv -> {
                    stored.get().setStatus("FAILED");
                    stored.get().setErrorCode(inv.getArgument(1));
                    stored.get().setErrorMessage(inv.getArgument(2));
                    stored.get().setEditsJson(inv.getArgument(3));
                    stored.get().setValidationJson(inv.getArgument(4));
                    return 1;
                });
    }

    @Test
    void repairGenerationCreatesNextVersionAndInjectsRuntimeAndRepairContext() {
        when(runtimeEvidenceService.getRuntimeEvidenceForTask(TASK_ID)).thenReturn(new RuntimeEvidenceBundleView(
                TASK_ID, null, "tr-1", List.of(), List.of(),
                List.of(new RuntimeLogView("log-1", "mall-pay", "tr-1", "ERROR", "duplicate_credit_detected",
                        "duplicate credits", "2026-12-28T20:00:00", "2026-12-28T20:00:01", "push", false, "now")),
                List.of(new RuntimeBusinessRecordView(47L, "mall-pay", "LEDGER_ENTRY", "LEDGER:1002", "tr-1",
                        "2026-12-28T20:00:00", "2026-12-28T20:00:01", "{\"amount\":100}", false, "now")),
                "now"));
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response(VALID_JSON));
        PatchRepairFeedback feedback = new PatchRepairFeedback(1, 1, 501L, "COMPILE_FAILED", null, "compile failed",
                List.of(), List.of(), null, List.of(), null);

        PatchGenerationService.GenerationOutcome outcome = service.generateRepairVersion(TASK_ID,
                new PatchPromptBuilder.RepairContext(1, "v1 COMPILE_FAILED", feedback,
                        "--- a/src/main/java/a/A.java\n+++ b/src/main/java/a/A.java\n@@ -1 +1 @@\n-old\n+new\n"));

        assertEquals("READY", outcome.patch().getStatus());
        assertEquals(2, outcome.patch().getVersion());
        assertEquals(1, outcome.llmCalls());
        ArgumentCaptor<ChatRequest> captor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(llmClient).chat(captor.capture());
        String userPrompt = captor.getValue().messages().stream()
                .filter(m -> m instanceof dev.langchain4j.data.message.UserMessage)
                .map(m -> ((dev.langchain4j.data.message.UserMessage) m).singleText())
                .findFirst().orElse("");
        assertTrue(userPrompt.contains("自动修复第 1 轮"));
        assertTrue(userPrompt.contains("log-1"));
        assertTrue(userPrompt.contains("LEDGER:1002"));
        assertTrue(userPrompt.contains("--- a/src/main/java/a/A.java"));
        verify(symbolValidator).validate(anyString(), anyString(), eq(INDEX_JOB_ID));
    }

    @Test
    void ordinaryFirstVersionGenerationDoesNotInjectRuntimeEvidence() {
        PatchSuggestion pending = new PatchSuggestion();
        pending.setId(PATCH_ID);
        pending.setInvestigationTaskId(TASK_ID);
        pending.setVersion(1);
        pending.setStatus("PENDING");
        stored.set(pending);
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response(VALID_JSON));

        service.runJob(PATCH_ID);

        verify(runtimeEvidenceService, never()).getRuntimeEvidenceForTask(anyLong());
        ArgumentCaptor<ChatRequest> captor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(llmClient).chat(captor.capture());
        String userPrompt = captor.getValue().messages().stream()
                .filter(m -> m instanceof dev.langchain4j.data.message.UserMessage)
                .map(m -> ((dev.langchain4j.data.message.UserMessage) m).singleText())
                .findFirst().orElse("");
        assertFalse(userPrompt.contains("RUNTIME_EVIDENCE"));
    }

    @Test
    void repairGenerationRetriesInvalidJsonOnceAndCountsTwoChatCalls() {
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response("not json"), response(VALID_JSON));
        PatchGenerationService.GenerationOutcome outcome = service.generateRepairVersion(TASK_ID,
                new PatchPromptBuilder.RepairContext(1, "s", null, null));

        assertEquals("READY", outcome.patch().getStatus());
        assertEquals(2, outcome.llmCalls());
        verify(llmClient, times(2)).chat(any(ChatRequest.class));
    }

    @Test
    void repairGenerationNeverExceedsTwoChatCallsEvenIfGlobalRepairRoundsIsHigher() {
        properties.getPatch().setMaxRepairRounds(3);
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response("not json"));
        PatchGenerationService.GenerationOutcome outcome = service.generateRepairVersion(TASK_ID,
                new PatchPromptBuilder.RepairContext(1, "s", null, null));

        assertEquals("FAILED", outcome.patch().getStatus());
        assertEquals("PATCH_INVALID", outcome.patch().getErrorCode());
        assertEquals(2, outcome.llmCalls());
        verify(llmClient, times(2)).chat(any(ChatRequest.class));
    }

    @Test
    void symbolValidatorRejectionFailsGenerationWithNoValidEdits() {
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response(VALID_JSON));
        when(symbolValidator.validate(anyString(), anyString(), eq(INDEX_JOB_ID)))
                .thenReturn(List.of("应用编辑后调用了索引中不存在的方法：isCreditProcessed"));
        PatchGenerationService.GenerationOutcome outcome = service.generateRepairVersion(TASK_ID,
                new PatchPromptBuilder.RepairContext(1, "s", null, null));

        assertEquals("FAILED", outcome.patch().getStatus());
        assertEquals("NO_VALID_EDITS", outcome.patch().getErrorCode());
        assertTrue(outcome.patch().getErrorMessage().contains("isCreditProcessed"));
        assertEquals(1, outcome.llmCalls());
        assertNotNull(outcome.patch().getValidationJson());
    }

    private static ChatResponse response(String text) {
        return ChatResponse.builder().aiMessage(AiMessage.from(text)).build();
    }
}
