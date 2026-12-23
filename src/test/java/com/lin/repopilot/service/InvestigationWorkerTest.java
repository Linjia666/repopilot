package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.InvestigationStepMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.model.dto.EvidenceRef;
import com.lin.repopilot.model.dto.EvidenceSummary;
import com.lin.repopilot.model.dto.InvestigationReport;
import com.lin.repopilot.model.dto.RootCauseHypothesis;
import com.lin.repopilot.model.entity.IndexJob;
import com.lin.repopilot.model.entity.InvestigationStep;
import com.lin.repopilot.model.entity.InvestigationTask;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class InvestigationWorkerTest {

    private InvestigationTaskMapper taskMapper;
    private InvestigationStepMapper stepMapper;
    private IndexJobMapper indexJobMapper;
    private InvestigationToolbox toolbox;
    private InvestigationReportValidator validator;
    private InvestigationLlmClient llmClient;
    private AppProperties properties;
    private ObjectMapper objectMapper;
    private AtomicLong clock;
    private InvestigationWorker worker;
    private InvestigationTask task;

    @BeforeEach
    void setUp() {
        taskMapper = mock(InvestigationTaskMapper.class);
        stepMapper = mock(InvestigationStepMapper.class);
        indexJobMapper = mock(IndexJobMapper.class);
        toolbox = mock(InvestigationToolbox.class);
        validator = mock(InvestigationReportValidator.class);
        llmClient = mock(InvestigationLlmClient.class);
        properties = new AppProperties();
        properties.getInvestigation().setMaxSteps(10);
        properties.getInvestigation().setMaxDurationSeconds(120);
        properties.getInvestigation().setMaxToolCallsPerStep(3);
        properties.getInvestigation().setMaxToolResultChars(4000);
        properties.getInvestigation().setMaxEvidenceItems(12);
        objectMapper = new ObjectMapper();
        clock = new AtomicLong(1_000_000L);

        task = new InvestigationTask();
        task.setId(1L);
        task.setSnapshotId(6L);
        task.setIndexJobId(3L);
        task.setQuestion("为什么私有仓库和不存在的仓库都返回 NOT_FOUND？");
        task.setStatus("PENDING");
        task.setModelName("glm-4-flash");
        task.setMaxSteps(10);
        task.setMaxDurationSeconds(120);

        when(toolbox.specifications()).thenReturn(List.of(
                ToolSpecification.builder().name("search_keyword").description("test tool").build()));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.modelName()).thenReturn("glm-4-flash");
        when(llmClient.sanitize(anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(taskMapper.findById(1L)).thenReturn(task);
        when(taskMapper.markInvestigating(eq(1L), any())).thenReturn(1);
        when(stepMapper.findMaxSeq(1L)).thenReturn(0);
        IndexJob job = new IndexJob();
        job.setId(3L);
        job.setSnapshotId(6L);
        job.setStatus("SUCCESS");
        when(indexJobMapper.findById(3L)).thenReturn(job);

        worker = new InvestigationWorker(taskMapper, stepMapper, indexJobMapper, toolbox, validator,
                llmClient, properties, objectMapper, clock::get);
    }

    @Test
    void executesToolAndConcludesWithValidatedReport() {
        ToolExecutionRequest toolRequest = request("t1", "find_symbol_definitions", "{\"name\":\"foo\"}");
        AiMessage toolMessage = AiMessage.from("先查符号定义", List.of(toolRequest));
        String finalJson = "{\"problemRestatement\":\"p\"}";
        when(llmClient.chat(any(ChatRequest.class)))
                .thenReturn(response(toolMessage))
                .thenReturn(response(AiMessage.from(finalJson)));
        InvestigationToolbox.ParsedToolCall parsed = new InvestigationToolbox.ParsedToolCall(
                "find_symbol_definitions", Map.of("name", "foo", "exact", false, "page", 1, "size", 10), "fp1");
        when(toolbox.parse("find_symbol_definitions", "{\"name\":\"foo\"}")).thenReturn(parsed);
        when(toolbox.execute(6L, parsed)).thenReturn(new InvestigationToolbox.ToolResult(
                "{\"items\":[]}", List.of(new com.lin.repopilot.model.dto.EvidenceRef("src/A.java", 1, 2, null, null)),
                "OK"));
        InvestigationReport report = sampleReport();
        when(validator.validate(eq(finalJson), eq(6L), eq(3L), eq(12), any()))
                .thenReturn(new InvestigationReportValidator.ValidationOutcome(true, null, report));

        worker.runJob(1L);

        ArgumentCaptor<String> reportCaptor = ArgumentCaptor.forClass(String.class);
        verify(taskMapper).markConcluded(eq(1L), reportCaptor.capture(), anyLong(), any());
        assertTrue(reportCaptor.getValue().contains("problemRestatement"));
        List<InvestigationStep> steps = capturedSteps();
        assertEquals(List.of("THOUGHT", "TOOL_CALL", "TOOL_RESULT", "THOUGHT", "CONCLUSION"),
                steps.stream().map(InvestigationStep::getStepType).toList());
        assertEquals(List.of(1, 2, 3, 4, 5), steps.stream().map(InvestigationStep::getSeq).toList());
        assertEquals("OK", steps.get(2).getResultStatus());
        assertTrue(steps.get(2).getResultSummary().contains("items"));
        assertNotNull(steps.get(2).getEvidenceRefs());
        verify(taskMapper).updateCounters(1L, 5, 2, 1, 0);
        ArgumentCaptor<ChatRequest> requestCaptor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(llmClient, times(2)).chat(requestCaptor.capture());
        List<ChatMessage> secondRound = requestCaptor.getAllValues().get(1).messages();
        assertEquals(4, secondRound.size());
        assertTrue(secondRound.get(3) instanceof ToolExecutionResultMessage);
        assertEquals("t1", ((ToolExecutionResultMessage) secondRound.get(3)).id());
    }

    @Test
    void duplicateFingerprintIsBlockedWithoutCallingToolAgain() {
        ToolExecutionRequest first = request("t1", "find_symbol_definitions", "{\"name\":\"foo\"}");
        ToolExecutionRequest second = request("t2", "find_symbol_definitions", "{\"name\":\"foo\",\"page\":1}");
        String finalJson = "{\"problemRestatement\":\"p\"}";
        when(llmClient.chat(any(ChatRequest.class)))
                .thenReturn(response(AiMessage.from(List.of(first, second))))
                .thenReturn(response(AiMessage.from(finalJson)));
        InvestigationToolbox.ParsedToolCall parsed = new InvestigationToolbox.ParsedToolCall(
                "find_symbol_definitions", Map.of("name", "foo", "exact", false, "page", 1, "size", 10), "same-fp");
        when(toolbox.parse(eq("find_symbol_definitions"), anyString())).thenReturn(parsed);
        when(toolbox.execute(6L, parsed)).thenReturn(new InvestigationToolbox.ToolResult("{\"items\":[]}", List.of(), "OK"));
        when(validator.validate(eq(finalJson), eq(6L), eq(3L), eq(12), any()))
                .thenReturn(new InvestigationReportValidator.ValidationOutcome(true, null, sampleReport()));

        worker.runJob(1L);

        verify(toolbox, times(1)).execute(6L, parsed);
        List<InvestigationStep> steps = capturedSteps();
        assertEquals(List.of("THOUGHT", "TOOL_CALL", "TOOL_RESULT", "TOOL_CALL", "TOOL_RESULT",
                "THOUGHT", "CONCLUSION"), steps.stream().map(InvestigationStep::getStepType).toList());
        assertEquals("DUPLICATE_CALL", steps.get(4).getResultStatus());
        verify(taskMapper).updateCounters(1L, 7, 2, 1, 1);
    }

    @Test
    void extraToolCallsInOneRoundAreRejected() {
        properties.getInvestigation().setMaxToolCallsPerStep(1);
        ToolExecutionRequest first = request("t1", "search_keyword", "{\"q\":\"a\"}");
        ToolExecutionRequest second = request("t2", "search_keyword", "{\"q\":\"b\"}");
        String finalJson = "{\"problemRestatement\":\"p\"}";
        when(llmClient.chat(any(ChatRequest.class)))
                .thenReturn(response(AiMessage.from(List.of(first, second))))
                .thenReturn(response(AiMessage.from(finalJson)));
        InvestigationToolbox.ParsedToolCall p1 = new InvestigationToolbox.ParsedToolCall(
                "search_keyword", Map.of("q", "a"), "fp-a");
        when(toolbox.parse("search_keyword", "{\"q\":\"a\"}")).thenReturn(p1);
        when(toolbox.execute(6L, p1)).thenReturn(new InvestigationToolbox.ToolResult("{}", List.of(), "OK"));
        when(validator.validate(eq(finalJson), eq(6L), eq(3L), eq(12), any()))
                .thenReturn(new InvestigationReportValidator.ValidationOutcome(true, null, sampleReport()));

        worker.runJob(1L);

        verify(toolbox, times(1)).execute(eq(6L), any());
        verify(toolbox, never()).parse("search_keyword", "{\"q\":\"b\"}");
        List<InvestigationStep> steps = capturedSteps();
        assertTrue(steps.stream().anyMatch(s -> "TOO_MANY_TOOL_CALLS".equals(s.getResultStatus())));
        verify(taskMapper).updateCounters(1L, 7, 2, 1, 0);
    }

    @Test
    void forcedConclusionWithoutToolsFallsBackToBudgetExceededWhenReportInvalid() {
        task.setMaxSteps(1);
        ToolExecutionRequest toolRequest = request("t1", "search_keyword", "{\"q\":\"a\"}");
        when(llmClient.chat(any(ChatRequest.class)))
                .thenReturn(response(AiMessage.from("not json", List.of(toolRequest))));
        when(validator.validate(eq("not json"), eq(6L), eq(3L), eq(12), any()))
                .thenReturn(new InvestigationReportValidator.ValidationOutcome(false,
                        "rootCauseHypotheses 必须是数组", null));

        worker.runJob(1L);

        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(taskMapper).markTerminated(eq(1L), eq("BUDGET_EXCEEDED"), eq("BUDGET_EXCEEDED"),
                messageCaptor.capture(), anyLong(), any());
        assertTrue(messageCaptor.getValue().contains("max-steps=1"));
        assertTrue(messageCaptor.getValue().contains("强制收尾未生成合法报告"));
        assertTrue(messageCaptor.getValue().contains("rootCauseHypotheses 必须是数组"));
        assertTrue(messageCaptor.getValue().contains("已保留 2 条步骤"));
        verify(taskMapper, never()).markConcluded(anyLong(), anyString(), anyLong(), any());
        verify(llmClient, times(1)).chat(any(ChatRequest.class));
        verify(toolbox, never()).execute(anyLong(), any());
        verify(toolbox, never()).parse(anyString(), anyString());
        List<InvestigationStep> steps = capturedSteps();
        assertEquals(List.of("THOUGHT", "THOUGHT"),
                steps.stream().map(InvestigationStep::getStepType).toList());
        assertTrue(steps.get(1).getResultSummary().contains("强制收尾报告未通过校验"));
        ArgumentCaptor<ChatRequest> requestCaptor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(llmClient).chat(requestCaptor.capture());
        ChatRequest request = requestCaptor.getValue();
        assertTrue(request.toolSpecifications() == null || request.toolSpecifications().isEmpty());
        ChatMessage last = request.messages().get(request.messages().size() - 1);
        assertTrue(last instanceof UserMessage);
        assertTrue(((UserMessage) last).singleText().contains("不再提供任何工具"));
        verify(taskMapper, atLeastOnce()).updateCounters(1L, 2, 1, 0, 0);
    }

    @Test
    void lastRoundForcesConclusionWithoutToolsAndStillValidatesReport() {
        task.setMaxSteps(2);
        ToolExecutionRequest toolRequest = request("t1", "search_keyword", "{\"q\":\"a\"}");
        String finalJson = "{\"problemRestatement\":\"p\"}";
        when(llmClient.chat(any(ChatRequest.class)))
                .thenReturn(response(AiMessage.from("先搜索", List.of(toolRequest))))
                .thenReturn(response(AiMessage.from(finalJson)));
        InvestigationToolbox.ParsedToolCall parsed = new InvestigationToolbox.ParsedToolCall(
                "search_keyword", Map.of("q", "a"), "fp-a");
        when(toolbox.parse("search_keyword", "{\"q\":\"a\"}")).thenReturn(parsed);
        when(toolbox.execute(6L, parsed)).thenReturn(new InvestigationToolbox.ToolResult("{\"ok\":1}", List.of(), "OK"));
        when(validator.validate(eq(finalJson), eq(6L), eq(3L), eq(12), any()))
                .thenReturn(new InvestigationReportValidator.ValidationOutcome(true, null, sampleReport()));

        worker.runJob(1L);

        ArgumentCaptor<String> reportCaptor = ArgumentCaptor.forClass(String.class);
        verify(taskMapper).markConcluded(eq(1L), reportCaptor.capture(), anyLong(), any());
        assertTrue(reportCaptor.getValue().contains("problemRestatement"));
        verify(toolbox, times(1)).execute(6L, parsed);
        List<InvestigationStep> steps = capturedSteps();
        assertEquals(List.of("THOUGHT", "TOOL_CALL", "TOOL_RESULT", "THOUGHT", "CONCLUSION"),
                steps.stream().map(InvestigationStep::getStepType).toList());
        ArgumentCaptor<ChatRequest> requestCaptor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(llmClient, times(2)).chat(requestCaptor.capture());
        ChatRequest first = requestCaptor.getAllValues().get(0);
        ChatRequest second = requestCaptor.getAllValues().get(1);
        assertEquals(1, first.toolSpecifications().size());
        assertTrue(second.toolSpecifications() == null || second.toolSpecifications().isEmpty());
        ChatMessage last = second.messages().get(second.messages().size() - 1);
        assertTrue(last instanceof UserMessage);
        assertTrue(((UserMessage) last).singleText().contains("最后一轮"));
        assertTrue(second.messages().stream().anyMatch(m -> m instanceof ToolExecutionResultMessage));
        verify(taskMapper, atLeastOnce()).updateCounters(1L, 5, 2, 1, 0);
    }

    @Test
    void invalidForcedConclusionAfterToolRoundFallsBackWithoutExtraRepairCall() {
        task.setMaxSteps(2);
        ToolExecutionRequest toolRequest = request("t1", "search_keyword", "{\"q\":\"a\"}");
        when(llmClient.chat(any(ChatRequest.class)))
                .thenReturn(response(AiMessage.from("先搜索", List.of(toolRequest))))
                .thenReturn(response(AiMessage.from("not json")));
        InvestigationToolbox.ParsedToolCall parsed = new InvestigationToolbox.ParsedToolCall(
                "search_keyword", Map.of("q", "a"), "fp-a");
        when(toolbox.parse("search_keyword", "{\"q\":\"a\"}")).thenReturn(parsed);
        when(toolbox.execute(6L, parsed)).thenReturn(new InvestigationToolbox.ToolResult("{\"ok\":1}", List.of(), "OK"));
        when(validator.validate(eq("not json"), eq(6L), eq(3L), eq(12), any()))
                .thenReturn(new InvestigationReportValidator.ValidationOutcome(false, "bad forced report", null));

        worker.runJob(1L);

        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(taskMapper).markTerminated(eq(1L), eq("BUDGET_EXCEEDED"), eq("BUDGET_EXCEEDED"),
                messageCaptor.capture(), anyLong(), any());
        assertTrue(messageCaptor.getValue().contains("max-steps=2"));
        assertTrue(messageCaptor.getValue().contains("强制收尾未生成合法报告：bad forced report"));
        assertTrue(messageCaptor.getValue().contains("已保留 5 条步骤"));
        verify(taskMapper, never()).markConcluded(anyLong(), anyString(), anyLong(), any());
        verify(toolbox, times(1)).execute(6L, parsed);
        ArgumentCaptor<ChatRequest> requestCaptor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(llmClient, times(2)).chat(requestCaptor.capture());
        for (ChatRequest request : requestCaptor.getAllValues()) {
            assertTrue(request.messages().stream().noneMatch(m -> m instanceof UserMessage
                    && ((UserMessage) m).singleText().contains("上一次输出无法解析为合法报告")));
        }
        List<InvestigationStep> steps = capturedSteps();
        assertEquals(List.of("THOUGHT", "TOOL_CALL", "TOOL_RESULT", "THOUGHT", "THOUGHT"),
                steps.stream().map(InvestigationStep::getStepType).toList());
        assertTrue(steps.get(4).getResultSummary().contains("强制收尾报告未通过校验"));
        verify(taskMapper, atLeastOnce()).updateCounters(1L, 5, 2, 1, 0);
    }

    @Test
    void forcedConclusionStillUsesValidatorWithTracker() {
        task.setMaxSteps(1);
        String finalJson = "{\"problemRestatement\":\"p\"}";
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response(AiMessage.from(finalJson)));
        when(validator.validate(eq(finalJson), eq(6L), eq(3L), eq(12), any()))
                .thenReturn(new InvestigationReportValidator.ValidationOutcome(true, null, sampleReport()));

        worker.runJob(1L);

        ArgumentCaptor<SourceReadTracker> trackerCaptor = ArgumentCaptor.forClass(SourceReadTracker.class);
        verify(validator).validate(eq(finalJson), eq(6L), eq(3L), eq(12), trackerCaptor.capture());
        assertFalse(trackerCaptor.getValue().covers("src/A.java", 1, 1));
        ArgumentCaptor<ChatRequest> requestCaptor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(llmClient).chat(requestCaptor.capture());
        assertTrue(requestCaptor.getValue().toolSpecifications() == null
                || requestCaptor.getValue().toolSpecifications().isEmpty());
        verify(taskMapper).markConcluded(eq(1L), anyString(), anyLong(), any());
        verify(taskMapper, never()).markTerminated(anyLong(), anyString(), anyString(), anyString(), anyLong(), any());
        verify(toolbox, never()).execute(anyLong(), any());
    }

    @Test
    void forcedConclusionLlmErrorStillFailsWithLlmError() {
        task.setMaxSteps(1);
        when(llmClient.chat(any(ChatRequest.class))).thenThrow(new RuntimeException("boom sk-test-secret"));
        when(llmClient.sanitize(anyString())).thenAnswer(inv ->
                ((String) inv.getArgument(0)).replace("sk-test-secret", "****"));

        worker.runJob(1L);

        ArgumentCaptor<ChatRequest> requestCaptor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(llmClient, times(1)).chat(requestCaptor.capture());
        ChatRequest request = requestCaptor.getValue();
        assertTrue(request.toolSpecifications() == null || request.toolSpecifications().isEmpty());
        ChatMessage last = request.messages().get(request.messages().size() - 1);
        assertTrue(last instanceof UserMessage);
        assertTrue(((UserMessage) last).singleText().contains("最后一轮"));
        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(taskMapper).markTerminated(eq(1L), eq("FAILED"), eq("LLM_ERROR"),
                messageCaptor.capture(), anyLong(), any());
        assertEquals("模型调用失败：boom ****", messageCaptor.getValue());
        verify(taskMapper, never()).markConcluded(anyLong(), anyString(), anyLong(), any());
    }

    @Test
    void repairPromptOnLastRoundBecomesForcedConclusionWithoutTools() {
        task.setMaxSteps(2);
        when(llmClient.chat(any(ChatRequest.class)))
                .thenReturn(response(AiMessage.from("bad1")))
                .thenReturn(response(AiMessage.from("not json")));
        when(validator.validate(eq("bad1"), eq(6L), eq(3L), eq(12), any()))
                .thenReturn(new InvestigationReportValidator.ValidationOutcome(false, "bad format", null));
        when(validator.validate(eq("not json"), eq(6L), eq(3L), eq(12), any()))
                .thenReturn(new InvestigationReportValidator.ValidationOutcome(false, "still bad", null));

        worker.runJob(1L);

        ArgumentCaptor<ChatRequest> requestCaptor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(llmClient, times(2)).chat(requestCaptor.capture());
        ChatRequest first = requestCaptor.getAllValues().get(0);
        ChatRequest second = requestCaptor.getAllValues().get(1);
        assertEquals(1, first.toolSpecifications().size());
        assertTrue(second.toolSpecifications() == null || second.toolSpecifications().isEmpty());
        List<ChatMessage> messages = second.messages();
        assertTrue(((UserMessage) messages.get(messages.size() - 2)).singleText()
                .contains("上一次输出无法解析为合法报告"));
        assertTrue(((UserMessage) messages.get(messages.size() - 1)).singleText()
                .contains("不再提供任何工具"));
        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(taskMapper).markTerminated(eq(1L), eq("BUDGET_EXCEEDED"), eq("BUDGET_EXCEEDED"),
                messageCaptor.capture(), anyLong(), any());
        assertTrue(messageCaptor.getValue().contains("强制收尾未生成合法报告：still bad"));
        assertEquals(List.of("THOUGHT", "THOUGHT", "THOUGHT", "THOUGHT"),
                capturedSteps().stream().map(InvestigationStep::getStepType).toList());
    }

    @Test
    void forcedConclusionIgnoresToolOnlyResponseWithoutExecutingTools() {
        task.setMaxSteps(1);
        ToolExecutionRequest toolRequest = request("t1", "search_keyword", "{\"q\":\"a\"}");
        when(llmClient.chat(any(ChatRequest.class)))
                .thenReturn(response(AiMessage.from("", List.of(toolRequest))));
        when(validator.validate(any(), eq(6L), eq(3L), eq(12), any()))
                .thenReturn(new InvestigationReportValidator.ValidationOutcome(false, "报告内容为空", null));

        worker.runJob(1L);

        verify(toolbox, never()).execute(anyLong(), any());
        verify(toolbox, never()).parse(anyString(), anyString());
        List<InvestigationStep> steps = capturedSteps();
        assertEquals(List.of("THOUGHT", "THOUGHT"), steps.stream().map(InvestigationStep::getStepType).toList());
        assertTrue(steps.get(0).getResultSummary().contains("强制收尾轮不提供工具"));
        verify(taskMapper).markTerminated(eq(1L), eq("BUDGET_EXCEEDED"), eq("BUDGET_EXCEEDED"),
                anyString(), anyLong(), any());
    }

    @Test
    void durationBudgetExceededBeforeExecutingTools() {
        task.setMaxDurationSeconds(5);
        ToolExecutionRequest toolRequest = request("t1", "search_keyword", "{\"q\":\"a\"}");
        when(llmClient.chat(any(ChatRequest.class))).thenAnswer(inv -> {
            clock.addAndGet(6_000_000_000L);
            return response(AiMessage.from(List.of(toolRequest)));
        });

        worker.runJob(1L);

        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(taskMapper).markTerminated(eq(1L), eq("BUDGET_EXCEEDED"), eq("BUDGET_EXCEEDED"),
                messageCaptor.capture(), anyLong(), any());
        assertTrue(messageCaptor.getValue().contains("max-duration-seconds=5"));
        assertTrue(messageCaptor.getValue().contains("已保留 1 条步骤"));
        verify(toolbox, never()).execute(anyLong(), any());
        assertEquals(1, capturedSteps().size());
        assertEquals("THOUGHT", capturedSteps().get(0).getStepType());
    }

    @Test
    void forcedConclusionReportReturnedAfterDurationBudgetIsStillValidatedAndConcluded() {
        task.setMaxSteps(1);
        task.setMaxDurationSeconds(5);
        String finalJson = "{\"problemRestatement\":\"p\"}";
        when(llmClient.chat(any(ChatRequest.class))).thenAnswer(inv -> {
            clock.addAndGet(6_000_000_000L);
            return response(AiMessage.from(finalJson));
        });
        when(validator.validate(eq(finalJson), eq(6L), eq(3L), eq(12), any()))
                .thenReturn(new InvestigationReportValidator.ValidationOutcome(true, null, sampleReport()));

        worker.runJob(1L);

        ArgumentCaptor<String> reportCaptor = ArgumentCaptor.forClass(String.class);
        verify(taskMapper).markConcluded(eq(1L), reportCaptor.capture(), anyLong(), any());
        assertTrue(reportCaptor.getValue().contains("problemRestatement"));
        verify(taskMapper, never()).markTerminated(anyLong(), anyString(), anyString(), anyString(), anyLong(), any());
        List<InvestigationStep> steps = capturedSteps();
        assertEquals(List.of("THOUGHT", "THOUGHT", "CONCLUSION"),
                steps.stream().map(InvestigationStep::getStepType).toList());
        assertTrue(steps.get(1).getResultSummary().contains("max-duration-seconds=5"));
        assertTrue(steps.get(1).getResultSummary().contains("继续校验报告文本"));
        verify(taskMapper).markConcluded(eq(1L), anyString(), eq(6000L), any());
    }

    @Test
    void nonForcedReportTextAfterDurationBudgetStillTerminatesWithBudgetExceeded() {
        task.setMaxSteps(10);
        task.setMaxDurationSeconds(5);
        String finalJson = "{\"problemRestatement\":\"p\"}";
        when(llmClient.chat(any(ChatRequest.class))).thenAnswer(inv -> {
            clock.addAndGet(6_000_000_000L);
            return response(AiMessage.from(finalJson));
        });

        worker.runJob(1L);

        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(taskMapper).markTerminated(eq(1L), eq("BUDGET_EXCEEDED"), eq("BUDGET_EXCEEDED"),
                messageCaptor.capture(), anyLong(), any());
        assertTrue(messageCaptor.getValue().contains("max-duration-seconds=5"));
        verify(taskMapper, never()).markConcluded(anyLong(), anyString(), anyLong(), any());
        verify(validator, never()).validate(anyString(), anyLong(), anyLong(), anyInt(), any());
        assertEquals(List.of("THOUGHT"),
                capturedSteps().stream().map(InvestigationStep::getStepType).toList());
    }

    @Test
    void missingApiKeyFailsWithLlmNotConfigured() {
        when(llmClient.isConfigured()).thenReturn(false);

        worker.runJob(1L);

        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(taskMapper).markTerminated(eq(1L), eq("FAILED"), eq("LLM_NOT_CONFIGURED"),
                messageCaptor.capture(), anyLong(), any());
        assertTrue(messageCaptor.getValue().contains("BIGMODEL_API_KEY"));
        verify(llmClient, never()).chat(any(ChatRequest.class));
        verify(taskMapper, never()).markConcluded(anyLong(), anyString(), anyLong(), any());
    }

    @Test
    void llmErrorIsSanitizedAndTaskFails() {
        when(llmClient.chat(any(ChatRequest.class))).thenThrow(new RuntimeException("boom sk-test-secret"));
        when(llmClient.sanitize(anyString())).thenAnswer(inv ->
                ((String) inv.getArgument(0)).replace("sk-test-secret", "****"));

        worker.runJob(1L);

        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(taskMapper).markTerminated(eq(1L), eq("FAILED"), eq("LLM_ERROR"),
                messageCaptor.capture(), anyLong(), any());
        assertEquals("模型调用失败：boom ****", messageCaptor.getValue());
    }

    @Test
    void invalidReportGetsOneRepairRoundThenConcludes() {
        when(llmClient.chat(any(ChatRequest.class)))
                .thenReturn(response(AiMessage.from("not json")))
                .thenReturn(response(AiMessage.from("{\"ok\":1}")));
        when(validator.validate(eq("not json"), eq(6L), eq(3L), eq(12), any()))
                .thenReturn(new InvestigationReportValidator.ValidationOutcome(false,
                        "rootCauseHypotheses 必须是数组", null));
        when(validator.validate(eq("{\"ok\":1}"), eq(6L), eq(3L), eq(12), any()))
                .thenReturn(new InvestigationReportValidator.ValidationOutcome(true, null, sampleReport()));

        worker.runJob(1L);

        verify(taskMapper).markConcluded(eq(1L), anyString(), anyLong(), any());
        List<InvestigationStep> steps = capturedSteps();
        assertEquals(List.of("THOUGHT", "THOUGHT", "THOUGHT", "CONCLUSION"),
                steps.stream().map(InvestigationStep::getStepType).toList());
        assertTrue(steps.get(1).getResultSummary().contains("报告结构不合法"));
        ArgumentCaptor<ChatRequest> requestCaptor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(llmClient, times(2)).chat(requestCaptor.capture());
        List<ChatMessage> secondRound = requestCaptor.getAllValues().get(1).messages();
        ChatMessage last = secondRound.get(secondRound.size() - 1);
        assertTrue(last instanceof UserMessage);
        assertTrue(((UserMessage) last).singleText().contains("上一次输出无法解析为合法报告"));
        verify(taskMapper).updateCounters(1L, 4, 2, 0, 0);
    }

    @Test
    void invalidReportTwiceFailsWithReportInvalid() {
        when(llmClient.chat(any(ChatRequest.class)))
                .thenReturn(response(AiMessage.from("bad1")))
                .thenReturn(response(AiMessage.from("bad2")));
        when(validator.validate(anyString(), eq(6L), eq(3L), eq(12), any()))
                .thenReturn(new InvestigationReportValidator.ValidationOutcome(false, "bad format", null));

        worker.runJob(1L);

        verify(taskMapper).markTerminated(eq(1L), eq("FAILED"), eq("REPORT_INVALID"), anyString(), anyLong(), any());
        verify(taskMapper, never()).markConcluded(anyLong(), anyString(), anyLong(), any());
        verify(llmClient, times(2)).chat(any(ChatRequest.class));
    }

    @Test
    void exitsQuietlyWhenTaskAlreadyPickedUp() {
        when(taskMapper.markInvestigating(eq(1L), any())).thenReturn(0);
        worker.runJob(1L);
        verify(llmClient, never()).chat(any(ChatRequest.class));
        verify(taskMapper, never()).markTerminated(anyLong(), anyString(), anyString(), anyString(), anyLong(), any());
    }

    @Test
    void missingIndexFailsBeforeCallingModel() {
        when(indexJobMapper.findById(3L)).thenReturn(null);
        worker.runJob(1L);
        verify(taskMapper).markTerminated(eq(1L), eq("FAILED"), eq("INDEX_NOT_READY"), anyString(), anyLong(), any());
        verify(llmClient, never()).chat(any(ChatRequest.class));
    }

    @Test
    void pinnedIndexJobThatIsNoLongerSuccessFailsBeforeCallingModel() {
        IndexJob failedJob = new IndexJob();
        failedJob.setId(3L);
        failedJob.setSnapshotId(6L);
        failedJob.setStatus("FAILED");
        when(indexJobMapper.findById(3L)).thenReturn(failedJob);

        worker.runJob(1L);

        verify(taskMapper).markTerminated(eq(1L), eq("FAILED"), eq("INDEX_NOT_READY"), anyString(), anyLong(), any());
        verify(llmClient, never()).chat(any(ChatRequest.class));
        verify(indexJobMapper, never()).findLatestSuccessBySnapshotId(anyLong());
    }

    @Test
    void unexpectedExceptionMarksTaskFailedWithInvestigationFailed() {
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response(AiMessage.from("not json")));
        when(llmClient.sanitize(anyString())).thenAnswer(inv ->
                ((String) inv.getArgument(0)).replace("sk-test-secret", "****"));
        org.mockito.Mockito.doThrow(new RuntimeException("db down sk-test-secret"))
                .when(stepMapper).insert(any(InvestigationStep.class));

        worker.runJob(1L);

        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(taskMapper).markTerminated(eq(1L), eq("FAILED"), eq("INVESTIGATION_FAILED"),
                messageCaptor.capture(), anyLong(), any());
        assertTrue(messageCaptor.getValue().contains("调查任务执行异常：db down ****"));
        verify(taskMapper, never()).markConcluded(anyLong(), anyString(), anyLong(), any());
    }

    @Test
    void getSourceTruncationIsReportedTransparentlyAndTracked() throws Exception {
        properties.getInvestigation().setMaxToolResultChars(600);
        ToolExecutionRequest toolRequest = request("t1", "get_source", "{\"path\":\"src/A.java\",\"startLine\":1,\"endLine\":40}");
        when(llmClient.chat(any(ChatRequest.class)))
                .thenReturn(response(AiMessage.from("读源码", List.of(toolRequest))))
                .thenReturn(response(AiMessage.from("{\"problemRestatement\":\"p\"}")));
        InvestigationToolbox.ParsedToolCall parsed = new InvestigationToolbox.ParsedToolCall(
                "get_source", Map.of("path", "src/A.java", "startLine", 1, "endLine", 40), "fp-get-source");
        when(toolbox.parse("get_source", "{\"path\":\"src/A.java\",\"startLine\":1,\"endLine\":40}")).thenReturn(parsed);
        String sourceJson = sourceJson(1, 40, 200);
        assertTrue(sourceJson.length() > 600);
        when(toolbox.execute(6L, parsed)).thenReturn(new InvestigationToolbox.ToolResult(
                sourceJson, List.of(new EvidenceRef("src/A.java", 1, 40, null, null)), "OK"));
        when(validator.validate(eq("{\"problemRestatement\":\"p\"}"), eq(6L), eq(3L), eq(12), any()))
                .thenReturn(new InvestigationReportValidator.ValidationOutcome(true, null, sampleReport()));

        worker.runJob(1L);

        List<InvestigationStep> steps = capturedSteps();
        InvestigationStep toolResult = steps.stream()
                .filter(s -> "TOOL_RESULT".equals(s.getStepType())).findFirst().orElseThrow();
        JsonNode shaped = objectMapper.readTree(toolResult.getResultSummary());
        assertTrue(shaped.get("truncated").asBoolean());
        assertEquals(1, shaped.get("startLine").asInt());
        assertEquals(40, shaped.get("requestedEndLine").asInt());
        int actualEnd = shaped.get("endLine").asInt();
        assertTrue(actualEnd >= 1 && actualEnd < 40);
        assertEquals(200, shaped.get("totalLines").asInt());
        assertEquals(actualEnd, shaped.get("lines").size());

        JsonNode refs = objectMapper.readTree(toolResult.getEvidenceRefs());
        assertEquals(1, refs.size());
        assertEquals(1, refs.get(0).get("startLine").asInt());
        assertEquals(actualEnd, refs.get(0).get("endLine").asInt());

        ArgumentCaptor<ChatRequest> requestCaptor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(llmClient, times(2)).chat(requestCaptor.capture());
        List<ChatMessage> secondRound = requestCaptor.getAllValues().get(1).messages();
        String modelText = ((ToolExecutionResultMessage) secondRound.get(secondRound.size() - 1)).text();
        assertTrue(modelText.contains("\"truncated\":true"));
        assertTrue(modelText.contains("\"requestedEndLine\":40"));
        assertFalse(modelText.contains("...[truncated]"));

        ArgumentCaptor<SourceReadTracker> trackerCaptor = ArgumentCaptor.forClass(SourceReadTracker.class);
        verify(validator).validate(eq("{\"problemRestatement\":\"p\"}"), eq(6L), eq(3L), eq(12), trackerCaptor.capture());
        assertTrue(trackerCaptor.getValue().covers("src/A.java", 1, actualEnd));
        assertFalse(trackerCaptor.getValue().covers("src/A.java", 1, 40));
    }

    @Test
    void searchCodeContentContextIsTrackedAndOversizedResultDropsTrailingHits() throws Exception {
        properties.getInvestigation().setMaxToolResultChars(1500);
        ToolExecutionRequest toolRequest = request("t1", "search_code_content", "{\"keyword\":\"NOT_FOUND\"}");
        when(llmClient.chat(any(ChatRequest.class)))
                .thenReturn(response(AiMessage.from("搜索", List.of(toolRequest))))
                .thenReturn(response(AiMessage.from("{\"problemRestatement\":\"p\"}")));
        InvestigationToolbox.ParsedToolCall parsed = new InvestigationToolbox.ParsedToolCall(
                "search_code_content", Map.of("keyword", "NOT_FOUND", "page", 1, "size", 10), "fp-search");
        when(toolbox.parse("search_code_content", "{\"keyword\":\"NOT_FOUND\"}")).thenReturn(parsed);
        List<EvidenceRef> refs = List.of(
                new EvidenceRef("src/A.java", 7, 13, null, null),
                new EvidenceRef("src/A.java", 17, 23, null, null),
                new EvidenceRef("src/A.java", 27, 33, null, null),
                new EvidenceRef("src/A.java", 37, 43, null, null),
                new EvidenceRef("src/A.java", 47, 53, null, null));
        String searchJson = searchJson(refs);
        assertTrue(searchJson.length() > 1500);
        when(toolbox.execute(6L, parsed)).thenReturn(new InvestigationToolbox.ToolResult(searchJson, refs, "OK"));
        when(validator.validate(anyString(), eq(6L), eq(3L), eq(12), any()))
                .thenReturn(new InvestigationReportValidator.ValidationOutcome(true, null, sampleReport()));

        worker.runJob(1L);

        InvestigationStep toolResult = capturedSteps().stream()
                .filter(s -> "TOOL_RESULT".equals(s.getStepType())).findFirst().orElseThrow();
        JsonNode shaped = objectMapper.readTree(toolResult.getResultSummary());
        assertTrue(shaped.get("resultTruncated").asBoolean());
        int returned = shaped.get("returned").asInt();
        assertEquals(shaped.get("hits").size(), returned);
        assertTrue(returned >= 1 && returned < 5);
        assertEquals(5, shaped.get("total").asInt());
        assertEquals(2, shaped.get("nextPage").asInt());
        assertEquals(returned, shaped.get("suggestedSize").asInt());
        assertTrue(shaped.get("notice").asText().contains("继续读取"));

        ArgumentCaptor<SourceReadTracker> trackerCaptor = ArgumentCaptor.forClass(SourceReadTracker.class);
        verify(validator).validate(anyString(), eq(6L), eq(3L), eq(12), trackerCaptor.capture());
        SourceReadTracker tracker = trackerCaptor.getValue();
        assertTrue(tracker.covers("src/A.java", 7, 13));
        assertFalse(tracker.covers("src/A.java", 47, 53));
    }

    private String sourceJson(int start, int end, int textLength) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("snapshotId", 6L);
        root.put("commitSha", "0123456789012345678901234567890123456789");
        root.put("path", "src/A.java");
        root.put("language", "JAVA");
        root.put("startLine", start);
        root.put("endLine", end);
        root.put("totalLines", 200);
        ArrayNode lines = root.putArray("lines");
        for (int line = start; line <= end; line++) {
            ObjectNode item = lines.addObject();
            item.put("line", line);
            item.put("text", ("        int value" + line + " = compute(" + line + "); // " + "x".repeat(textLength)));
        }
        try {
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String searchJson(List<EvidenceRef> refs) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("keyword", "NOT_FOUND");
        root.put("indexJobId", 3L);
        ArrayNode hits = root.putArray("hits");
        int[] lines = {10, 20, 30, 40, 50};
        for (int i = 0; i < lines.length; i++) {
            ObjectNode hit = hits.addObject();
            hit.put("path", "src/A.java");
            hit.put("line", lines[i]);
            hit.put("text", "throw new BizException(ErrorCode.NOT_FOUND); // hit " + lines[i]);
            hit.put("contextStart", refs.get(i).startLine());
            hit.put("contextEnd", refs.get(i).endLine());
            ArrayNode context = hit.putArray("context");
            for (int l = refs.get(i).startLine(); l <= refs.get(i).endLine(); l++) {
                ObjectNode item = context.addObject();
                item.put("line", l);
                item.put("text", "line " + l + " code content");
            }
        }
        root.put("total", 5);
        root.put("page", 1);
        root.put("size", 10);
        root.put("totalPages", 1);
        root.put("returned", 5);
        root.put("truncated", false);
        root.put("hitLimit", 200);
        root.put("filesScanned", 1);
        root.put("filesSkippedSensitive", 0);
        try {
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private List<InvestigationStep> capturedSteps() {
        ArgumentCaptor<InvestigationStep> captor = ArgumentCaptor.forClass(InvestigationStep.class);
        verify(stepMapper, atLeastOnce()).insert(captor.capture());
        return new ArrayList<>(captor.getAllValues());
    }

    private static ToolExecutionRequest request(String id, String name, String arguments) {
        return ToolExecutionRequest.builder().id(id).name(name).arguments(arguments).build();
    }

    private static ChatResponse response(AiMessage message) {
        return ChatResponse.builder().aiMessage(message).build();
    }

    private static InvestigationReport sampleReport() {
        return new InvestigationReport("问题复述", List.of(new RootCauseHypothesis("根因", "HIGH")),
                List.of(), "影响范围", List.of("修复建议"), "HIGH", List.of(),
                new EvidenceSummary(0, 0, 0), List.of(), List.of(), false, 0);
    }
}
