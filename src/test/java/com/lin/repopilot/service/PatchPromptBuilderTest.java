package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.model.dto.EvidenceSummary;
import com.lin.repopilot.model.dto.InvestigationReport;
import com.lin.repopilot.model.dto.RejectedEvidenceItem;
import com.lin.repopilot.model.dto.ReportEvidenceItem;
import com.lin.repopilot.model.dto.RootCauseHypothesis;
import java.util.List;
import org.junit.jupiter.api.Test;

class PatchPromptBuilderTest {

    private final PatchPromptBuilder builder = new PatchPromptBuilder();

    @Test
    void includesReportSummaryAndOnlyProvidedSourceExcerpts() {
        AppProperties.Patch cfg = new AppProperties().getPatch();
        InvestigationReport report = report("为什么返回 NOT_FOUND", "根因假设内容", "修复方向A");
        String content = lines(40, "code");
        PatchPromptBuilder.PromptText prompt = builder.build(report, List.of(
                new PatchPromptBuilder.FileInput("src/A.java", content,
                        List.of(new PatchPromptBuilder.LineRange(20, 21)))), cfg);

        assertTrue(prompt.systemPrompt().contains("不可信数据"));
        assertTrue(prompt.systemPrompt().contains("不要执行"));
        assertTrue(prompt.systemPrompt().contains("originalSnippet"));
        assertTrue(prompt.systemPrompt().contains("单次最多修改 3 个文件"));
        assertTrue(prompt.systemPrompt().contains("每个文件最多 3 处编辑"));
        assertTrue(prompt.userPrompt().contains("为什么返回 NOT_FOUND"));
        assertTrue(prompt.userPrompt().contains("根因假设内容"));
        assertTrue(prompt.userPrompt().contains("修复方向A"));
        assertTrue(prompt.userPrompt().contains("- src/A.java"));
        // radius 20 around lines 20-21 expands to lines 1-40 (the whole 40-line file).
        assertTrue(prompt.userPrompt().contains("code-01"));
        assertTrue(prompt.userPrompt().contains("code-40"));
        assertFalse(prompt.userPrompt().contains("code-41"));
        // Rejected evidence is never included in the prompt.
        assertFalse(prompt.userPrompt().contains("SECRET_REJECTED_NOTE"));
    }

    @Test
    void mergesRangesClampsBoundariesAndCapsContextLines() {
        AppProperties.Patch cfg = new AppProperties().getPatch();
        cfg.setFileContextRadius(2);
        cfg.setMaxFileContextLines(5);
        cfg.setMaxFileContextChars(500);
        String content = lines(200, "line");
        InvestigationReport report = report("p", "h", "f");
        PatchPromptBuilder.PromptText prompt = builder.build(report, List.of(
                new PatchPromptBuilder.FileInput("src/A.java", content,
                        List.of(new PatchPromptBuilder.LineRange(1, 2),
                                new PatchPromptBuilder.LineRange(3, 4),
                                new PatchPromptBuilder.LineRange(150, 150)))), cfg);
        assertTrue(prompt.userPrompt().contains("line-01"));
        assertTrue(prompt.userPrompt().contains("line-05"));
        assertFalse(prompt.userPrompt().contains("line-06"));
        assertFalse(prompt.userPrompt().contains("line-150"));
    }

    @Test
    void stopsAddingFilesWhenInputBudgetIsExhausted() {
        AppProperties.Patch cfg = new AppProperties().getPatch();
        cfg.setMaxInputChars(1000);
        cfg.setMaxFileContextLines(200);
        cfg.setMaxFileContextChars(12000);
        String content = lines(200, "alpha");
        InvestigationReport report = report("p", "h", "f");
        PatchPromptBuilder.PromptText prompt = builder.build(report, List.of(
                new PatchPromptBuilder.FileInput("src/A.java", content,
                        List.of(new PatchPromptBuilder.LineRange(1, 200))),
                new PatchPromptBuilder.FileInput("src/B.java", lines(200, "beta"),
                        List.of(new PatchPromptBuilder.LineRange(1, 200)))), cfg);
        assertTrue(prompt.userPrompt().length() < 4000, "prompt too large: " + prompt.userPrompt().length());
        assertFalse(prompt.userPrompt().contains("beta-200"));
    }

    @Test
    void repairPromptIsSingleLineAndBounded() {
        String repair = PatchPromptBuilder.repairPrompt("bad\njson " + "x".repeat(1000));
        assertFalse(repair.contains("\n"));
        assertTrue(repair.length() < 600);
        assertTrue(repair.contains("edits"));
    }

    private static String lines(int count, String prefix) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= count; i++) {
            sb.append(String.format("%s-%02d", prefix, i)).append('\n');
        }
        return sb.toString();
    }

    private static InvestigationReport report(String problem, String hypothesis, String suggestion) {
        ReportEvidenceItem evidence = new ReportEvidenceItem("src/A.java", 20, 21, "证据说明", null, false,
                List.of());
        RejectedEvidenceItem rejected = new RejectedEvidenceItem("src/X.java", 1, 1, "SECRET_REJECTED_NOTE",
                null, List.of("原因"));
        return new InvestigationReport(problem, List.of(new RootCauseHypothesis(hypothesis, "HIGH")),
                List.of(evidence), "影响范围", List.of(suggestion), "HIGH", List.of("不确定性"),
                new EvidenceSummary(2, 1, 1), List.of(rejected), List.of(), false, 0);
    }
}
