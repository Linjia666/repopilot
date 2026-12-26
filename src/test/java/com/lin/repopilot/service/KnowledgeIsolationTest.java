package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.CallEdgeMapper;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.mapper.InvestigationStepMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.model.dto.EvidenceSummary;
import com.lin.repopilot.model.dto.InvestigationReport;
import com.lin.repopilot.model.dto.ReportEvidenceItem;
import com.lin.repopilot.model.dto.RootCauseHypothesis;
import com.lin.repopilot.model.dto.SourceView;
import com.lin.repopilot.model.entity.IndexJob;
import com.lin.repopilot.model.entity.IndexedFile;
import com.lin.repopilot.model.entity.InvestigationStep;
import com.lin.repopilot.model.entity.InvestigationTask;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Hard isolation proof for Phase 11: published knowledge is reference material for humans only.
 * It cannot satisfy investigation evidence validation and never enters any investigation prompt,
 * tool specification or investigation-service dependency graph.
 */
class KnowledgeIsolationTest {

    private static final String CANARY = "KB_CANARY_PHASE11_DO_NOT_ENTER_CONTEXT_7f3a9c";

    @Test
    void knowledgeContentCannotSatisfyEvidenceValidationViaFakePath() {
        ObjectMapper mapper = new ObjectMapper();
        IndexedFileMapper fileMapper = mock(IndexedFileMapper.class);
        InvestigationReportValidator validator = new InvestigationReportValidator(mapper, fileMapper,
                mock(CallEdgeMapper.class), mock(SourceService.class));
        String raw = "{\"problemRestatement\":\"重复入账\","
                + "\"rootCauseHypotheses\":[{\"hypothesis\":\"参考已发布知识 \",\"confidence\":\"HIGH\"}],"
                + "\"evidence\":[{\"file\":\"knowledge_entry/1.md\",\"startLine\":1,\"endLine\":2,"
                + "\"note\":\"知识条目正文 " + CANARY + "\"}],"
                + "\"impactScope\":\"支付回调\",\"fixSuggestions\":[\"加幂等\"],"
                + "\"confidence\":\"HIGH\",\"uncertainties\":[]}";

        InvestigationReportValidator.ValidationOutcome outcome =
                validator.validate(raw, 12L, 14L, 12, new SourceReadTracker());

        assertTrue(outcome.valid());
        InvestigationReport report = outcome.report();
        assertTrue(report.evidence().isEmpty());
        assertEquals(1, report.rejectedEvidence().size());
        assertTrue(report.rejectedEvidence().get(0).reasons().stream()
                .anyMatch(r -> r.contains("文件不在该快照当前索引中")));
        assertEquals("LOW", report.confidence());
        assertTrue(report.confidenceAdjusted());
    }

    @Test
    void knowledgeClaimWithRealPathButUnreadLinesIsRejected() {
        ObjectMapper mapper = new ObjectMapper();
        IndexedFileMapper fileMapper = mock(IndexedFileMapper.class);
        SourceService sourceService = mock(SourceService.class);
        IndexedFile indexed = new IndexedFile();
        indexed.setId(5L);
        indexed.setPath("src/main/java/A.java");
        indexed.setLineCount(20);
        when(fileMapper.findByJobIdAndPath(eq(14L), eq("src/main/java/A.java"))).thenReturn(indexed);
        when(sourceService.getSource(eq(12L), eq("src/main/java/A.java"), anyInt(), anyInt()))
                .thenReturn(new SourceView(12L, "abc", "src/main/java/A.java", "JAVA", 10, 12, 20, List.of()));
        InvestigationReportValidator validator = new InvestigationReportValidator(mapper, fileMapper,
                mock(CallEdgeMapper.class), sourceService);
        String raw = "{\"problemRestatement\":\"p\","
                + "\"rootCauseHypotheses\":[{\"hypothesis\":\"引用已发布知识 " + CANARY + "\",\"confidence\":\"HIGH\"}],"
                + "\"evidence\":[{\"file\":\"src/main/java/A.java\",\"startLine\":10,\"endLine\":12,"
                + "\"note\":\"知识条目声称此处是根因\"}],"
                + "\"impactScope\":\"i\",\"fixSuggestions\":[\"f\"],"
                + "\"confidence\":\"HIGH\",\"uncertainties\":[]}";

        // Even though the path/line range exists in the snapshot index, the model never read it
        // through get_source in this task, so knowledge text cannot pass as evidence.
        InvestigationReportValidator.ValidationOutcome outcome =
                validator.validate(raw, 12L, 14L, 12, new SourceReadTracker());

        assertTrue(outcome.valid());
        assertTrue(outcome.report().evidence().isEmpty());
        assertEquals(1, outcome.report().rejectedEvidence().size());
        assertTrue(outcome.report().rejectedEvidence().get(0).reasons().stream()
                .anyMatch(r -> r.contains("未实际读取")));
        assertEquals("LOW", outcome.report().confidence());
    }

    @Test
    void evidenceRecordHasNoKnowledgeReferenceField() {
        Set<String> components = Arrays.stream(ReportEvidenceItem.class.getRecordComponents())
                .map(c -> c.getName()).collect(java.util.stream.Collectors.toSet());
        assertEquals(Set.of("file", "startLine", "endLine", "note", "callEdge", "unresolved",
                "unresolvedCallEdges"), components);
        assertTrue(components.stream().noneMatch(name -> name.toLowerCase().contains("knowledge")));
    }

    @Test
    void investigationContextClassesHaveNoKnowledgeDependency() {
        List<Class<?>> classes = List.of(
                InvestigationWorker.class, InvestigationService.class, InvestigationPrompts.class,
                InvestigationToolbox.class, TicketTextProcessor.class, TicketWorkflowService.class);
        for (Class<?> clazz : classes) {
            for (Field field : clazz.getDeclaredFields()) {
                assertFalse(field.getType().getName().contains("Knowledge"),
                        clazz.getSimpleName() + " field must not depend on knowledge: " + field.getName());
            }
            for (Constructor<?> constructor : clazz.getDeclaredConstructors()) {
                for (Class<?> param : constructor.getParameterTypes()) {
                    assertFalse(param.getName().contains("Knowledge"),
                            clazz.getSimpleName() + " constructor must not depend on knowledge: " + param.getName());
                }
            }
        }
    }

    @Test
    void investigationToolboxOnlyExposesReadOnlyCodeToolsWithoutKnowledgeTool() {
        InvestigationToolbox toolbox = new InvestigationToolbox(mock(IndexJobService.class),
                mock(SourceService.class), mock(FileTreeService.class), new ObjectMapper());
        List<String> names = toolbox.specifications().stream().map(ToolSpecification::name).toList();
        assertEquals(Set.of(InvestigationToolbox.FIND_DEFINITIONS, InvestigationToolbox.SEARCH_KEYWORD,
                InvestigationToolbox.SEARCH_CODE_CONTENT, InvestigationToolbox.GET_CALLERS,
                InvestigationToolbox.GET_CALLEES, InvestigationToolbox.GET_SOURCE,
                InvestigationToolbox.LIST_FILES), Set.copyOf(names));
        assertTrue(names.stream().noneMatch(name -> name.toLowerCase().contains("knowledge")));
        assertTrue(names.stream().noneMatch(name -> name.toLowerCase().contains("ticket")));
    }

    @Test
    void workerPromptNeverContainsPublishedKnowledgeCanaryEvenWhenSearchFindsIt() {
        // 1) Published knowledge containing the canary IS findable by similarity (reference works).
        KnowledgeServiceTestSupport knowledge = new KnowledgeServiceTestSupport();
        com.lin.repopilot.model.entity.BugTicket ticket = new com.lin.repopilot.model.entity.BugTicket();
        ticket.setId(1L);
        ticket.setRepositoryId(13L);
        ticket.setTitle("支付回调重复通知");
        ticket.setDescription("notifyId");
        ticket.setErrorFingerprint("c".repeat(64));
        when(knowledge.ticketMapper.findById(1L)).thenReturn(ticket);
        com.lin.repopilot.model.entity.KnowledgeEntry published =
                new com.lin.repopilot.model.entity.KnowledgeEntry();
        published.setId(88L);
        published.setSourceTicketId(4L);
        published.setRepositoryId(13L);
        published.setErrorFingerprint("c".repeat(64));
        published.setTitle("历史知识 " + CANARY);
        published.setRootCause("根因含 " + CANARY);
        published.setFixSummary("修复");
        published.setVerificationSummary("验证");
        published.setStatus("PUBLISHED");
        published.setPublishedAt(java.time.LocalDateTime.of(2026, 12, 26, 21, 0));
        when(knowledge.entryMapper.searchPublishedCandidates(eq(13L), eq(1L), eq("c".repeat(64)),
                any(), eq(200))).thenReturn(List.of(published));
        var similar = knowledge.service.similarForTicket(1L, 5);
        assertEquals(1, similar.items().size());
        assertTrue(similar.items().get(0).title().contains(CANARY));

        // 2) The investigation worker prompt built for the same ticket never contains the canary.
        InvestigationTaskMapper taskMapper = mock(InvestigationTaskMapper.class);
        InvestigationStepMapper stepMapper = mock(InvestigationStepMapper.class);
        IndexJobMapper indexJobMapper = mock(IndexJobMapper.class);
        InvestigationToolbox toolbox = mock(InvestigationToolbox.class);
        InvestigationReportValidator validator = mock(InvestigationReportValidator.class);
        InvestigationLlmClient llmClient = mock(InvestigationLlmClient.class);
        AppProperties properties = new AppProperties();
        properties.getInvestigation().setMaxSteps(10);
        properties.getInvestigation().setMaxDurationSeconds(120);
        properties.getInvestigation().setMaxToolCallsPerStep(3);
        properties.getInvestigation().setMaxToolResultChars(4000);
        properties.getInvestigation().setMaxEvidenceItems(12);
        ObjectMapper objectMapper = new ObjectMapper();
        AtomicLong clock = new AtomicLong(1_000_000L);

        InvestigationTask task = new InvestigationTask();
        task.setId(60L);
        task.setSnapshotId(12L);
        task.setIndexJobId(14L);
        task.setQuestion("请调查工单 BUG-20261224-0001：支付回调重复通知导致重复入账，notifyId 缺少幂等校验");
        task.setStatus("PENDING");
        task.setModelName("glm-4-flash");
        task.setMaxSteps(10);
        task.setMaxDurationSeconds(120);
        when(toolbox.specifications()).thenReturn(List.of(
                ToolSpecification.builder().name("search_keyword").description("test").build()));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.modelName()).thenReturn("glm-4-flash");
        when(llmClient.sanitize(anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(taskMapper.findById(60L)).thenReturn(task);
        when(taskMapper.markInvestigating(eq(60L), any())).thenReturn(1);
        when(stepMapper.findMaxSeq(60L)).thenReturn(0);
        IndexJob job = new IndexJob();
        job.setId(14L);
        job.setSnapshotId(12L);
        job.setStatus("SUCCESS");
        when(indexJobMapper.findById(14L)).thenReturn(job);
        String finalJson = "{\"problemRestatement\":\"p\"}";
        when(llmClient.chat(any(ChatRequest.class))).thenReturn(response(AiMessage.from(finalJson)));
        InvestigationReport report = new InvestigationReport("问题复述",
                List.of(new RootCauseHypothesis("根因", "HIGH")), List.of(), "影响范围",
                List.of("修复建议"), "HIGH", List.of(), new EvidenceSummary(0, 0, 0), List.of(), List.of(),
                false, 0);
        when(validator.validate(eq(finalJson), eq(12L), eq(14L), eq(12), any()))
                .thenReturn(new InvestigationReportValidator.ValidationOutcome(true, null, report));

        InvestigationWorker worker = new InvestigationWorker(taskMapper, stepMapper, indexJobMapper, toolbox,
                validator, llmClient, properties, objectMapper, clock::get);
        worker.runJob(60L);

        ArgumentCaptor<ChatRequest> requestCaptor = ArgumentCaptor.forClass(ChatRequest.class);
        org.mockito.Mockito.verify(llmClient).chat(requestCaptor.capture());
        List<ChatMessage> messages = requestCaptor.getValue().messages();
        assertFalse(messages.isEmpty());
        for (ChatMessage message : messages) {
            String text = messageText(message);
            assertFalse(text.contains(CANARY), "Investigation prompt must not contain knowledge canary");
            assertFalse(text.contains("历史知识"), "Investigation prompt must not contain knowledge titles");
        }
        org.mockito.Mockito.verify(toolbox, org.mockito.Mockito.never()).execute(anyLong(), any());
    }

    private static String messageText(ChatMessage message) {
        if (message instanceof SystemMessage system) {
            return system.text();
        }
        if (message instanceof UserMessage user) {
            return user.singleText();
        }
        if (message instanceof AiMessage ai) {
            return ai.text();
        }
        return String.valueOf(message);
    }

    private static ChatResponse response(AiMessage aiMessage) {
        return ChatResponse.builder().aiMessage(aiMessage).build();
    }
}
