package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.CodeSymbolMapper;
import com.lin.repopilot.mapper.ImpactAnalysisMapper;
import com.lin.repopilot.mapper.ImpactItemMapper;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.ImpactAnalysisView;
import com.lin.repopilot.model.dto.ImpactOperatorRequest;
import com.lin.repopilot.model.entity.ImpactAnalysis;
import com.lin.repopilot.model.entity.ImpactItem;
import com.lin.repopilot.model.entity.IndexedFile;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

class ImpactInferenceServiceTest {

    private static final long ANALYSIS_ID = 500L;
    private static final long TICKET_ID = 1L;
    private static final long REPO_ID = 13L;
    private static final long JOB_ID = 12L;
    private static final String CALLBACK_PATH = "src/main/java/com/mall/pay/service/PayCallbackService.java";
    private static final String FAKE_KEY = "ABCDEF1234567890";

    private ImpactAnalysisMapper analysisMapper;
    private ImpactItemMapper itemMapper;
    private IndexedFileMapper indexedFileMapper;
    private InvestigationLlmClient llmClient;
    private ImpactAnalysisService analysisService;
    private Executor executor;
    private ImpactInferenceWorker worker;
    private ImpactInferenceService service;
    private ImpactAnalysis analysis;
    private ImpactAnalysisView stubView;
    private final List<ImpactItem> stored = new ArrayList<>();

    @BeforeEach
    void setUp() {
        analysisMapper = mock(ImpactAnalysisMapper.class);
        itemMapper = mock(ImpactItemMapper.class);
        indexedFileMapper = mock(IndexedFileMapper.class);
        llmClient = mock(InvestigationLlmClient.class);
        analysisService = mock(ImpactAnalysisService.class);
        executor = mock(Executor.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        AppProperties properties = new AppProperties();
        TicketTextProcessor textProcessor = new TicketTextProcessor(new SecretScanner(properties), properties);
        BusinessContextSupport support = new BusinessContextSupport(textProcessor, mock(SnapshotMapper.class),
                mock(IndexJobMapper.class), mock(CodeSymbolMapper.class));
        worker = new ImpactInferenceWorker(analysisMapper, itemMapper, indexedFileMapper, llmClient,
                new ObjectMapper(), textProcessor, txManager);
        service = new ImpactInferenceService(analysisService, analysisMapper, worker, llmClient, executor, support);

        analysis = new ImpactAnalysis();
        analysis.setId(ANALYSIS_ID);
        analysis.setTicketId(TICKET_ID);
        analysis.setRepositoryId(REPO_ID);
        analysis.setBaseSnapshotId(11L);
        analysis.setBaseIndexJobId(JOB_ID);
        analysis.setGeneratedBy("taylor");
        analysis.setInferenceStatus("NOT_REQUESTED");
        when(analysisService.requireActiveAnalysis(ANALYSIS_ID)).thenReturn(analysis);
        when(analysisService.requireAnalysis(ANALYSIS_ID)).thenReturn(analysis);
        stubView = new ImpactAnalysisView(ANALYSIS_ID, TICKET_ID, REPO_ID, 11L, "sha", JOB_ID, "taylor",
                "NOT_REQUESTED", null, null, null, null, null, 1, 0, 0, null, null, List.of());
        when(analysisService.getAnalysisView(ANALYSIS_ID)).thenReturn(stubView);

        when(analysisMapper.findById(ANALYSIS_ID)).thenReturn(analysis);
        when(analysisMapper.markInferenceGenerating(ANALYSIS_ID)).thenReturn(1);
        when(analysisMapper.markInferenceReady(anyLong(), any(), any(), any())).thenReturn(1);
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.modelName()).thenReturn("glm-4-flash");
        when(llmClient.sanitize(anyString())).thenAnswer(inv -> inv.getArgument(0));
        stored.add(staticItem());
        when(itemMapper.findByAnalysisId(ANALYSIS_ID)).thenReturn(stored);
        when(itemMapper.batchInsert(anyList())).thenAnswer(inv -> {
            List<ImpactItem> list = inv.getArgument(0);
            long id = 900L;
            for (ImpactItem item : list) {
                item.setId(id++);
                stored.add(item);
            }
            return list.size();
        });
        IndexedFile callbackFile = new IndexedFile();
        callbackFile.setId(3L);
        callbackFile.setIndexJobId(JOB_ID);
        callbackFile.setPath(CALLBACK_PATH);
        callbackFile.setLineCount(19);
        when(indexedFileMapper.findByJobIdAndPath(JOB_ID, CALLBACK_PATH)).thenReturn(callbackFile);
    }

    // ---------- request orchestration ----------

    @Test
    void unconfiguredModelMarksSkippedNoLlmWithoutCallingModelOrFabricatingItems() {
        when(llmClient.isConfigured()).thenReturn(false);

        ImpactInferenceService.InferenceResult result =
                service.requestInference(ANALYSIS_ID, new ImpactOperatorRequest("taylor"));

        assertFalse(result.configured());
        assertSame(stubView, result.analysis());
        verify(analysisMapper).markInferenceSkipped(eq(ANALYSIS_ID), eq("glm-4-flash"),
                eq("未配置 BIGMODEL_API_KEY，未调用模型，未生成任何推断项；静态事实保持不变"));
        verify(analysisMapper, never()).markInferencePending(anyLong(), any());
        verify(executor, never()).execute(any());
        verify(llmClient, never()).chat(any());
        verify(itemMapper, never()).batchInsert(anyList());
        assertEquals(1, stored.size());
    }

    @Test
    void unconfiguredModelDoesNotOverwriteRunningOrReadyAnalysis() {
        when(llmClient.isConfigured()).thenReturn(false);
        for (String status : List.of("READY", "PENDING", "GENERATING")) {
            analysis.setInferenceStatus(status);

            ImpactInferenceService.InferenceResult result =
                    service.requestInference(ANALYSIS_ID, new ImpactOperatorRequest("taylor"));

            assertFalse(result.configured());
            assertSame(stubView, result.analysis());
        }
        verify(analysisMapper, never()).markInferenceSkipped(anyLong(), any(), any());
        verify(analysisMapper, never()).markInferencePending(anyLong(), any());
        verify(executor, never()).execute(any());
    }

    @Test
    void configuredModelQueuesWorkerAndReturnsAccepted() {
        when(analysisMapper.markInferencePending(ANALYSIS_ID, "glm-4-flash")).thenReturn(1);

        ImpactInferenceService.InferenceResult result =
                service.requestInference(ANALYSIS_ID, new ImpactOperatorRequest("taylor"));

        assertTrue(result.configured());
        assertSame(stubView, result.analysis());
        verify(analysisMapper).markInferencePending(ANALYSIS_ID, "glm-4-flash");
        ArgumentCaptor<Runnable> taskCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(executor).execute(taskCaptor.capture());
        assertNotNull(taskCaptor.getValue());
        verify(analysisMapper, never()).markInferenceSkipped(anyLong(), any(), any());
    }

    @Test
    void configuredModelIsIdempotentWhenAlreadyPendingGeneratingOrReady() {
        for (String status : List.of("PENDING", "GENERATING", "READY")) {
            analysis.setInferenceStatus(status);

            ImpactInferenceService.InferenceResult result =
                    service.requestInference(ANALYSIS_ID, new ImpactOperatorRequest("taylor"));

            assertTrue(result.configured());
        }
        verify(analysisMapper, never()).markInferencePending(anyLong(), any());
        verify(executor, never()).execute(any());
    }

    @Test
    void rejectedQueueMarksInferenceFailed() {
        when(analysisMapper.markInferencePending(ANALYSIS_ID, "glm-4-flash")).thenReturn(1);
        org.mockito.Mockito.doThrow(new RejectedExecutionException("full")).when(executor).execute(any());

        ImpactInferenceService.InferenceResult result =
                service.requestInference(ANALYSIS_ID, new ImpactOperatorRequest("taylor"));

        assertTrue(result.configured());
        verify(analysisMapper).markInferenceFailed(ANALYSIS_ID, "INFERENCE_FAILED",
                "模型推断队列已满（队列容量 2），任务被拒绝执行", null);
    }

    @Test
    void inferenceRequestValidatesBodyOperatorAndAnalysis() {
        BizException nullBody = assertThrows(BizException.class, () -> service.requestInference(ANALYSIS_ID, null));
        assertEquals(ErrorCode.INVALID_PARAMETER, nullBody.errorCode());
        BizException blank = assertThrows(BizException.class,
                () -> service.requestInference(ANALYSIS_ID, new ImpactOperatorRequest("  ")));
        assertEquals(ErrorCode.INVALID_PARAMETER, blank.errorCode());

        when(analysisService.requireActiveAnalysis(999L))
                .thenThrow(new BizException(ErrorCode.IMPACT_ANALYSIS_NOT_FOUND, "影响分析不存在"));
        BizException missing = assertThrows(BizException.class,
                () -> service.requestInference(999L, new ImpactOperatorRequest("taylor")));
        assertEquals(ErrorCode.IMPACT_ANALYSIS_NOT_FOUND, missing.errorCode());

        when(analysisService.requireActiveAnalysis(ANALYSIS_ID))
                .thenThrow(new BizException(ErrorCode.TICKET_NOT_FOUND, "工单不存在"));
        BizException deletedTicket = assertThrows(BizException.class,
                () -> service.requestInference(ANALYSIS_ID, new ImpactOperatorRequest("taylor")));
        assertEquals(ErrorCode.TICKET_NOT_FOUND, deletedTicket.errorCode());

        verify(executor, never()).execute(any());
        verify(analysisMapper, never()).markInferencePending(anyLong(), any());
        verify(analysisMapper, never()).markInferenceSkipped(anyLong(), any(), any());
    }

    // ---------- worker execution ----------

    @Test
    void workerPersistsValidInferenceItemsSeparatelyAndMarksReady() {
        String json = "{\"inferences\":["
                + "{\"category\":\"RISK\",\"title\":\"缺少幂等校验可能导致重复入账\","
                + "\"detail\":\"PayCallbackService.handle 重复通知时重复调用 PayAccountService.credit。\","
                + "\"filePath\":\"" + CALLBACK_PATH + "\",\"startLine\":17,\"endLine\":17},"
                + "{\"category\":\"TEST_FILE\",\"title\":\"建议补充回调幂等测试\","
                + "\"detail\":\"当前基线索引中无测试文件覆盖重复 notifyId 场景。\"}]}";
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response(json));

        worker.runJob(ANALYSIS_ID);

        ArgumentCaptor<ChatRequest> requestCaptor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(llmClient).chat(requestCaptor.capture());
        ChatRequest request = requestCaptor.getValue();
        assertTrue(request.toolSpecifications() == null || request.toolSpecifications().isEmpty());
        assertEquals(2, request.messages().size());
        assertTrue(request.messages().get(0) instanceof SystemMessage);
        ChatMessage userMessage = request.messages().get(1);
        assertTrue(userMessage instanceof UserMessage);
        String prompt = ((UserMessage) userMessage).singleText();
        assertTrue(prompt.contains("支付回调"));
        assertTrue(prompt.contains("RESOLVED"));
        assertTrue(prompt.contains("不得基于 UNRESOLVED"));
        assertTrue(prompt.contains("不可信数据"));

        assertEquals(3, stored.size());
        ImpactItem first = stored.get(1);
        assertEquals("LLM_INFERENCE", first.getItemStatus());
        assertEquals("RISK", first.getCategory());
        assertEquals("缺少幂等校验可能导致重复入账", first.getTitle());
        assertEquals(CALLBACK_PATH, first.getEvidenceFile());
        assertEquals(17, first.getEvidenceStartLine());
        assertEquals(17, first.getEvidenceEndLine());
        assertEquals(JOB_ID, first.getEvidenceIndexJobId());
        assertNull(first.getConfirmedBy());
        ImpactItem second = stored.get(2);
        assertEquals("LLM_INFERENCE", second.getItemStatus());
        assertEquals("TEST_FILE", second.getCategory());
        assertNull(second.getEvidenceFile());
        assertNull(second.getEvidenceIndexJobId());
        assertEquals("STATIC_FACT", stored.get(0).getItemStatus());
        assertEquals("支付回调", stored.get(0).getTitle());

        verify(itemMapper).batchInsert(anyList());
        verify(analysisMapper).refreshCounts(ANALYSIS_ID);
        verify(analysisMapper).markInferenceReady(eq(ANALYSIS_ID), eq("glm-4-flash"), isNull(), any());
        verify(analysisMapper, never()).markInferenceFailed(anyLong(), any(), any(), any());
    }

    @Test
    void workerMasksSecretsInInferenceText() {
        String json = "{\"inferences\":[{\"category\":\"RISK\",\"title\":\"api_key=" + FAKE_KEY + " 风险\","
                + "\"detail\":\"建议检查配置 api_key=" + FAKE_KEY + " 是否泄露\"}]}";
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response(json));

        worker.runJob(ANALYSIS_ID);

        assertEquals(2, stored.size());
        ImpactItem inserted = stored.get(1);
        assertFalse(inserted.getTitle().contains(FAKE_KEY));
        assertTrue(inserted.getTitle().contains("AB***90"));
        assertFalse(inserted.getDetail().contains(FAKE_KEY));
        assertTrue(inserted.getDetail().contains("AB***90"));
    }

    @Test
    void workerDropsInvalidInferencesAndKeepsPartialValidOnesWithNote() {
        String longTitle = "T".repeat(201);
        String longDetail = "D".repeat(2001);
        String json = "{\"inferences\":["
                + "{\"category\":\"RISK\",\"title\":\"有效推断\",\"detail\":\"有效说明\"},"
                + "{\"category\":\"HACK\",\"title\":\"非法类别\",\"detail\":\"x\"},"
                + "{\"category\":\"RISK\",\"title\":\"" + longTitle + "\",\"detail\":\"x\"},"
                + "{\"category\":\"RISK\",\"title\":\"超长说明\",\"detail\":\"" + longDetail + "\"},"
                + "{\"category\":\"RISK\",\"title\":\"伪造文件\",\"detail\":\"x\","
                + "\"filePath\":\"src/main/java/com/ghost/Ghost.java\",\"startLine\":1,\"endLine\":1},"
                + "{\"category\":\"RISK\",\"title\":\"越界行号\",\"detail\":\"x\","
                + "\"filePath\":\"" + CALLBACK_PATH + "\",\"startLine\":18,\"endLine\":999},"
                + "{\"category\":\"RISK\",\"title\":\"行号反转\",\"detail\":\"x\","
                + "\"filePath\":\"" + CALLBACK_PATH + "\",\"startLine\":19,\"endLine\":17},"
                + "{\"category\":\"RISK\",\"title\":\"无文件行号\",\"detail\":\"x\",\"startLine\":1,\"endLine\":1}"
                + "]}";
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response(json));

        worker.runJob(ANALYSIS_ID);

        assertEquals(2, stored.size());
        assertEquals("有效推断", stored.get(1).getTitle());
        assertEquals("LLM_INFERENCE", stored.get(1).getItemStatus());
        ArgumentCaptor<String> noteCaptor = ArgumentCaptor.forClass(String.class);
        verify(analysisMapper).markInferenceReady(eq(ANALYSIS_ID), eq("glm-4-flash"), noteCaptor.capture(), any());
        String note = noteCaptor.getValue();
        assertNotNull(note);
        assertTrue(note.contains("第 2 条"));
        assertTrue(note.contains("category 不在允许范围内"));
        assertTrue(note.contains("title 为空或超过 200 字符"));
        assertTrue(note.contains("detail 为空或超过 2000 字符"));
        assertTrue(note.contains("引用的文件不在基准索引中"));
        assertTrue(note.contains("行号超出文件行数"));
        assertTrue(note.contains("行号范围不合法"));
        assertTrue(note.contains("提供了行号但未提供有效 filePath"));
        verify(analysisMapper, never()).markInferenceFailed(anyLong(), any(), any(), any());
    }

    @Test
    void workerTruncatesMoreThanTenInferencesAndRecordsNote() {
        StringBuilder sb = new StringBuilder("{\"inferences\":[");
        for (int i = 0; i < 12; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"category\":\"RISK\",\"title\":\"推断").append(i).append("\",\"detail\":\"说明\"}");
        }
        sb.append("]}");
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response(sb.toString()));

        worker.runJob(ANALYSIS_ID);

        assertEquals(11, stored.size());
        ArgumentCaptor<String> noteCaptor = ArgumentCaptor.forClass(String.class);
        verify(analysisMapper).markInferenceReady(eq(ANALYSIS_ID), eq("glm-4-flash"), noteCaptor.capture(), any());
        assertNotNull(noteCaptor.getValue());
        assertTrue(noteCaptor.getValue().contains("已截取前 10 条"));
    }

    @Test
    void workerInvalidJsonFailsWithoutWritingInferenceItems() {
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response("not a json body"));

        worker.runJob(ANALYSIS_ID);

        verify(analysisMapper).markInferenceFailed(eq(ANALYSIS_ID), eq("INFERENCE_INVALID"),
                eq("模型输出不是合法的 JSON 推断结果（未写入任何推断项，静态事实保持不变）"), anyString());
        verify(itemMapper, never()).batchInsert(anyList());
        verify(analysisMapper, never()).markInferenceReady(anyLong(), any(), any(), any());
        assertEquals(1, stored.size());
        assertEquals("STATIC_FACT", stored.get(0).getItemStatus());
    }

    @Test
    void workerAllInvalidInferencesFailsWithoutWritingInferenceItems() {
        String json = "{\"inferences\":[{\"category\":\"BAD\",\"title\":\"x\",\"detail\":\"y\"},"
                + "{\"category\":\"RISK\",\"title\":\"\",\"detail\":\"y\"}]}";
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response(json));

        worker.runJob(ANALYSIS_ID);

        ArgumentCaptor<String> noteCaptor = ArgumentCaptor.forClass(String.class);
        verify(analysisMapper).markInferenceFailed(eq(ANALYSIS_ID), eq("INFERENCE_INVALID"),
                eq("模型输出无有效推断项（未写入任何推断项，静态事实保持不变）"), noteCaptor.capture());
        assertNotNull(noteCaptor.getValue());
        assertTrue(noteCaptor.getValue().contains("category 不在允许范围内"));
        verify(itemMapper, never()).batchInsert(anyList());
        verify(analysisMapper, never()).markInferenceReady(anyLong(), any(), any(), any());
        assertEquals(1, stored.size());
    }

    @Test
    void workerMasksModelErrorAndKeepsStaticFacts() {
        when(llmClient.chat(any(ChatRequest.class)))
                .thenThrow(new RuntimeException("boom api_key=" + FAKE_KEY));
        when(llmClient.sanitize(anyString()))
                .thenAnswer(inv -> inv.getArgument(0).toString().replace(FAKE_KEY, "****"));

        worker.runJob(ANALYSIS_ID);

        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(analysisMapper).markInferenceFailed(eq(ANALYSIS_ID), eq("LLM_ERROR"), messageCaptor.capture(),
                isNull());
        assertTrue(messageCaptor.getValue().contains("模型调用失败"));
        assertFalse(messageCaptor.getValue().contains(FAKE_KEY));
        assertTrue(messageCaptor.getValue().contains("****"));
        verify(itemMapper, never()).batchInsert(anyList());
        verify(analysisMapper, never()).markInferenceReady(anyLong(), any(), any(), any());
        assertEquals(1, stored.size());
        assertEquals("STATIC_FACT", stored.get(0).getItemStatus());
    }

    @Test
    void workerSkipsWhenNoLongerPending() {
        when(analysisMapper.markInferenceGenerating(ANALYSIS_ID)).thenReturn(0);

        worker.runJob(ANALYSIS_ID);

        verify(llmClient, never()).chat(any(ChatRequest.class));
        verify(analysisMapper, never()).markInferenceFailed(anyLong(), any(), any(), any());
        verify(analysisMapper, never()).markInferenceReady(anyLong(), any(), any(), any());
        verify(itemMapper, never()).batchInsert(anyList());
    }

    @Test
    void workerDropsSensitiveFileReferences() {
        IndexedFile envFile = new IndexedFile();
        envFile.setId(9L);
        envFile.setIndexJobId(JOB_ID);
        envFile.setPath(".env");
        envFile.setLineCount(5);
        envFile.setParseStatus("SKIPPED_SENSITIVE");
        when(indexedFileMapper.findByJobIdAndPath(JOB_ID, ".env")).thenReturn(envFile);
        String json = "{\"inferences\":["
                + "{\"category\":\"CONFIG_FILE\",\"title\":\"环境变量文件\",\"detail\":\"读取密钥配置\","
                + "\"filePath\":\".env\",\"startLine\":2,\"endLine\":2},"
                + "{\"category\":\"RISK\",\"title\":\"有效推断\",\"detail\":\"有效说明\"}]}";
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response(json));

        worker.runJob(ANALYSIS_ID);

        assertEquals(2, stored.size());
        assertEquals("有效推断", stored.get(1).getTitle());
        ArgumentCaptor<String> noteCaptor = ArgumentCaptor.forClass(String.class);
        verify(analysisMapper).markInferenceReady(eq(ANALYSIS_ID), eq("glm-4-flash"), noteCaptor.capture(), any());
        assertNotNull(noteCaptor.getValue());
        assertTrue(noteCaptor.getValue().contains("敏感文件"));
        verify(analysisMapper, never()).markInferenceFailed(anyLong(), any(), any(), any());
    }

    @Test
    void workerBackfillsValidInferencesBeyondTenthWhenEarlierItemsAreInvalid() {
        StringBuilder sb = new StringBuilder("{\"inferences\":[");
        sb.append("{\"category\":\"BAD\",\"title\":\"非法类别\",\"detail\":\"x\"}");
        for (int i = 0; i < 10; i++) {
            sb.append(",{\"category\":\"RISK\",\"title\":\"推断").append(i).append("\",\"detail\":\"说明\"}");
        }
        sb.append("]}");
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response(sb.toString()));

        worker.runJob(ANALYSIS_ID);

        assertEquals(11, stored.size());
        assertTrue(stored.stream().anyMatch(item -> "推断9".equals(item.getTitle())));
        ArgumentCaptor<String> noteCaptor = ArgumentCaptor.forClass(String.class);
        verify(analysisMapper).markInferenceReady(eq(ANALYSIS_ID), eq("glm-4-flash"), noteCaptor.capture(), any());
        assertNotNull(noteCaptor.getValue());
        assertTrue(noteCaptor.getValue().contains("第 1 条"));
        assertFalse(noteCaptor.getValue().contains("已截取"));
        verify(analysisMapper, never()).markInferenceFailed(anyLong(), any(), any(), any());
    }

    @Test
    void staleInferenceRecoveryMarksFailedAndWritesNote() throws Exception {
        java.lang.reflect.Method method = ImpactAnalysisMapper.class.getMethod("failStaleInference", String.class);
        String sql = String.join(" ", method.getAnnotation(org.apache.ibatis.annotations.Update.class).value());
        assertTrue(sql.contains("inference_status = 'FAILED'"));
        assertTrue(sql.contains("inference_error_code = 'INFERENCE_FAILED'"));
        assertTrue(sql.contains("inference_note = #{message}"));
        assertTrue(sql.contains("'PENDING', 'GENERATING'"));
    }

    private static ImpactItem staticItem() {
        ImpactItem item = new ImpactItem();
        item.setId(700L);
        item.setAnalysisId(ANALYSIS_ID);
        item.setItemStatus("STATIC_FACT");
        item.setCategory("MODULE");
        item.setTitle("支付回调");
        item.setDetail("工单关联业务模块：回调处理");
        item.setEvidenceFile(CALLBACK_PATH);
        item.setEvidenceStartLine(15);
        item.setEvidenceEndLine(19);
        item.setEvidenceIndexJobId(JOB_ID);
        return item;
    }

    private static ChatResponse response(String text) {
        return ChatResponse.builder().aiMessage(AiMessage.from(text)).build();
    }
}
