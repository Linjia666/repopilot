package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.agent.tool.ToolSpecification;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Phase 14 isolation guarantees: runtime tools are read-only whitelisted queries, knowledge is
 * never a tool or an evidence source, and raw credentials never survive ingestion.
 */
class RuntimeEvidenceIsolationTest {

    @Test
    void runtimeToolsAreReadOnlyAndKnowledgeIsNotExposed() {
        InvestigationToolbox toolbox = new InvestigationToolbox(mock(IndexJobService.class),
                mock(SourceService.class), mock(FileTreeService.class), new ObjectMapper(),
                mock(RuntimeEvidenceService.class));
        Set<String> names = toolbox.specifications().stream().map(ToolSpecification::name)
                .collect(Collectors.toSet());
        assertTrue(names.contains(InvestigationToolbox.QUERY_LOGS_BY_TRACE));
        assertTrue(names.contains(InvestigationToolbox.QUERY_BUSINESS_RECORD));
        assertFalse(names.contains("execute_sql"));
        assertFalse(names.contains("write_business_record"));
        assertFalse(names.contains("search_knowledge"));
    }

    @Test
    void runtimeReportSchemaRejectsUnknownCitationKind() {
        InvestigationReportValidator validator = new InvestigationReportValidator(new ObjectMapper(),
                mock(com.lin.repopilot.mapper.IndexedFileMapper.class),
                mock(com.lin.repopilot.mapper.CallEdgeMapper.class), mock(SourceService.class),
                mock(RuntimeEvidenceService.class), mock(com.lin.repopilot.mapper.RuntimeEvidenceCitationMapper.class),
                mock(com.lin.repopilot.mapper.TicketInvestigationMapper.class),
                mock(com.lin.repopilot.mapper.BugTicketMapper.class));
        String raw = "{\"problemRestatement\":\"p\","
                + "\"rootCauseHypotheses\":[{\"hypothesis\":\"h\",\"confidence\":\"LOW\"}],"
                + "\"evidence\":[],"
                + "\"runtimeEvidence\":[{\"kind\":\"KNOWLEDGE\",\"sourceId\":\"1\",\"note\":\"knowledge\"}],"
                + "\"impactScope\":\"i\",\"fixSuggestions\":[\"f\"],"
                + "\"confidence\":\"LOW\",\"uncertainties\":[]}";
        InvestigationReportValidator.ValidationOutcome outcome = validator.validate(
                raw, 6L, 3L, 12, new SourceReadTracker(), new RuntimeReadTracker(new ObjectMapper()), 55L);
        assertFalse(outcome.valid());
        assertTrue(outcome.errorMessage().contains("runtimeEvidence[0].kind"));
    }

    @Test
    void runtimePromptPrioritisesRuntimeToolsWhenEnabled() {
        String enabled = InvestigationPrompts.systemPrompt(14, 3, 12, true);
        assertTrue(enabled.contains("query_logs_by_trace"));
        assertTrue(enabled.contains("runtimeEvidence"));
        assertTrue(enabled.contains("运行时证据优先规则"));
        String disabled = InvestigationPrompts.systemPrompt(14, 3, 12, false);
        assertFalse(disabled.contains("query_logs_by_trace"));
        assertFalse(disabled.contains("runtimeEvidence"));
    }

    @Test
    void runtimeWhitelistsAreClosedSets() {
        assertEquals(Set.of("ORDER", "PAYMENT", "NOTIFY_RECORD", "LEDGER_ENTRY"),
                RuntimeEvidenceService.RECORD_TYPES);
        assertEquals(Set.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR", "FATAL"),
                RuntimeEvidenceService.LEVELS);
        assertEquals(100, RuntimeEvidenceService.MAX_BATCH_ENTRIES);
        assertEquals(200, RuntimeEvidenceService.MAX_QUERY_LIMIT);
    }
}
