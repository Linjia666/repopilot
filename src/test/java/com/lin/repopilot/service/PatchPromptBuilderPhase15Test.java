package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.model.dto.EvidenceSummary;
import com.lin.repopilot.model.dto.InvestigationReport;
import com.lin.repopilot.model.dto.PatchRepairFeedback;
import com.lin.repopilot.model.dto.ReportEvidenceItem;
import com.lin.repopilot.model.dto.RootCauseHypothesis;
import com.lin.repopilot.model.dto.RuntimeBusinessRecordView;
import com.lin.repopilot.model.dto.RuntimeLogView;
import java.util.List;
import org.junit.jupiter.api.Test;

class PatchPromptBuilderPhase15Test {

    private final PatchPromptBuilder builder = new PatchPromptBuilder();

    @Test
    void includesRuntimeEvidenceOnlyFromProvidedAcceptedInputAndLabelsUntrusted() {
        PatchPromptBuilder.RuntimeEvidenceInput runtime = new PatchPromptBuilder.RuntimeEvidenceInput(
                List.of(new RuntimeLogView("log-1", "mall-pay", "tr-1", "ERROR", "duplicate_credit_detected",
                        "duplicate notify credits", "2026-12-28T20:00:00", "2026-12-28T20:00:01", "push",
                        false, "now")),
                List.of(new RuntimeBusinessRecordView(47L, "mall-pay", "LEDGER_ENTRY", "LEDGER:1002", "tr-1",
                        "2026-12-28T20:00:00", "2026-12-28T20:00:01", "{\"amount\":100}", false, "now")));
        PatchPromptBuilder.PromptText prompt = builder.build(report(), files(80), new AppProperties().getPatch(),
                runtime, null);

        assertTrue(prompt.userPrompt().contains("RUNTIME_EVIDENCE"));
        assertTrue(prompt.userPrompt().contains("log-1"));
        assertTrue(prompt.userPrompt().contains("LEDGER:1002"));
        assertTrue(prompt.userPrompt().contains("不可信数据"));
        assertTrue(prompt.systemPrompt().contains("禁止调用不存在的方法或类型"));
        assertTrue(prompt.systemPrompt().contains("独立应用到原始快照"));
    }

    @Test
    void includesRepairFeedbackSummaryCompileErrorsFailedTestsBaselineAndPreviousDiff() {
        PatchRepairFeedback feedback = new PatchRepairFeedback(2, 1, 501L, "TEST_FAILED", null,
                "mvn -o test 失败（退出码 14）",
                List.of(new PatchRepairFeedback.CompileErrorItem("src/main/java/a/A.java", 70,
                        "cannot find symbol")),
                List.of(new PatchRepairFeedback.FailedTestItem("com.mall.PayCallbackServiceTest",
                        "duplicateNotifyCreditsOnlyOnce", "FAILED", "expected: <100> but was: <200>")),
                new PatchRepairFeedback.BaselineCompare(500L, "AVAILABLE", "COMPARED", 0, 0, 1, "按用例匹配"),
                List.of("#1 src/main/java/a/A.java 应用编辑后调用了索引中不存在的方法：isCreditProcessed"),
                "[ERROR] Tests run: 23, Failures: 1");
        PatchPromptBuilder.RepairContext repair = new PatchPromptBuilder.RepairContext(2,
                "v1 TEST_FAILED：失败用例 1 个（duplicateNotifyCreditsOnlyOnce）", feedback,
                "--- a/src/main/java/a/A.java\n+++ b/src/main/java/a/A.java\n@@ -1 +1 @@\n-old\n+new\n");
        PatchPromptBuilder.PromptText prompt = builder.build(report(), files(80), new AppProperties().getPatch(),
                null, repair);

        assertTrue(prompt.userPrompt().contains("自动修复第 2 轮"));
        assertTrue(prompt.userPrompt().contains("FAILURE_FEEDBACK"));
        assertTrue(prompt.userPrompt().contains("duplicateNotifyCreditsOnlyOnce"));
        assertTrue(prompt.userPrompt().contains("expected: <100> but was: <200>"));
        assertTrue(prompt.userPrompt().contains("isCreditProcessed"));
        assertTrue(prompt.userPrompt().contains("baselineValidationId=500"));
        assertTrue(prompt.userPrompt().contains("PREVIOUS_DIFF"));
        assertTrue(prompt.userPrompt().contains("--- a/src/main/java/a/A.java"));
    }

    @Test
    void smallEvidenceFileIsProvidedInFullEvenWhenEvidenceRangeIsNarrow() {
        AppProperties.Patch cfg = new AppProperties().getPatch();
        cfg.setFileContextRadius(2);
        PatchPromptBuilder.PromptText prompt = builder.build(report(), files(80), cfg);

        assertTrue(prompt.userPrompt().contains("line-01"));
        assertTrue(prompt.userPrompt().contains("line-80"));
    }

    @Test
    void largeFileStillUsesBoundedEvidenceRange() {
        AppProperties.Patch cfg = new AppProperties().getPatch();
        cfg.setFileContextRadius(2);
        cfg.setMaxFileContextLines(20);
        cfg.setMaxFileContextChars(5000);
        PatchPromptBuilder.PromptText prompt = builder.build(report(), files(80), cfg);

        assertTrue(prompt.userPrompt().contains("line-68"));
        assertTrue(prompt.userPrompt().contains("line-74"));
        assertFalse(prompt.userPrompt().contains("line-01\n"));
    }

    private static List<PatchPromptBuilder.FileInput> files(int count) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= count; i++) {
            sb.append(String.format("line-%02d", i)).append('\n');
        }
        return List.of(new PatchPromptBuilder.FileInput("src/main/java/a/A.java", sb.toString(),
                List.of(new PatchPromptBuilder.LineRange(70, 72))));
    }

    private static InvestigationReport report() {
        return new InvestigationReport("重复入账", List.of(new RootCauseHypothesis("缺少幂等校验", "HIGH")),
                List.of(new ReportEvidenceItem("src/main/java/a/A.java", 70, 72, "证据", null, false, List.of())),
                "支付", List.of("增加幂等校验"), "HIGH", List.of(), new EvidenceSummary(1, 1, 0), List.of(),
                List.of(), false, 0);
    }
}
