package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.model.dto.PatchRepairFeedback;
import com.lin.repopilot.model.dto.TestCaseResultView;
import com.lin.repopilot.model.dto.TestQualitySummaryView;
import com.lin.repopilot.model.entity.PatchSuggestion;
import com.lin.repopilot.model.entity.PatchValidation;
import java.util.List;
import org.junit.jupiter.api.Test;

class PatchRepairFeedbackBuilderTest {

    private final AppProperties properties = new AppProperties();
    private final PatchRepairFeedbackBuilder builder = new PatchRepairFeedbackBuilder(
            new SecretScanner(properties), properties, new ObjectMapper());

    @Test
    void extractsCompileErrorsStripsWorkPrefixDeduplicatesAndBounds() {
        StringBuilder log = new StringBuilder();
        log.append("[ERROR] /work/src/main/java/a/A.java:[70,25] cannot find symbol\n");
        log.append("[ERROR] /work/src/main/java/a/A.java:[70,25] cannot find symbol\n");
        for (int i = 1; i <= 15; i++) {
            log.append("[ERROR] /work/src/main/java/a/B.java:[").append(i).append(",1] error ").append(i).append('\n');
        }
        PatchRepairFeedback feedback = builder.build(1, patch("READY", 1, null, null), validation(501L, "COMPILE_FAILED"),
                null, log.toString());

        assertEquals("COMPILE_FAILED", feedback.sandboxStatus());
        assertEquals(10, feedback.compileErrors().size());
        PatchRepairFeedback.CompileErrorItem first = feedback.compileErrors().get(0);
        assertEquals("src/main/java/a/A.java", first.file());
        assertEquals(70, first.line());
        assertEquals("cannot find symbol", first.message());
        assertFalse(feedback.compileErrors().get(0).file().startsWith("/work/"));
    }

    @Test
    void prefersFailedCasesFromStoredTestQualityAndMapsBaseline() {
        TestQualitySummaryView quality = quality(List.of(
                new TestCaseResultView(1L, 1L, 501L, "s", "com.mall.PayCallbackServiceTest",
                        "duplicateNotifyCreditsOnlyOnce", "FAILED", 12L,
                        "expected: <100> but was: <200>", "detail", "UNCHANGED_FAILURE"),
                new TestCaseResultView(2L, 1L, 501L, "s", "com.mall.OtherTest", "ok", "PASSED", 1L,
                        null, null, null)));
        PatchRepairFeedback feedback = builder.build(2, patch("READY", 2, null, null),
                validation(502L, "TEST_FAILED"), quality, "Tests run: 23, Failures: 1, Errors: 0\n");

        assertEquals(1, feedback.failedTests().size());
        assertEquals("duplicateNotifyCreditsOnlyOnce", feedback.failedTests().get(0).testName());
        assertTrue(feedback.failedTests().get(0).message().contains("expected: <100>"));
        assertNotNull(feedback.baselineCompare());
        assertEquals(501L, feedback.baselineCompare().baselineValidationId());
        assertEquals("COMPARED", feedback.baselineCompare().compareStatus());
        assertEquals(1, feedback.baselineCompare().unchangedFailureCount());
        assertEquals(502L, feedback.sourceValidationId());
    }

    @Test
    void fallsBackToLogParsingWhenStoredCasesUnavailable() {
        String log = "[ERROR] Failures:\n[ERROR]   com.mall.PayCallbackServiceTest.duplicateNotifyCreditsOnlyOnce:71\n";
        PatchRepairFeedback feedback = builder.build(1, patch("READY", 1, null, null),
                validation(501L, "TEST_FAILED"), null, log);
        assertFalse(feedback.failedTests().isEmpty());
        assertEquals("com.mall.PayCallbackServiceTest", feedback.failedTests().get(0).classname());
        assertEquals("duplicateNotifyCreditsOnlyOnce", feedback.failedTests().get(0).testName());
    }

    @Test
    void extractsEditRejectionsFromGenerationValidationJsonAndSummarizes() {
        String validationJson = "{\"submitted\":1,\"accepted\":0,\"rejected\":1,\"filesChanged\":[],\"items\":["
                + "{\"index\":0,\"file\":\"src/main/java/a/A.java\",\"status\":\"REJECTED\","
                + "\"reason\":\"应用编辑后调用了索引中不存在的方法：isCreditProcessed\",\"matchStartLine\":null,"
                + "\"matchEndLine\":null}]}";
        PatchSuggestion failed = patch("FAILED", 1, "NO_VALID_EDITS", validationJson);
        PatchRepairFeedback feedback = builder.build(1, failed, null, null, null);

        assertEquals("NO_VALID_EDITS", feedback.errorCode());
        assertEquals(1, feedback.editRejections().size());
        assertTrue(feedback.editRejections().get(0).contains("isCreditProcessed"));
        String summary = builder.summary(feedback);
        assertTrue(summary.contains("生成失败"));
        assertTrue(summary.contains("NO_VALID_EDITS"));
        assertTrue(summary.contains("isCreditProcessed"));
    }

    @Test
    void masksSecretsAndBoundsLogExcerpt() {
        StringBuilder log = new StringBuilder();
        log.append("[ERROR] /work/src/A.java:[1,1] token api_key=sk-abcdefghijklmnopqrstuvwxyz\n");
        for (int i = 0; i < 100; i++) {
            log.append("[ERROR] failure line ").append(i).append('\n');
        }
        PatchRepairFeedback feedback = builder.build(1, patch("READY", 1, null, null),
                validation(501L, "COMPILE_FAILED"), null, log.toString());
        assertNotNull(feedback.logExcerpt());
        assertTrue(feedback.logExcerpt().length() <= PatchRepairFeedbackBuilder.MAX_LOG_EXCERPT_CHARS);
        assertFalse(feedback.logExcerpt().contains("sk-abcdefghijklmnopqrstuvwxyz"));
        assertFalse(feedback.compileErrors().get(0).message().contains("sk-abcdefghijklmnopqrstuvwxyz"));
    }

    @Test
    void summaryForTestFailureMentionsFailedTestAndCount() {
        TestQualitySummaryView quality = quality(List.of(
                new TestCaseResultView(1L, 1L, 501L, "s", "com.mall.PayCallbackServiceTest",
                        "duplicateNotifyCreditsOnlyOnce", "FAILED", 12L,
                        "expected: <100> but was: <200>", null, null)));
        PatchRepairFeedback feedback = builder.build(1, patch("READY", 1, null, null),
                validation(501L, "TEST_FAILED"), quality, null);
        String summary = builder.summary(feedback);
        assertTrue(summary.startsWith("v1 TEST_FAILED"));
        assertTrue(summary.contains("duplicateNotifyCreditsOnlyOnce"));
        assertTrue(summary.length() <= 500);
    }

    @Test
    void prefersSandboxValidationErrorCodeAndMessageWhenPatchIsReady() {
        PatchValidation validation = validation(501L, "COMPILE_FAILED");
        validation.setErrorCode("COMPILE_FAILED");
        validation.setErrorMessage("mvn -o compile 失败（退出码 12）");
        PatchRepairFeedback feedback = builder.build(1, patch("READY", 1, null, null), validation, null, null);

        assertEquals("COMPILE_FAILED", feedback.errorCode());
        assertNotNull(feedback.errorMessage());
        assertTrue(feedback.errorMessage().contains("mvn -o compile"));
    }

    @Test
    void baselineCompareFallsBackToNotComparedWhenQualityMissing() {
        PatchRepairFeedback feedback = builder.build(1, patch("READY", 1, null, null),
                validation(501L, "COMPILE_FAILED"), null, null);

        assertNotNull(feedback.baselineCompare());
        assertEquals("NOT_COMPARED", feedback.baselineCompare().compareStatus());
        assertNull(feedback.baselineCompare().baselineValidationId());
        assertNull(feedback.baselineCompare().newFailureCount());
        assertTrue(feedback.baselineCompare().compareNote().contains("NOT_COMPARED"));
    }

    @Test
    void sanitizeFailsClosedWhenSecretScannerThrows() {
        SecretScanner failing = mock(SecretScanner.class);
        when(failing.redactText(anyString(), anyInt())).thenThrow(new RuntimeException("redact boom"));
        PatchRepairFeedbackBuilder failingBuilder = new PatchRepairFeedbackBuilder(failing, properties,
                new ObjectMapper());
        String log = "[ERROR] /work/src/A.java:[1,1] password=supersecretvalue\n";
        PatchSuggestion failed = patch("FAILED", 1, "NO_VALID_EDITS", null);
        failed.setErrorMessage("token=supersecretvalue");

        PatchRepairFeedback feedback = failingBuilder.build(1, failed,
                validation(501L, "COMPILE_FAILED"), null, log);

        assertEquals(PatchRepairFeedbackBuilder.REDACT_FAILED_PLACEHOLDER, feedback.errorMessage());
        assertFalse(feedback.errorMessage().contains("supersecretvalue"));
        assertNotNull(feedback.logExcerpt());
        assertFalse(feedback.logExcerpt().contains("supersecretvalue"));
        assertFalse(feedback.compileErrors().get(0).message().contains("supersecretvalue"));
    }

    private static PatchSuggestion patch(String status, int version, String errorCode, String validationJson) {
        PatchSuggestion p = new PatchSuggestion();
        p.setId(100L + version);
        p.setVersion(version);
        p.setStatus(status);
        p.setErrorCode(errorCode);
        p.setErrorMessage(errorCode == null ? null : "全部编辑未通过校验");
        p.setValidationJson(validationJson);
        return p;
    }

    private static PatchValidation validation(Long id, String status) {
        PatchValidation v = new PatchValidation();
        v.setId(id);
        v.setStatus(status);
        return v;
    }

    private static TestQualitySummaryView quality(List<TestCaseResultView> cases) {
        return new TestQualitySummaryView(9L, 501L, "AVAILABLE", null, null, null, "FAILED", "TEST_FAILED",
                23, 21, 1, 0, 1, 100L, 1, false, "NOT_AVAILABLE", null, null,
                501L, "AVAILABLE", "COMPARED", "按类名+用例名哈希匹配", 0, 0, 1, false, cases,
                null, null);
    }
}
