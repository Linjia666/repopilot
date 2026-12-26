package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.PatchSuggestionMapper;
import com.lin.repopilot.mapper.PatchValidationMapper;
import com.lin.repopilot.mapper.TestCaseResultMapper;
import com.lin.repopilot.mapper.TestQualitySummaryMapper;
import com.lin.repopilot.model.dto.TestQualitySummaryView;
import com.lin.repopilot.model.entity.InvestigationTask;
import com.lin.repopilot.model.entity.PatchSuggestion;
import com.lin.repopilot.model.entity.PatchValidation;
import com.lin.repopilot.model.entity.TestCaseResult;
import com.lin.repopilot.model.entity.TestQualitySummary;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class TestQualityServiceTest {

    private static final Long CURRENT_VID = 100L;
    private static final Long BASELINE_VID = 200L;

    private TestQualitySummaryMapper summaryMapper;
    private TestCaseResultMapper caseMapper;
    private PatchValidationMapper validationMapper;
    private PatchSuggestionMapper patchMapper;
    private InvestigationTaskMapper taskMapper;
    private TestQualityService service;

    private final List<TestQualitySummary> writtenSummaries = new ArrayList<>();
    private final List<TestCaseResult> insertedCases = new ArrayList<>();

    @BeforeEach
    void setUp() {
        summaryMapper = mock(TestQualitySummaryMapper.class);
        caseMapper = mock(TestCaseResultMapper.class);
        validationMapper = mock(PatchValidationMapper.class);
        patchMapper = mock(PatchSuggestionMapper.class);
        taskMapper = mock(InvestigationTaskMapper.class);
        AppProperties properties = new AppProperties();
        PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
        when(tx.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        service = new TestQualityService(summaryMapper, caseMapper, validationMapper, patchMapper,
                taskMapper, new SecretScanner(properties), properties, tx);

        writtenSummaries.clear();
        insertedCases.clear();
        doAnswer(inv -> {
            TestQualitySummary s = inv.getArgument(0);
            s.setId(700L);
            writtenSummaries.add(s);
            return 1;
        }).when(summaryMapper).insert(any(TestQualitySummary.class));
        doAnswer(inv -> {
            writtenSummaries.add(inv.getArgument(0));
            return 1;
        }).when(summaryMapper).update(any(TestQualitySummary.class));
        doAnswer(inv -> {
            List<TestCaseResult> batch = inv.getArgument(0);
            insertedCases.addAll(batch);
            return batch.size();
        }).when(caseMapper).insertBatch(any());
        when(caseMapper.findBySummaryId(any())).thenReturn(List.of());
    }

    @Test
    void availablePassingReportProducesPassedVerdictAndNullAutoBaselineCounts() {
        when(validationMapper.findById(CURRENT_VID)).thenReturn(validation(CURRENT_VID, 101L, "PASSED"));
        when(patchMapper.findById(101L)).thenReturn(patch(101L, 10L, 2));
        when(patchMapper.findByTaskId(10L)).thenReturn(List.of(patch(101L, 10L, 2)));

        service.persistAfterValidation(CURRENT_VID, "PASSED", 0,
                SurefireTestFixtures.frameOfXml(SurefireTestFixtures.passingSuiteXml()));

        TestQualitySummary s = writtenSummaries.get(0);
        assertEquals("AVAILABLE", s.getReportStatus());
        assertEquals("PASSED", s.getTestVerdict());
        assertEquals(2, s.getTotalCount());
        assertEquals(2, s.getPassedCount());
        assertEquals(0, s.getFailedCount());
        assertEquals(0, s.getErrorCount());
        assertEquals(12L, s.getCaseDurationMs());
        assertEquals("NOT_AVAILABLE", s.getCoverageStatus());
        assertNull(s.getLineCoveragePct());
        assertEquals("NOT_COMPARED", s.getCompareStatus());
        assertNull(s.getNewFailureCount());
        assertEquals(2, insertedCases.size());
        assertEquals("NONE", insertedCases.get(0).getCompareTag());
    }

    @Test
    void testFailedReportCountsFourStatusesAndRedactsSecrets() {
        String xml = SurefireTestFixtures.suiteXml("S", "tests=\"4\" failures=\"1\" errors=\"1\" skipped=\"1\"",
                SurefireTestFixtures.caseXml("ok", "S", "0.01", "")
                        + SurefireTestFixtures.caseXml("f", "S", "0.01",
                        "<failure message=\"expected password=FakeSecret12345 to match\">detail</failure>")
                        + SurefireTestFixtures.caseXml("e", "S", "0.01", "<error message=\"boom\">trace</error>")
                        + SurefireTestFixtures.caseXml("s", "S", "0.01", "<skipped/>"));

        service.persistAfterValidation(CURRENT_VID, "TEST_FAILED", 14, SurefireTestFixtures.frameOfXml(xml));

        TestQualitySummary s = writtenSummaries.get(0);
        assertEquals("AVAILABLE", s.getReportStatus());
        assertEquals("FAILED", s.getTestVerdict());
        assertEquals(1, s.getFailedCount());
        assertEquals(1, s.getErrorCount());
        assertEquals(1, s.getSkippedCount());
        assertEquals(1, s.getPassedCount());
        TestCaseResult failed = insertedCases.stream().filter(c -> "FAILED".equals(c.getStatus())).findFirst().orElseThrow();
        assertFalse(failed.getFailureMessage().contains("FakeSecret12345"));
        assertTrue(failed.getFailureMessage().contains("***"));
    }

    @Test
    void testFailedExitWithCleanReportDetailIsStillJudgedNotPassed() {
        service.persistAfterValidation(CURRENT_VID, "TEST_FAILED", 14,
                SurefireTestFixtures.frameOfXml(SurefireTestFixtures.passingSuiteXml()));
        TestQualitySummary s = writtenSummaries.get(0);
        assertEquals("FAILED", s.getTestVerdict());
        assertTrue(s.getParseNote().contains("TEST_FAILED"));
    }

    @Test
    void suiteAttributeFailureOverridesMissingDetailForSafety() {
        String xml = SurefireTestFixtures.suiteXml("S", "tests=\"1\" failures=\"1\" errors=\"0\" skipped=\"0\"",
                SurefireTestFixtures.caseXml("a", "S", "0.01", ""));
        service.persistAfterValidation(CURRENT_VID, "PASSED", 0, SurefireTestFixtures.frameOfXml(xml));
        TestQualitySummary s = writtenSummaries.get(0);
        assertEquals("FAILED", s.getTestVerdict());
        assertNotNull(s.getParseNote());
    }

    @Test
    void allSkippedReportGetsAllSkippedVerdict() {
        String xml = SurefireTestFixtures.suiteXml("S", "tests=\"2\" failures=\"0\" errors=\"0\" skipped=\"2\"",
                SurefireTestFixtures.caseXml("a", "S", "0", "<skipped/>")
                        + SurefireTestFixtures.caseXml("b", "S", "0", "<skipped/>"));
        service.persistAfterValidation(CURRENT_VID, "PASSED", 0, SurefireTestFixtures.frameOfXml(xml));
        assertEquals("ALL_SKIPPED", writtenSummaries.get(0).getTestVerdict());
    }

    @Test
    void nonCompletedTestRunsAreNotAvailableWithNullCounts() {
        String partialFrame = SurefireTestFixtures.frameOfXml(SurefireTestFixtures.passingSuiteXml());

        service.persistAfterValidation(CURRENT_VID, "COMPILE_FAILED", 12, null);
        TestQualitySummary compileFail = writtenSummaries.get(0);
        assertEquals("NOT_AVAILABLE", compileFail.getReportStatus());
        assertEquals("NOT_AVAILABLE", compileFail.getTestVerdict());
        assertEquals("NOT_EXECUTED", compileFail.getReasonCode());
        assertNull(compileFail.getTotalCount());
        assertNull(compileFail.getPassedCount());
        assertNull(compileFail.getFailedCount());

        writtenSummaries.clear();
        service.persistAfterValidation(CURRENT_VID, "TIMEOUT", 13, partialFrame);
        TestQualitySummary timeout = writtenSummaries.get(0);
        assertEquals("NOT_AVAILABLE", timeout.getReportStatus());
        assertEquals("NOT_EXECUTED", timeout.getReasonCode());
        assertNull(timeout.getTotalCount());

        writtenSummaries.clear();
        service.persistAfterValidation(CURRENT_VID, "DEPENDENCY_UNAVAILABLE", 12, null);
        assertEquals("NOT_AVAILABLE", writtenSummaries.get(0).getReportStatus());
    }

    @Test
    void missingOrCorruptFrameOrZeroCasesNeverPass() {
        service.persistAfterValidation(CURRENT_VID, "PASSED", 0, null);
        assertEquals("NOT_AVAILABLE", writtenSummaries.get(0).getReportStatus());
        assertEquals("FRAME_INVALID", writtenSummaries.get(0).getReasonCode());
        assertNull(writtenSummaries.get(0).getTotalCount());

        writtenSummaries.clear();
        service.persistAfterValidation(CURRENT_VID, "PASSED", 0, "\nM 0 0 1\nE\n");
        assertEquals("TRUNCATED", writtenSummaries.get(0).getReasonCode());

        writtenSummaries.clear();
        service.persistAfterValidation(CURRENT_VID, "PASSED", 0, "\nM 0 0 0\nE\n");
        assertEquals("NO_REPORT", writtenSummaries.get(0).getReasonCode());

        String emptyCases = SurefireTestFixtures.suiteXml("S", "tests=\"0\" failures=\"0\" errors=\"0\" skipped=\"0\"", "");
        writtenSummaries.clear();
        service.persistAfterValidation(CURRENT_VID, "PASSED", 0, SurefireTestFixtures.frameOfXml(emptyCases));
        assertEquals("NOT_AVAILABLE", writtenSummaries.get(0).getReportStatus());
        assertEquals("NO_REPORT", writtenSummaries.get(0).getReasonCode());
        assertNull(writtenSummaries.get(0).getTotalCount());
    }

    @Test
    void longFailureStringsAreSanitizedAndClippedForColumns() {
        String longMsg = "password=FakeSecret12345" + "x".repeat(3_000);
        String xml = SurefireTestFixtures.suiteXml("S", "tests=\"1\" failures=\"1\" errors=\"0\" skipped=\"0\"",
                SurefireTestFixtures.caseXml("a", "S", "0.01",
                        "<failure message=\"" + longMsg + "\">" + "y".repeat(9_000) + "</failure>"));
        service.persistAfterValidation(CURRENT_VID, "TEST_FAILED", 14, SurefireTestFixtures.frameOfXml(xml));
        TestCaseResult c = insertedCases.get(0);
        assertTrue(c.getFailureMessage().length() <= 1_000);
        assertTrue(c.getFailureDetail().length() <= 4_000);
        assertFalse(c.getFailureMessage().contains("FakeSecret12345"));
    }

    @Test
    void persistSwallowsStorageErrorsWithoutThrowing() {
        when(summaryMapper.insert(any())).thenThrow(new RuntimeException("db down"));
        service.persistAfterValidation(CURRENT_VID, "PASSED", 0,
                SurefireTestFixtures.frameOfXml(SurefireTestFixtures.passingSuiteXml()));
        // no exception propagated
    }

    @Test
    void getByValidationIdReturns404WhenValidationMissingOrNotAvailableViewWhenNoSummary() {
        BizException e = assertThrows(BizException.class, () -> service.getByValidationId(999L));
        assertEquals(ErrorCode.PATCH_VALIDATION_NOT_FOUND, e.errorCode());

        when(validationMapper.findById(CURRENT_VID)).thenReturn(validation(CURRENT_VID, 101L, "TEST_FAILED"));
        TestQualitySummaryView missing = service.getByValidationId(CURRENT_VID);
        assertEquals("NOT_AVAILABLE", missing.reportStatus());
        assertEquals("SUMMARY_MISSING", missing.reasonCode());
        assertNull(missing.totalCount());
        assertNull(missing.id());
        assertTrue(missing.cases().isEmpty());

        when(validationMapper.findById(CURRENT_VID)).thenReturn(validation(CURRENT_VID, 101L, "RUNNING"));
        assertEquals("VALIDATION_RUNNING", service.getByValidationId(CURRENT_VID).reasonCode());
    }

    @Test
    void getByValidationIdLimitsEmbeddedCasesTo500() {
        TestQualitySummary summary = availableSummary(700L, CURRENT_VID);
        when(validationMapper.findById(CURRENT_VID)).thenReturn(validation(CURRENT_VID, 101L, "PASSED"));
        when(summaryMapper.findByValidationId(CURRENT_VID)).thenReturn(summary);
        List<TestCaseResult> rows = new ArrayList<>();
        for (int i = 0; i < 600; i++) {
            rows.add(caseRow("m" + i, "PASSED"));
        }
        when(caseMapper.findBySummaryId(700L)).thenReturn(rows);

        TestQualitySummaryView view = service.getByValidationId(CURRENT_VID);
        assertEquals(500, view.cases().size());
        assertTrue(view.caseListTruncated());
    }

    @Test
    void autoBaselineComputesNewFixedUnchangedAndSkipRules() {
        // Current v2 cases: A fixed, B unchanged, C newly failing (was pass), E brand-new failure,
        // F was failing in base but skipped now (must NOT count as fixed).
        List<TestCaseResult> current = new ArrayList<>();
        current.add(caseRow("A", "PASSED"));
        current.add(caseRow("B", "FAILED"));
        current.add(caseRow("C", "ERROR"));
        current.add(caseRow("E", "FAILED"));
        current.add(caseRow("F", "SKIPPED"));
        // set keys via service insert: build stored objects with matching hashes
        for (TestCaseResult c : current) {
            c.setCaseKeyHash(PatchReviewSupport.sha256Hex("S\0" + c.getTestName()));
            c.setSummaryId(700L);
            c.setId(7000L + current.indexOf(c));
        }
        TestQualitySummary currentSummary = availableSummary(700L, CURRENT_VID);
        when(validationMapper.findById(CURRENT_VID)).thenReturn(validation(CURRENT_VID, 101L, "TEST_FAILED"));
        when(summaryMapper.findByValidationId(CURRENT_VID)).thenReturn(currentSummary);
        when(caseMapper.findBySummaryId(700L)).thenReturn(current);

        // Explicit baseline V1 id=200:
        PatchValidation baseVal = validation(BASELINE_VID, 102L, "TEST_FAILED");
        when(validationMapper.findById(BASELINE_VID)).thenReturn(baseVal);
        when(patchMapper.findById(101L)).thenReturn(patch(101L, 10L, 2));
        when(patchMapper.findById(102L)).thenReturn(patch(102L, 10L, 1));
        when(taskMapper.findById(10L)).thenReturn(task(10L, 50L));
        TestQualitySummary baseSummary = availableSummary(800L, BASELINE_VID);
        when(summaryMapper.findByValidationId(BASELINE_VID)).thenReturn(baseSummary);

        List<TestCaseResult> baseCases = List.of(
                caseWithKey("A", "FAILED"), caseWithKey("B", "FAILED"), caseWithKey("C", "PASSED"),
                caseWithKey("D", "FAILED"), caseWithKey("F", "ERROR"));
        when(caseMapper.findBySummaryId(800L)).thenReturn(baseCases);

        TestQualitySummaryView view = service.updateBaseline(CURRENT_VID, BASELINE_VID);

        // Base has A,B,D,F failing; Current has A pass, B fail, C error, E fail, F skipped.
        assertEquals("COMPARED", view.compareStatus());
        assertEquals(BASELINE_VID, view.baselineValidationId());
        assertEquals(2, view.newFailureCount());       // C, E
        assertEquals(1, view.fixedFailureCount());     // A only (F skipped not counted)
        assertEquals(1, view.unchangedFailureCount()); // B
        assertFalse(view.compareNote().isBlank());
    }

    @Test
    void persistUsesAutoBaselineFromPreviousPatchVersionLatestTerminalValidation() {
        PatchSuggestion curPatch = patch(101L, 10L, 3);
        PatchSuggestion prevPatch = patch(102L, 10L, 2);
        when(validationMapper.findById(CURRENT_VID)).thenReturn(validation(CURRENT_VID, 101L, "PASSED"));
        when(patchMapper.findById(101L)).thenReturn(curPatch);
        when(patchMapper.findByTaskId(10L)).thenReturn(List.of(curPatch, prevPatch));
        when(validationMapper.findLatestTerminalByPatchId(102L))
                .thenReturn(validation(BASELINE_VID, 102L, "TEST_FAILED"));
        TestQualitySummary baseSummary = availableSummary(800L, BASELINE_VID);
        when(summaryMapper.findByValidationId(BASELINE_VID)).thenReturn(baseSummary);
        when(caseMapper.findBySummaryId(800L)).thenReturn(List.of());

        service.persistAfterValidation(CURRENT_VID, "PASSED", 0,
                SurefireTestFixtures.frameOfXml(SurefireTestFixtures.passingSuiteXml()));

        TestQualitySummary s = writtenSummaries.get(0);
        assertEquals(BASELINE_VID, s.getBaselineValidationId());
        assertEquals("COMPARED", s.getCompareStatus());
        assertEquals(0, s.getNewFailureCount());
    }

    @Test
    void autoBaselineMissingOrBaselineUnavailableDoesNotReportZeroComparedFailures() {
        when(validationMapper.findById(CURRENT_VID)).thenReturn(validation(CURRENT_VID, 101L, "PASSED"));
        when(patchMapper.findById(101L)).thenReturn(patch(101L, 10L, 1));
        when(patchMapper.findByTaskId(10L)).thenReturn(List.of(patch(101L, 10L, 1)));

        service.persistAfterValidation(CURRENT_VID, "PASSED", 0,
                SurefireTestFixtures.frameOfXml(SurefireTestFixtures.passingSuiteXml()));
        TestQualitySummary noBase = writtenSummaries.get(0);
        assertEquals("NOT_COMPARED", noBase.getCompareStatus());
        assertNull(noBase.getNewFailureCount());
        assertNull(noBase.getFixedFailureCount());

        // Baseline exists as terminal validation but its quality report is NOT_AVAILABLE
        writtenSummaries.clear();
        when(patchMapper.findById(101L)).thenReturn(patch(101L, 10L, 2));
        when(patchMapper.findByTaskId(10L)).thenReturn(
                List.of(patch(101L, 10L, 2), patch(102L, 10L, 1)));
        when(validationMapper.findLatestTerminalByPatchId(102L))
                .thenReturn(validation(BASELINE_VID, 102L, "COMPILE_FAILED"));
        TestQualitySummary baseNa = new TestQualitySummary();
        baseNa.setId(800L);
        baseNa.setReportStatus("NOT_AVAILABLE");
        when(summaryMapper.findByValidationId(BASELINE_VID)).thenReturn(baseNa);

        service.persistAfterValidation(CURRENT_VID, "PASSED", 0,
                SurefireTestFixtures.frameOfXml(SurefireTestFixtures.passingSuiteXml()));
        TestQualitySummary s = writtenSummaries.get(0);
        assertEquals("NOT_COMPARED", s.getCompareStatus());
        assertEquals("NOT_AVAILABLE", s.getBaselineReportStatus());
        assertNull(s.getNewFailureCount());
    }

    @Test
    void casesTruncatedBlocksDiffToAvoidIncompleteComparison() {
        when(validationMapper.findById(CURRENT_VID)).thenReturn(validation(CURRENT_VID, 101L, "PASSED"));
        when(patchMapper.findById(101L)).thenReturn(patch(101L, 10L, 2));
        when(patchMapper.findByTaskId(10L)).thenReturn(List.of(patch(101L, 10L, 2), patch(102L, 10L, 1)));
        when(validationMapper.findLatestTerminalByPatchId(102L))
                .thenReturn(validation(BASELINE_VID, 102L, "TEST_FAILED"));
        TestQualitySummary baseSummary = availableSummary(800L, BASELINE_VID);
        baseSummary.setCasesTruncated(true);
        when(summaryMapper.findByValidationId(BASELINE_VID)).thenReturn(baseSummary);

        service.persistAfterValidation(CURRENT_VID, "PASSED", 0,
                SurefireTestFixtures.frameOfXml(SurefireTestFixtures.passingSuiteXml()));
        TestQualitySummary s = writtenSummaries.get(0);
        assertEquals("NOT_COMPARED", s.getCompareStatus());
        assertNull(s.getNewFailureCount());
    }

    @Test
    void updateBaselineRejectsSelfRunningCrossSnapshotAndMissing() {
        PatchValidation current = validation(CURRENT_VID, 101L, "TEST_FAILED");
        when(validationMapper.findById(CURRENT_VID)).thenReturn(current);
        TestQualitySummary summary = availableSummary(700L, CURRENT_VID);
        when(summaryMapper.findByValidationId(CURRENT_VID)).thenReturn(summary);
        when(patchMapper.findById(101L)).thenReturn(patch(101L, 10L, 2));
        when(taskMapper.findById(10L)).thenReturn(task(10L, 50L));

        // Self
        assertEquals(ErrorCode.TEST_QUALITY_BASELINE_INVALID,
                assertThrows(BizException.class, () -> service.updateBaseline(CURRENT_VID, CURRENT_VID)).errorCode());

        // Running baseline
        when(validationMapper.findById(300L)).thenReturn(validation(300L, 101L, "RUNNING"));
        assertEquals(ErrorCode.TEST_QUALITY_BASELINE_INVALID,
                assertThrows(BizException.class, () -> service.updateBaseline(CURRENT_VID, 300L)).errorCode());

        // Cross snapshot
        when(validationMapper.findById(301L)).thenReturn(validation(301L, 103L, "TEST_FAILED"));
        when(patchMapper.findById(103L)).thenReturn(patch(103L, 11L, 1));
        when(taskMapper.findById(11L)).thenReturn(task(11L, 51L));
        assertEquals(ErrorCode.TEST_QUALITY_BASELINE_INVALID,
                assertThrows(BizException.class, () -> service.updateBaseline(CURRENT_VID, 301L)).errorCode());

        // Missing baseline validation -> 404 PATCH_VALIDATION_NOT_FOUND
        assertEquals(ErrorCode.PATCH_VALIDATION_NOT_FOUND,
                assertThrows(BizException.class, () -> service.updateBaseline(CURRENT_VID, 999L)).errorCode());

        // Missing target validation -> 404
        assertEquals(ErrorCode.PATCH_VALIDATION_NOT_FOUND,
                assertThrows(BizException.class, () -> service.updateBaseline(888L, 1L)).errorCode());
    }

    @Test
    void updateBaselineValidatesExplicitBaselineBeforeSummaryAndUsesConsistentCodes() {
        when(validationMapper.findById(CURRENT_VID)).thenReturn(validation(CURRENT_VID, 101L, "PASSED"));
        assertEquals(ErrorCode.INVALID_PARAMETER,
                assertThrows(BizException.class, () -> service.updateBaseline(CURRENT_VID, 0L)).errorCode());

        // Summary missing, but explicit baseline does not exist -> 404 takes precedence over summary-missing 409
        assertEquals(ErrorCode.PATCH_VALIDATION_NOT_FOUND,
                assertThrows(BizException.class, () -> service.updateBaseline(CURRENT_VID, 999L)).errorCode());

        when(validationMapper.findById(BASELINE_VID)).thenReturn(validation(BASELINE_VID, 102L, "TEST_FAILED"));
        when(patchMapper.findById(102L)).thenReturn(patch(102L, 10L, 1));
        when(taskMapper.findById(10L)).thenReturn(task(10L, 50L));
        BizException e = assertThrows(BizException.class, () -> service.updateBaseline(CURRENT_VID, BASELINE_VID));
        assertEquals(ErrorCode.TEST_QUALITY_BASELINE_INVALID, e.errorCode());
    }

    @Test
    void autoBaselineDoesNotFallbackWhenNewestLowerVersionHasNoTerminalValidation() {
        PatchSuggestion cur = patch(101L, 10L, 3);
        PatchSuggestion mid = patch(105L, 10L, 2);
        PatchSuggestion oldest = patch(102L, 10L, 1);
        when(validationMapper.findById(CURRENT_VID)).thenReturn(validation(CURRENT_VID, 101L, "PASSED"));
        when(patchMapper.findById(101L)).thenReturn(cur);
        when(patchMapper.findByTaskId(10L)).thenReturn(List.of(cur, mid, oldest));
        when(validationMapper.findLatestTerminalByPatchId(105L)).thenReturn(null);

        service.persistAfterValidation(CURRENT_VID, "PASSED", 0,
                SurefireTestFixtures.frameOfXml(SurefireTestFixtures.passingSuiteXml()));

        TestQualitySummary s = writtenSummaries.get(0);
        assertNull(s.getBaselineValidationId());
        assertEquals("NOT_COMPARED", s.getCompareStatus());
        assertNull(s.getNewFailureCount());
        verify(validationMapper, never()).findLatestTerminalByPatchId(102L);
    }

    @Test
    void attributeMismatchConservativelyMarksVerdictFailedEvenWhenSandboxPassed() {
        String xml = SurefireTestFixtures.suiteXml("S", "tests=\"2\" failures=\"0\" errors=\"0\" skipped=\"0\"",
                SurefireTestFixtures.caseXml("onlyOne", "S", "0.01", ""));
        service.persistAfterValidation(CURRENT_VID, "PASSED", 0, SurefireTestFixtures.frameOfXml(xml));

        TestQualitySummary s = writtenSummaries.get(0);
        assertEquals("AVAILABLE", s.getReportStatus());
        assertEquals("FAILED", s.getTestVerdict());
        assertNotNull(s.getParseNote());
        assertTrue(s.getParseNote().contains("宁判未通过"));
    }

    private static TestQualitySummary availableSummary(long id, Long validationId) {
        TestQualitySummary s = new TestQualitySummary();
        s.setId(id);
        s.setPatchValidationId(validationId);
        s.setReportStatus("AVAILABLE");
        s.setTestVerdict("PASSED");
        s.setCasesTruncated(false);
        s.setCoverageStatus("NOT_AVAILABLE");
        return s;
    }

    private static TestCaseResult caseRow(String name, String status) {
        TestCaseResult c = new TestCaseResult();
        c.setTestName(name);
        c.setClassname("S");
        c.setStatus(status);
        return c;
    }

    private static TestCaseResult caseWithKey(String name, String status) {
        TestCaseResult c = caseRow(name, status);
        c.setCaseKeyHash(PatchReviewSupport.sha256Hex("S\0" + name));
        return c;
    }

    private static PatchValidation validation(Long id, Long patchId, String status) {
        PatchValidation v = new PatchValidation();
        v.setId(id);
        v.setPatchSuggestionId(patchId);
        v.setStatus(status);
        return v;
    }

    private static PatchSuggestion patch(Long id, Long taskId, int version) {
        PatchSuggestion p = new PatchSuggestion();
        p.setId(id);
        p.setInvestigationTaskId(taskId);
        p.setVersion(version);
        return p;
    }

    private static InvestigationTask task(Long id, Long snapshotId) {
        InvestigationTask t = new InvestigationTask();
        t.setId(id);
        t.setSnapshotId(snapshotId);
        return t;
    }
}
