package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.PatchSuggestionMapper;
import com.lin.repopilot.model.dto.InvestigationReport;
import com.lin.repopilot.model.dto.PatchDownload;
import com.lin.repopilot.model.dto.PatchEditItem;
import com.lin.repopilot.model.dto.PatchSuggestionSummaryView;
import com.lin.repopilot.model.dto.PatchSuggestionView;
import com.lin.repopilot.model.dto.PatchValidationItem;
import com.lin.repopilot.model.dto.PatchValidationView;
import com.lin.repopilot.model.dto.ReportEvidenceItem;
import com.lin.repopilot.model.entity.IndexedFile;
import com.lin.repopilot.model.entity.InvestigationTask;
import com.lin.repopilot.model.entity.PatchSuggestion;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class PatchGenerationServiceTest {

    private static final long TASK_ID = 30L;
    private static final long SNAPSHOT_ID = 9L;
    private static final long INDEX_JOB_ID = 3L;
    private static final long PATCH_ID = 101L;
    private static final String JAVA_PATH = "src/main/java/a/A.java";
    private static final String A_JAVA = "package a;\n\npublic class A {\n    int x = 1;\n}\n";
    private static final String VALID_JSON = "{\"edits\":[{\"file\":\"src/main/java/a/A.java\","
            + "\"originalSnippet\":\"    int x = 1;\",\"replacementSnippet\":\"    int x = 2;\","
            + "\"rationale\":\"将默认值改为 2\"}]}";
    private static final String EXPECTED_DIFF = "--- a/src/main/java/a/A.java\n"
            + "+++ b/src/main/java/a/A.java\n"
            + "@@ -1,5 +1,5 @@\n"
            + " package a;\n"
            + " \n"
            + " public class A {\n"
            + "-    int x = 1;\n"
            + "+    int x = 2;\n"
            + " }\n";

    private PatchSuggestionMapper patchMapper;
    private InvestigationTaskMapper taskMapper;
    private IndexedFileMapper indexedFileMapper;
    private SourceService sourceService;
    private InvestigationLlmClient llmClient;
    private ThreadPoolTaskExecutor executor;
    private AppProperties properties;
    private ObjectMapper objectMapper;
    private PatchGenerationService service;

    @BeforeEach
    void setUp() {
        patchMapper = mock(PatchSuggestionMapper.class);
        taskMapper = mock(InvestigationTaskMapper.class);
        indexedFileMapper = mock(IndexedFileMapper.class);
        sourceService = mock(SourceService.class);
        llmClient = mock(InvestigationLlmClient.class);
        executor = mock(ThreadPoolTaskExecutor.class);
        properties = new AppProperties();
        objectMapper = new ObjectMapper();
        when(llmClient.modelName()).thenReturn("glm-4-flash");
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.sanitize(anyString())).thenAnswer(inv -> inv.getArgument(0));
        service = new PatchGenerationService(patchMapper, taskMapper, indexedFileMapper, sourceService,
                new PatchEditValidator(), new UnifiedDiffGenerator(), new PatchPromptBuilder(), llmClient,
                properties, executor, new RepositoryMutationLock(), objectMapper,
                new JavaParserSettings(properties));
    }

    @Test
    void startGenerationCreatesPendingRowAndSubmitsJob() throws Exception {
        stubEligibleTask();
        when(patchMapper.findActiveByTaskId(TASK_ID)).thenReturn(null);
        when(patchMapper.nextVersion(TASK_ID)).thenReturn(1);
        AtomicReference<PatchSuggestion> stored = new AtomicReference<>();
        doAnswer(inv -> {
            PatchSuggestion row = inv.getArgument(0);
            row.setId(PATCH_ID);
            stored.set(row);
            return 1;
        }).when(patchMapper).insert(any(PatchSuggestion.class));
        when(patchMapper.findById(PATCH_ID)).thenAnswer(inv -> stored.get());
        AtomicReference<Runnable> submitted = new AtomicReference<>();
        doAnswer(inv -> {
            submitted.set(inv.getArgument(0));
            return null;
        }).when(executor).execute(any(Runnable.class));

        PatchSuggestionView view = service.startGeneration(TASK_ID);

        assertEquals(PATCH_ID, view.id());
        assertEquals(TASK_ID, view.taskId());
        assertEquals(1, view.version());
        assertEquals("PENDING", view.status());
        assertEquals("glm-4-flash", view.modelName());
        assertNull(view.diff());
        assertNull(view.errorCode());
        assertNotNull(submitted.get());
        assertEquals("PENDING", stored.get().getStatus());
        assertEquals("glm-4-flash", stored.get().getModelName());
        verify(patchMapper, never()).markFailed(any(), anyString(), anyString(), any(), any(), any(), any());
    }

    @Test
    void startGenerationReusesActiveRowWithoutCreatingNewVersion() throws Exception {
        stubEligibleTask();
        PatchSuggestion active = patchRow(88L, 2, "GENERATING");
        when(patchMapper.findActiveByTaskId(TASK_ID)).thenReturn(active);

        PatchSuggestionView view = service.startGeneration(TASK_ID);

        assertEquals(88L, view.id());
        assertEquals(2, view.version());
        assertEquals("GENERATING", view.status());
        assertNull(view.diff());
        verify(patchMapper, never()).insert(any(PatchSuggestion.class));
        verify(patchMapper, never()).nextVersion(any());
        verify(executor, never()).execute(any(Runnable.class));
    }

    @Test
    void startGenerationRejectsMissingUnconcludedAndNoEligibleFiles() throws Exception {
        when(taskMapper.findById(TASK_ID)).thenReturn(null);
        BizException missing = assertThrows(BizException.class, () -> service.startGeneration(TASK_ID));
        assertEquals(ErrorCode.NOT_FOUND, missing.errorCode());

        InvestigationTask running = new InvestigationTask();
        running.setId(TASK_ID);
        running.setStatus("RUNNING");
        when(taskMapper.findById(TASK_ID)).thenReturn(running);
        BizException notConcluded = assertThrows(BizException.class, () -> service.startGeneration(TASK_ID));
        assertEquals(ErrorCode.PATCH_NOT_ALLOWED, notConcluded.errorCode());

        InvestigationTask concluded = concludedTask(reportJson(List.of(
                new ReportEvidenceItem("src/main/java/a/Missing.java", 1, 2, "note", null, null, null),
                new ReportEvidenceItem(".env", 1, 1, "secret", null, null, null))));
        when(taskMapper.findById(TASK_ID)).thenReturn(concluded);
        BizException noFiles = assertThrows(BizException.class, () -> service.startGeneration(TASK_ID));
        assertEquals(ErrorCode.PATCH_NO_ELIGIBLE_FILES, noFiles.errorCode());
        verify(patchMapper, never()).insert(any(PatchSuggestion.class));
        verify(patchMapper, never()).nextVersion(any());
        verify(executor, never()).execute(any(Runnable.class));
    }

    @Test
    void startGenerationMarksFailedWhenLlmNotConfigured() throws Exception {
        stubEligibleTask();
        when(llmClient.isConfigured()).thenReturn(false);
        when(patchMapper.findActiveByTaskId(TASK_ID)).thenReturn(null);
        when(patchMapper.nextVersion(TASK_ID)).thenReturn(3);
        AtomicReference<PatchSuggestion> stored = new AtomicReference<>();
        doAnswer(inv -> {
            PatchSuggestion row = inv.getArgument(0);
            row.setId(PATCH_ID);
            stored.set(row);
            return 1;
        }).when(patchMapper).insert(any(PatchSuggestion.class));
        doAnswer(inv -> {
            PatchSuggestion row = stored.get();
            row.setStatus("FAILED");
            row.setErrorCode(inv.getArgument(1));
            row.setErrorMessage(inv.getArgument(2));
            return 1;
        }).when(patchMapper).markFailed(any(), anyString(), anyString(), any(), any(), any(), any());
        when(patchMapper.findById(PATCH_ID)).thenAnswer(inv -> stored.get());

        PatchSuggestionView view = service.startGeneration(TASK_ID);

        assertEquals("FAILED", view.status());
        assertEquals("LLM_NOT_CONFIGURED", view.errorCode());
        assertTrue(view.errorMessage().contains("BIGMODEL_API_KEY"));
        verify(executor, never()).execute(any(Runnable.class));
        verify(patchMapper, never()).markGenerating(any(), any());
    }

    @Test
    void startGenerationMarksFailedWhenQueueRejects() throws Exception {
        stubEligibleTask();
        when(patchMapper.findActiveByTaskId(TASK_ID)).thenReturn(null);
        when(patchMapper.nextVersion(TASK_ID)).thenReturn(1);
        AtomicReference<PatchSuggestion> stored = new AtomicReference<>();
        doAnswer(inv -> {
            PatchSuggestion row = inv.getArgument(0);
            row.setId(PATCH_ID);
            stored.set(row);
            return 1;
        }).when(patchMapper).insert(any(PatchSuggestion.class));
        doAnswer(inv -> {
            PatchSuggestion row = stored.get();
            row.setStatus("FAILED");
            row.setErrorCode(inv.getArgument(1));
            row.setErrorMessage(inv.getArgument(2));
            return 1;
        }).when(patchMapper).markFailed(any(), anyString(), anyString(), any(), any(), any(), any());
        when(patchMapper.findById(PATCH_ID)).thenAnswer(inv -> stored.get());
        doThrow(new RejectedExecutionException("full")).when(executor).execute(any(Runnable.class));

        PatchSuggestionView view = service.startGeneration(TASK_ID);

        assertEquals("FAILED", view.status());
        assertEquals("PATCH_FAILED", view.errorCode());
        assertTrue(view.errorMessage().contains("队列已满"));
    }

    @Test
    void runJobGeneratesValidatedDiffAndMarksReady() throws Exception {
        stubEligibleTask();
        when(patchMapper.findById(PATCH_ID)).thenReturn(patchRow(PATCH_ID, 1, "PENDING"));
        when(patchMapper.markGenerating(eq(PATCH_ID), any(LocalDateTime.class))).thenReturn(1);
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response(VALID_JSON));
        when(patchMapper.markReady(eq(PATCH_ID), anyString(), anyString(), anyString(), any(), any()))
                .thenReturn(1);

        service.runJob(PATCH_ID);

        ArgumentCaptor<String> diff = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> edits = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> validation = ArgumentCaptor.forClass(String.class);
        verify(patchMapper).markReady(eq(PATCH_ID), diff.capture(), edits.capture(), validation.capture(),
                any(), any(LocalDateTime.class));
        assertEquals(EXPECTED_DIFF, diff.getValue());
        List<PatchEditItem> savedEdits = objectMapper.readValue(edits.getValue(),
                objectMapper.getTypeFactory().constructCollectionType(List.class, PatchEditItem.class));
        assertEquals(1, savedEdits.size());
        assertEquals(JAVA_PATH, savedEdits.get(0).file());
        assertEquals("将默认值改为 2", savedEdits.get(0).rationale());
        PatchValidationView savedValidation = objectMapper.readValue(validation.getValue(),
                PatchValidationView.class);
        assertEquals(1, savedValidation.submitted());
        assertEquals(1, savedValidation.accepted());
        assertEquals(0, savedValidation.rejected());
        assertEquals(List.of(JAVA_PATH), savedValidation.filesChanged());
        assertEquals("ACCEPTED", savedValidation.items().get(0).status());
        assertEquals(4, savedValidation.items().get(0).matchStartLine());
        assertEquals(4, savedValidation.items().get(0).matchEndLine());
        verify(patchMapper, never()).markFailed(any(), anyString(), anyString(), any(), any(), any(), any());
    }

    @Test
    void runJobFailsWithNoValidEditsWhenAllRejectedButKeepsDetails() throws Exception {
        stubEligibleTask();
        when(patchMapper.findById(PATCH_ID)).thenReturn(patchRow(PATCH_ID, 1, "PENDING"));
        when(patchMapper.markGenerating(eq(PATCH_ID), any(LocalDateTime.class))).thenReturn(1);
        String badJson = "{\"edits\":[{\"file\":\"src/main/java/a/A.java\","
                + "\"originalSnippet\":\"    int x = 999;\",\"replacementSnippet\":\"    int x = 2;\","
                + "\"rationale\":\"r\"}]}";
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response(badJson));
        when(patchMapper.markFailed(eq(PATCH_ID), anyString(), anyString(), anyString(), anyString(), any(),
                any(LocalDateTime.class))).thenReturn(1);

        service.runJob(PATCH_ID);

        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> edits = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> validation = ArgumentCaptor.forClass(String.class);
        verify(patchMapper).markFailed(eq(PATCH_ID), code.capture(), message.capture(), edits.capture(),
                validation.capture(), any(), any(LocalDateTime.class));
        assertEquals("NO_VALID_EDITS", code.getValue());
        assertTrue(message.getValue().contains("全部 1 条编辑未通过校验"), message.getValue());
        assertTrue(message.getValue().contains("originalSnippet 在文件原文中未找到"), message.getValue());
        assertTrue(edits.getValue().contains("    int x = 999;"));
        PatchValidationView savedValidation = objectMapper.readValue(validation.getValue(),
                PatchValidationView.class);
        assertEquals(1, savedValidation.rejected());
        assertEquals("REJECTED", savedValidation.items().get(0).status());
        verify(patchMapper, never()).markReady(any(), any(), any(), any(), any(), any());
    }

    @Test
    void runJobReportsEmptyEditsAsNoValidEdits() throws Exception {
        stubEligibleTask();
        when(patchMapper.findById(PATCH_ID)).thenReturn(patchRow(PATCH_ID, 1, "PENDING"));
        when(patchMapper.markGenerating(eq(PATCH_ID), any(LocalDateTime.class))).thenReturn(1);
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response("{\"edits\":[]}"));
        when(patchMapper.markFailed(eq(PATCH_ID), anyString(), anyString(), anyString(), anyString(), any(),
                any(LocalDateTime.class))).thenReturn(1);

        service.runJob(PATCH_ID);

        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(patchMapper).markFailed(eq(PATCH_ID), code.capture(), message.capture(), any(), any(), any(),
                any(LocalDateTime.class));
        assertEquals("NO_VALID_EDITS", code.getValue());
        assertTrue(message.getValue().contains("模型未返回任何编辑"), message.getValue());
    }

    @Test
    void runJobRepairsInvalidJsonOnceAndSucceeds() throws Exception {
        stubEligibleTask();
        when(patchMapper.findById(PATCH_ID)).thenReturn(patchRow(PATCH_ID, 1, "PENDING"));
        when(patchMapper.markGenerating(eq(PATCH_ID), any(LocalDateTime.class))).thenReturn(1);
        List<List<dev.langchain4j.data.message.ChatMessage>> seen = new ArrayList<>();
        when(llmClient.chat(any(ChatRequest.class))).thenAnswer(inv -> {
            ChatRequest request = inv.getArgument(0);
            seen.add(new ArrayList<>(request.messages()));
            return response(seen.size() == 1 ? "抱歉，我不能输出 JSON" : VALID_JSON);
        });
        when(patchMapper.markReady(eq(PATCH_ID), anyString(), anyString(), anyString(), any(), any()))
                .thenReturn(1);

        service.runJob(PATCH_ID);

        assertEquals(2, seen.size());
        assertEquals(2, seen.get(0).size());
        assertEquals(4, seen.get(1).size());
        assertTrue(seen.get(1).get(2) instanceof AiMessage);
        String repairPrompt = ((dev.langchain4j.data.message.UserMessage) seen.get(1).get(3)).singleText();
        assertTrue(repairPrompt.contains("上一次输出无法解析为合法编辑列表"), repairPrompt);
        assertTrue(repairPrompt.contains("输出不是 JSON 对象"), repairPrompt);
        verify(patchMapper).markReady(eq(PATCH_ID), anyString(), anyString(), anyString(), any(), any());
        verify(patchMapper, never()).markFailed(any(), anyString(), anyString(), any(), any(), any(), any());
    }

    @Test
    void runJobFailsWithPatchInvalidWhenRepairExhausted() throws Exception {
        stubEligibleTask();
        when(patchMapper.findById(PATCH_ID)).thenReturn(patchRow(PATCH_ID, 1, "PENDING"));
        when(patchMapper.markGenerating(eq(PATCH_ID), any(LocalDateTime.class))).thenReturn(1);
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response("not json at all"));
        when(patchMapper.markFailed(eq(PATCH_ID), anyString(), anyString(), any(), any(), any(),
                any(LocalDateTime.class))).thenReturn(1);

        service.runJob(PATCH_ID);

        verify(llmClient, times(2)).chat(any(ChatRequest.class));
        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(patchMapper).markFailed(eq(PATCH_ID), code.capture(), message.capture(), any(), any(), any(),
                any(LocalDateTime.class));
        assertEquals("PATCH_INVALID", code.getValue());
        assertTrue(message.getValue().startsWith("模型输出无法解析为编辑列表："), message.getValue());
        assertTrue(message.getValue().contains("输出不是 JSON 对象"), message.getValue());
        verify(patchMapper, never()).markReady(any(), anyString(), anyString(), anyString(), any(), any());
    }

    @Test
    void runJobSanitizesLlmFailureAndMarksLlmError() throws Exception {
        stubEligibleTask();
        when(patchMapper.findById(PATCH_ID)).thenReturn(patchRow(PATCH_ID, 1, "PENDING"));
        when(patchMapper.markGenerating(eq(PATCH_ID), any(LocalDateTime.class))).thenReturn(1);
        when(llmClient.chat(any(ChatRequest.class))).thenThrow(new IllegalStateException("upstream failed with key"));
        when(llmClient.sanitize(anyString())).thenReturn("模型服务返回永久错误[REDACTED]");
        when(patchMapper.markFailed(eq(PATCH_ID), anyString(), anyString(), any(), any(), any(),
                any(LocalDateTime.class))).thenReturn(1);

        service.runJob(PATCH_ID);

        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(patchMapper).markFailed(eq(PATCH_ID), code.capture(), message.capture(), any(), any(), any(),
                any(LocalDateTime.class));
        assertEquals("LLM_ERROR", code.getValue());
        assertEquals("模型调用失败：模型服务返回永久错误[REDACTED]", message.getValue());
    }

    @Test
    void runJobSkipsWhenNoLongerPending() {
        when(patchMapper.findById(PATCH_ID)).thenReturn(patchRow(PATCH_ID, 1, "PENDING"));
        when(patchMapper.markGenerating(eq(PATCH_ID), any(LocalDateTime.class))).thenReturn(0);

        service.runJob(PATCH_ID);

        verify(llmClient, never()).chat(any(ChatRequest.class));
        verify(patchMapper, never()).markReady(any(), anyString(), anyString(), anyString(), any(), any());
        verify(patchMapper, never()).markFailed(any(), anyString(), anyString(), any(), any(), any(), any());
    }

    @Test
    void runJobFailsWhenTaskNoLongerConcludedOrMissing() throws Exception {
        when(patchMapper.findById(PATCH_ID)).thenReturn(patchRow(PATCH_ID, 1, "PENDING"));
        when(patchMapper.markGenerating(eq(PATCH_ID), any(LocalDateTime.class))).thenReturn(1);
        when(patchMapper.markFailed(eq(PATCH_ID), anyString(), anyString(), any(), any(), any(),
                any(LocalDateTime.class))).thenReturn(1);
        InvestigationTask running = new InvestigationTask();
        running.setId(TASK_ID);
        running.setStatus("FAILED");
        when(taskMapper.findById(TASK_ID)).thenReturn(running);

        service.runJob(PATCH_ID);

        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(patchMapper).markFailed(eq(PATCH_ID), code.capture(), message.capture(), any(), any(), any(),
                any(LocalDateTime.class));
        assertEquals("PATCH_FAILED", code.getValue());
        assertTrue(message.getValue().contains("不是 CONCLUDED"), message.getValue());
        verify(llmClient, never()).chat(any(ChatRequest.class));

        when(taskMapper.findById(TASK_ID)).thenReturn(null);
        service.runJob(PATCH_ID);
        verify(patchMapper, times(2)).markFailed(eq(PATCH_ID), anyString(), anyString(), any(), any(), any(),
                any(LocalDateTime.class));
    }

    @Test
    void runJobRejectsSensitiveFileTargetButKeepsValidJavaEdit() throws Exception {
        stubEligibleTaskWithEvidence(List.of(
                new ReportEvidenceItem(JAVA_PATH, 3, 5, "x 赋值", null, null, null),
                new ReportEvidenceItem(".env", 1, 1, "包含配置", null, null, null)));
        when(patchMapper.findById(PATCH_ID)).thenReturn(patchRow(PATCH_ID, 1, "PENDING"));
        when(patchMapper.markGenerating(eq(PATCH_ID), any(LocalDateTime.class))).thenReturn(1);
        String json = "{\"edits\":["
                + "{\"file\":\".env\",\"originalSnippet\":\"A=1\",\"replacementSnippet\":\"A=2\","
                + "\"rationale\":\"改配置\"},"
                + "{\"file\":\"src/main/java/a/A.java\",\"originalSnippet\":\"    int x = 1;\","
                + "\"replacementSnippet\":\"    int x = 2;\",\"rationale\":\"修复默认值\"}]}";
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response(json));
        when(patchMapper.markReady(eq(PATCH_ID), anyString(), anyString(), anyString(), any(), any()))
                .thenReturn(1);

        service.runJob(PATCH_ID);

        ArgumentCaptor<String> validation = ArgumentCaptor.forClass(String.class);
        verify(patchMapper).markReady(eq(PATCH_ID), anyString(), anyString(), validation.capture(), any(), any());
        PatchValidationView saved = objectMapper.readValue(validation.getValue(), PatchValidationView.class);
        assertEquals(2, saved.submitted());
        assertEquals(1, saved.accepted());
        assertEquals(1, saved.rejected());
        PatchValidationItem rejected = saved.items().get(0);
        assertEquals(".env", rejected.file());
        assertEquals("REJECTED", rejected.status());
        assertEquals("敏感文件不可修改", rejected.reason());
        assertEquals("ACCEPTED", saved.items().get(1).status());
        assertEquals(List.of(JAVA_PATH), saved.filesChanged());
    }

    @Test
    void getLatestListVersionsAndDownloadFollowVersionRules() {
        InvestigationTask task = new InvestigationTask();
        task.setId(TASK_ID);
        when(taskMapper.findById(TASK_ID)).thenReturn(task);
        when(taskMapper.findById(999L)).thenReturn(null);

        BizException unknownTask = assertThrows(BizException.class, () -> service.getLatest(999L, null));
        assertEquals(ErrorCode.NOT_FOUND, unknownTask.errorCode());
        BizException badVersion = assertThrows(BizException.class, () -> service.getLatest(TASK_ID, 0));
        assertEquals(ErrorCode.INVALID_PARAMETER, badVersion.errorCode());
        when(patchMapper.findLatestByTaskId(TASK_ID)).thenReturn(null);
        BizException missing = assertThrows(BizException.class, () -> service.getLatest(TASK_ID, null));
        assertEquals(ErrorCode.PATCH_NOT_FOUND, missing.errorCode());

        PatchSuggestion ready = patchRow(12L, 2, "READY");
        ready.setDiffText("--- a/f\n+++ b/f\n@@ -1 +1 @@\n-a\n+b\n");
        ready.setEditsJson("[{\"index\":0,\"file\":\"f\",\"originalSnippet\":\"a\",\"replacementSnippet\":\"b\","
                + "\"rationale\":\"why\"}]");
        ready.setValidationJson("{\"submitted\":1,\"accepted\":1,\"rejected\":0,\"filesChanged\":[\"f\"],"
                + "\"items\":[{\"index\":0,\"file\":\"f\",\"status\":\"ACCEPTED\",\"reason\":null,"
                + "\"matchStartLine\":1,\"matchEndLine\":1}]}");
        when(patchMapper.findLatestByTaskId(TASK_ID)).thenReturn(ready);

        PatchSuggestionView latest = service.getLatest(TASK_ID, null);
        assertEquals(12L, latest.id());
        assertEquals(2, latest.version());
        assertEquals("READY", latest.status());
        assertEquals(ready.getDiffText(), latest.diff());
        assertEquals(1, latest.edits().size());
        assertEquals("why", latest.edits().get(0).rationale());
        assertNotNull(latest.validation());
        assertEquals(1, latest.validation().accepted());
        assertEquals("ACCEPTED", latest.validation().items().get(0).status());

        PatchSuggestion pending = patchRow(13L, 3, "PENDING");
        pending.setDiffText("should not leak");
        when(patchMapper.findByTaskIdAndVersion(TASK_ID, 3)).thenReturn(pending);
        PatchSuggestionView pendingView = service.getLatest(TASK_ID, 3);
        assertEquals("PENDING", pendingView.status());
        assertNull(pendingView.diff());
        assertTrue(pendingView.edits().isEmpty());
        assertNull(pendingView.validation());

        PatchSuggestion failed = patchRow(11L, 1, "FAILED");
        failed.setErrorCode("NO_VALID_EDITS");
        failed.setErrorMessage("全部被拒");
        when(patchMapper.findByTaskId(TASK_ID)).thenReturn(List.of(pending, ready, failed));
        List<PatchSuggestionSummaryView> versions = service.listVersions(TASK_ID);
        assertEquals(3, versions.size());
        assertEquals(3, versions.get(0).version());
        assertEquals(2, versions.get(1).version());
        assertEquals(1, versions.get(2).version());
        assertEquals("NO_VALID_EDITS", versions.get(2).errorCode());
        assertFalse(versions.stream().anyMatch(v -> v.status() == null));

        PatchDownload download = service.download(TASK_ID, null);
        assertEquals("repopilot-investigation-30-patch-v2.patch", download.filename());
        assertEquals(ready.getDiffText(), download.diffText());

        when(patchMapper.findByTaskIdAndVersion(TASK_ID, 3)).thenReturn(pending);
        BizException notReady = assertThrows(BizException.class, () -> service.download(TASK_ID, 3));
        assertEquals(ErrorCode.PATCH_NOT_READY, notReady.errorCode());
        BizException badDownloadVersion = assertThrows(BizException.class, () -> service.download(TASK_ID, 0));
        assertEquals(ErrorCode.INVALID_PARAMETER, badDownloadVersion.errorCode());
        PatchSuggestion blankReady = patchRow(14L, 4, "READY");
        blankReady.setDiffText("   ");
        when(patchMapper.findByTaskIdAndVersion(TASK_ID, 4)).thenReturn(blankReady);
        BizException blankDiff = assertThrows(BizException.class, () -> service.download(TASK_ID, 4));
        assertEquals(ErrorCode.PATCH_NOT_READY, blankDiff.errorCode());
        assertTrue(blankDiff.getMessage().contains("缺少 diff"), blankDiff.getMessage());
        BizException unknownTaskDownload = assertThrows(BizException.class, () -> service.download(999L, null));
        assertEquals(ErrorCode.NOT_FOUND, unknownTaskDownload.errorCode());
        when(patchMapper.findByTaskIdAndVersion(TASK_ID, 9)).thenReturn(null);
        BizException missingDownload = assertThrows(BizException.class, () -> service.download(TASK_ID, 9));
        assertEquals(ErrorCode.PATCH_NOT_FOUND, missingDownload.errorCode());
    }

    @Test
    void rejectsInvalidPatchConfig() {
        properties.getPatch().setMaxFiles(0);
        assertThrows(IllegalStateException.class, this::newService);
        properties.getPatch().setMaxFiles(3);
        properties.getPatch().setMaxRepairRounds(4);
        assertThrows(IllegalStateException.class, this::newService);
    }

    private PatchGenerationService newService() {
        return new PatchGenerationService(patchMapper, taskMapper, indexedFileMapper, sourceService,
                new PatchEditValidator(), new UnifiedDiffGenerator(), new PatchPromptBuilder(), llmClient,
                properties, executor, new RepositoryMutationLock(), objectMapper,
                new JavaParserSettings(properties));
    }

    private void stubEligibleTask() throws Exception {
        stubEligibleTaskWithEvidence(List.of(
                new ReportEvidenceItem(JAVA_PATH, 3, 5, "x 赋值错误", null, null, null)));
    }

    private void stubEligibleTaskWithEvidence(List<ReportEvidenceItem> evidence) throws Exception {
        InvestigationTask task = concludedTask(reportJson(evidence));
        when(taskMapper.findById(TASK_ID)).thenReturn(task);
        when(indexedFileMapper.findByJobIdAndPath(INDEX_JOB_ID, JAVA_PATH))
                .thenReturn(indexed(JAVA_PATH, "JAVA", "PARSED"));
        when(sourceService.readSourceText(SNAPSHOT_ID, JAVA_PATH)).thenReturn(A_JAVA);
    }

    private InvestigationTask concludedTask(String reportJson) {
        InvestigationTask task = new InvestigationTask();
        task.setId(TASK_ID);
        task.setSnapshotId(SNAPSHOT_ID);
        task.setIndexJobId(INDEX_JOB_ID);
        task.setStatus("CONCLUDED");
        task.setReportJson(reportJson);
        return task;
    }

    private String reportJson(List<ReportEvidenceItem> evidence) throws Exception {
        InvestigationReport report = new InvestigationReport("问题复述", List.of(), evidence, "影响范围",
                List.of("修复方向"), "HIGH", List.of(), null, List.of(), List.of(), false, 0);
        return objectMapper.writeValueAsString(report);
    }

    private static IndexedFile indexed(String path, String language, String parseStatus) {
        IndexedFile file = new IndexedFile();
        file.setPath(path);
        file.setLanguage(language);
        file.setParseStatus(parseStatus);
        return file;
    }

    private static PatchSuggestion patchRow(Long id, int version, String status) {
        PatchSuggestion row = new PatchSuggestion();
        row.setId(id);
        row.setInvestigationTaskId(TASK_ID);
        row.setVersion(version);
        row.setStatus(status);
        row.setModelName("glm-4-flash");
        row.setCreatedAt(LocalDateTime.now());
        return row;
    }

    private static ChatResponse response(String text) {
        return ChatResponse.builder().aiMessage(AiMessage.from(text)).build();
    }
}
