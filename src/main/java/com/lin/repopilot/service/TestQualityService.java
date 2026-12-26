package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.PatchSuggestionMapper;
import com.lin.repopilot.mapper.PatchValidationMapper;
import com.lin.repopilot.mapper.TestCaseResultMapper;
import com.lin.repopilot.mapper.TestQualitySummaryMapper;
import com.lin.repopilot.model.dto.TestCaseResultView;
import com.lin.repopilot.model.dto.TestQualitySummaryView;
import com.lin.repopilot.model.entity.InvestigationTask;
import com.lin.repopilot.model.entity.PatchSuggestion;
import com.lin.repopilot.model.entity.PatchValidation;
import com.lin.repopilot.model.entity.TestCaseResult;
import com.lin.repopilot.model.entity.TestQualitySummary;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Test quality read/persist service. Verdicts come strictly from sandbox execution status and parsed
 * Surefire XML reports (never from an LLM). When reports are unavailable/unparseable or validation did
 * not complete a test run, {@code reportStatus=NOT_AVAILABLE} and every count stays NULL (never 0-filled).
 * Baseline diffs operate purely on stored Surefire case rows without re-running the sandbox.
 */
@Service
public class TestQualityService {

    private static final Logger log = LoggerFactory.getLogger(TestQualityService.class);

    public static final String REPORT_AVAILABLE = "AVAILABLE";
    public static final String REPORT_NOT_AVAILABLE = "NOT_AVAILABLE";

    public static final String VERDICT_PASSED = "PASSED";
    public static final String VERDICT_FAILED = "FAILED";
    public static final String VERDICT_ALL_SKIPPED = "ALL_SKIPPED";
    public static final String VERDICT_NOT_AVAILABLE = "NOT_AVAILABLE";

    public static final String COMPARE_COMPARED = "COMPARED";
    public static final String COMPARE_NOT_COMPARED = "NOT_COMPARED";

    public static final String TAG_NONE = "NONE";
    public static final String TAG_NEW_FAILURE = "NEW_FAILURE";
    public static final String TAG_FIXED_FAILURE = "FIXED_FAILURE";
    public static final String TAG_UNCHANGED_FAILURE = "UNCHANGED_FAILURE";

    public static final String COVERAGE_NOT_AVAILABLE = "NOT_AVAILABLE";

    static final int MAX_PERSISTED_CASES = 2_000;
    static final int MAX_VIEW_CASES = 500;
    private static final int INSERT_CHUNK = 500;

    static final String COMPARE_RULE_NOTE =
            "按类名+用例名哈希匹配；修复失败=基线失败/错误且本次通过；本次跳过不计新增失败也不计修复失败";

    private static final Pattern ANSI = Pattern.compile("\\u001B\\[[0-9;?]*[ -/]*[@-~]");
    private static final Pattern OSC = Pattern.compile("\\u001B\\][^\\u0007]*(?:\\u0007|\\u001B\\\\)");

    private final TestQualitySummaryMapper summaryMapper;
    private final TestCaseResultMapper caseMapper;
    private final PatchValidationMapper validationMapper;
    private final PatchSuggestionMapper patchMapper;
    private final InvestigationTaskMapper taskMapper;
    private final SecretScanner secretScanner;
    private final AppProperties properties;
    private final TransactionTemplate transactionTemplate;

    public TestQualityService(TestQualitySummaryMapper summaryMapper, TestCaseResultMapper caseMapper,
                              PatchValidationMapper validationMapper, PatchSuggestionMapper patchMapper,
                              InvestigationTaskMapper taskMapper, SecretScanner secretScanner,
                              AppProperties properties, PlatformTransactionManager transactionManager) {
        this.summaryMapper = summaryMapper;
        this.caseMapper = caseMapper;
        this.validationMapper = validationMapper;
        this.patchMapper = patchMapper;
        this.taskMapper = taskMapper;
        this.secretScanner = secretScanner;
        this.properties = properties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public TestQualitySummaryView getByValidationId(Long validationId) {
        PatchValidation validation = validationMapper.findById(validationId);
        if (validation == null) {
            throw new BizException(ErrorCode.PATCH_VALIDATION_NOT_FOUND, "沙箱验证不存在：" + validationId);
        }
        TestQualitySummary summary = summaryMapper.findByValidationId(validationId);
        if (summary == null) {
            boolean running = isActive(validation.getStatus());
            return new TestQualitySummaryView(null, validationId, REPORT_NOT_AVAILABLE,
                    running ? "VALIDATION_RUNNING" : "SUMMARY_MISSING",
                    running ? "沙箱验证尚未完成，尚无测试质量结果"
                            : "尚无可用测试质量摘要（验证未生成 Surefire 采集结果或已中断），不作为通过",
                    null, VERDICT_NOT_AVAILABLE, validation.getStatus(),
                    null, null, null, null, null, null, null, false,
                    COVERAGE_NOT_AVAILABLE, null, null,
                    null, null, COMPARE_NOT_COMPARED, null, null, null, null,
                    false, List.of(), null, null);
        }
        List<TestCaseResult> stored = safeList(caseMapper.findBySummaryId(summary.getId()));
        int size = Math.min(stored.size(), MAX_VIEW_CASES);
        List<TestCaseResultView> views = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            views.add(toView(stored.get(i)));
        }
        return toView(summary, stored.size() > size, views);
    }

    /** Recomputes the baseline diff from stored case rows only (no container execution). */
    public TestQualitySummaryView updateBaseline(Long validationId, Long baselineValidationId) {
        PatchValidation validation = validationMapper.findById(validationId);
        if (validation == null) {
            throw new BizException(ErrorCode.PATCH_VALIDATION_NOT_FOUND, "沙箱验证不存在：" + validationId);
        }
        Long checkedBaseline = null;
        if (baselineValidationId != null) {
            if (baselineValidationId < 1) {
                throw new BizException(ErrorCode.INVALID_PARAMETER, "参数 baselineValidationId 必须 >= 1");
            }
            checkedBaseline = validateExplicitBaseline(validation, baselineValidationId);
        }
        final Long explicitBaseline = checkedBaseline;
        TestQualitySummary summary = summaryMapper.findByValidationId(validationId);
        if (summary == null) {
            throw new BizException(ErrorCode.TEST_QUALITY_BASELINE_INVALID,
                    "当前验证测试质量摘要尚未落库（验证未完成或进程中断），暂不能重算基线");
        }
        List<TestCaseResult> stored = safeList(caseMapper.findBySummaryId(summary.getId()));

        transactionTemplate.executeWithoutResult(status -> {
            applyComparison(summary, stored, explicitBaseline);
            summary.setUpdatedAt(LocalDateTime.now());
            summaryMapper.update(summary);
            persistCases(summary, stored);
        });
        return getByValidationId(validationId);
    }

    /** Called by PatchValidationService after the patch_validation terminal state is stored. */
    public void persistAfterValidation(Long validationId, String validationStatus, Integer exitCode,
                                       String surefireFrame) {
        try {
            SummaryDraft draft = buildDraft(validationId, validationStatus, exitCode, surefireFrame);
            transactionTemplate.executeWithoutResult(status -> {
                TestQualitySummary existing = summaryMapper.findByValidationId(validationId);
                TestQualitySummary summary = draft.summary();
                LocalDateTime now = LocalDateTime.now();
                summary.setCreatedAt(existing != null && existing.getCreatedAt() != null
                        ? existing.getCreatedAt() : now);
                summary.setUpdatedAt(now);
                if (existing != null) {
                    summary.setId(existing.getId());
                }
                applyComparison(summary, draft.cases(), null);
                if (existing == null) {
                    summaryMapper.insert(summary);
                } else {
                    summaryMapper.update(summary);
                }
                persistCases(summary, draft.cases());
            });
        } catch (RuntimeException e) {
            // Test quality persistence must never corrupt an already-stored sandbox validation result.
            log.error("Failed to persist test quality for validation {}: {}", validationId, e.getClass().getName());
        }
    }

    private SummaryDraft buildDraft(Long validationId, String validationStatus, Integer exitCode,
                                    String surefireFrame) {
        TestQualitySummary s = new TestQualitySummary();
        s.setPatchValidationId(validationId);
        s.setValidationStatus(validationStatus == null ? "UNKNOWN" : validationStatus);
        s.setCoverageStatus(COVERAGE_NOT_AVAILABLE);
        s.setCasesTruncated(false);

        boolean completedRun = "PASSED".equals(validationStatus) || "TEST_FAILED".equals(validationStatus);
        if (!completedRun) {
            markUnavailable(s, "NOT_EXECUTED",
                    "测试未正常完成（验证状态：" + s.getValidationStatus()
                            + (exitCode != null ? "，退出码 " + exitCode : "") + "），不作测试通过/失败判定");
            return new SummaryDraft(s, List.of());
        }
        if (surefireFrame == null || surefireFrame.isBlank()) {
            markUnavailable(s, "FRAME_INVALID",
                    "测试已执行但沙箱输出缺少 Surefire 回传帧（可能超出输出缓冲上限），不作通过判定");
            return new SummaryDraft(s, List.of());
        }
        SurefireReportParser.ParseResult parsed = SurefireReportParser.parseFrame(surefireFrame);
        if (!parsed.available()) {
            markUnavailable(s, parsed.reasonCode(), parsed.reason());
            return new SummaryDraft(s, List.of());
        }
        List<SurefireReportParser.ParsedCase> parsedCases = parsed.cases();
        if (parsedCases.isEmpty()) {
            markUnavailable(s, "NO_REPORT", "Surefire 报告中没有任何 testcase 用例，不将 0 用例视为通过");
            return new SummaryDraft(s, List.of());
        }

        int passed = 0;
        int failed = 0;
        int error = 0;
        int skipped = 0;
        long durationSum = 0L;
        for (SurefireReportParser.ParsedCase c : parsedCases) {
            switch (c.status()) {
                case SurefireReportParser.PASSED -> passed++;
                case SurefireReportParser.FAILED -> failed++;
                case SurefireReportParser.ERROR -> error++;
                case SurefireReportParser.SKIPPED -> skipped++;
                default -> {
                }
            }
            if (c.durationMs() != null) {
                durationSum += c.durationMs();
            }
        }
        s.setReportStatus(REPORT_AVAILABLE);
        s.setReportFileCount(parsed.reportFileCount());
        s.setTotalCount(parsedCases.size());
        s.setPassedCount(passed);
        s.setFailedCount(failed);
        s.setErrorCount(error);
        s.setSkippedCount(skipped);
        s.setCaseDurationMs(durationSum);
        s.setCasesTruncated(parsedCases.size() > MAX_PERSISTED_CASES);

        String note = parsed.parseNote();
        if (failed + error > 0 || parsed.attributesReportFailure()) {
            s.setTestVerdict(VERDICT_FAILED);
        } else if (!"PASSED".equals(validationStatus)) {
            s.setTestVerdict(VERDICT_FAILED);
            note = appendNote(note, "沙箱测试退出非零（TEST_FAILED）但报告明细未解析出失败/错误用例，保守判未通过");
        } else if (parsed.attributesMismatch()) {
            s.setTestVerdict(VERDICT_FAILED);
            note = appendNote(note, "testsuite 计数属性与 testcase 明细不一致，宁判未通过不作通过判定");
        } else if (passed == 0 && skipped == parsedCases.size()) {
            s.setTestVerdict(VERDICT_ALL_SKIPPED);
        } else {
            s.setTestVerdict(VERDICT_PASSED);
        }
        s.setParseNote(clip(note, 500));

        List<TestCaseResult> entities = new ArrayList<>(Math.min(parsedCases.size(), MAX_PERSISTED_CASES));
        for (int i = 0; i < parsedCases.size() && i < MAX_PERSISTED_CASES; i++) {
            SurefireReportParser.ParsedCase pc = parsedCases.get(i);
            TestCaseResult e = new TestCaseResult();
            e.setPatchValidationId(validationId);
            e.setSuiteName(clip(pc.suiteName(), 500));
            e.setClassname(clip(pc.classname(), 500));
            e.setTestName(clip(pc.testName(), 500));
            e.setCaseKeyHash(PatchReviewSupport.sha256Hex(pc.classname() + "\0" + pc.testName()));
            e.setStatus(pc.status());
            e.setDurationMs(pc.durationMs());
            e.setFailureMessage(clip(sanitize(pc.failureMessage()), 1000));
            e.setFailureDetail(clip(sanitize(pc.failureDetail()), 4000));
            e.setCompareTag(TAG_NONE);
            entities.add(e);
        }
        return new SummaryDraft(s, entities);
    }

    private void markUnavailable(TestQualitySummary s, String reasonCode, String reason) {
        s.setReportStatus(REPORT_NOT_AVAILABLE);
        s.setTestVerdict(VERDICT_NOT_AVAILABLE);
        s.setReasonCode(clip(reasonCode, 40));
        s.setReason(clip(reason, 500));
        s.setParseNote(null);
        s.setTotalCount(null);
        s.setPassedCount(null);
        s.setFailedCount(null);
        s.setErrorCount(null);
        s.setSkippedCount(null);
        s.setCaseDurationMs(null);
        s.setReportFileCount(null);
        s.setCasesTruncated(false);
    }

    private Long validateExplicitBaseline(PatchValidation current, Long baselineValidationId) {
        if (baselineValidationId.equals(current.getId())) {
            throw new BizException(ErrorCode.TEST_QUALITY_BASELINE_INVALID, "基线验证不能是当前验证自身");
        }
        PatchValidation baseline = validationMapper.findById(baselineValidationId);
        if (baseline == null) {
            throw new BizException(ErrorCode.PATCH_VALIDATION_NOT_FOUND, "基线验证不存在：" + baselineValidationId);
        }
        if (isActive(baseline.getStatus())) {
            throw new BizException(ErrorCode.TEST_QUALITY_BASELINE_INVALID,
                    "基线验证尚未到达终态（当前状态 " + baseline.getStatus() + "），不能作为基线");
        }
        Long currentSnapshot = snapshotIdOf(current);
        Long baselineSnapshot = snapshotIdOf(baseline);
        if (currentSnapshot == null || baselineSnapshot == null || !currentSnapshot.equals(baselineSnapshot)) {
            throw new BizException(ErrorCode.TEST_QUALITY_BASELINE_INVALID,
                    "基线验证与当前验证不属于同一快照，无法保证代码与测试基线可比");
        }
        return baselineValidationId;
    }

    private Long resolveAutoBaseline(Long validationId) {
        PatchValidation current = validationMapper.findById(validationId);
        if (current == null) {
            return null;
        }
        PatchSuggestion patch = patchMapper.findById(current.getPatchSuggestionId());
        if (patch == null || patch.getVersion() == null || patch.getInvestigationTaskId() == null) {
            return null;
        }
        List<PatchSuggestion> all = safeList(patchMapper.findByTaskId(patch.getInvestigationTaskId()));
        List<PatchSuggestion> earlier = all.stream()
                .filter(p -> p.getVersion() != null && p.getVersion() < patch.getVersion())
                .sorted((a, b) -> Integer.compare(b.getVersion(), a.getVersion()))
                .toList();
        if (earlier.isEmpty()) {
            return null;
        }
        // Strictly the max lower patch_version only (no fallback to older versions); among its
        // validations take the latest terminal one so a RUNNING retry never masks a terminal baseline.
        PatchSuggestion nearest = earlier.get(0);
        PatchValidation latestTerminal = validationMapper.findLatestTerminalByPatchId(nearest.getId());
        return latestTerminal != null ? latestTerminal.getId() : null;
    }

    private void applyComparison(TestQualitySummary summary, List<TestCaseResult> currentCases,
                                 Long explicitBaselineId) {
        Long baselineId = explicitBaselineId != null ? explicitBaselineId : resolveAutoBaseline(summary.getPatchValidationId());
        summary.setBaselineValidationId(baselineId);
        summary.setCompareStatus(COMPARE_NOT_COMPARED);
        summary.setNewFailureCount(null);
        summary.setFixedFailureCount(null);
        summary.setUnchangedFailureCount(null);
        summary.setCompareNote(null);
        for (TestCaseResult c : currentCases) {
            c.setCompareTag(TAG_NONE);
        }

        if (baselineId == null) {
            summary.setBaselineReportStatus(null);
            summary.setCompareNote("无可用基线验证（自动基线取同调查任务上一补丁版本的最新终态验证），不计为 0 新增失败");
            return;
        }
        TestQualitySummary baselineSummary = summaryMapper.findByValidationId(baselineId);
        summary.setBaselineReportStatus(baselineSummary != null
                ? baselineSummary.getReportStatus() : REPORT_NOT_AVAILABLE);

        String blockReason = null;
        if (!REPORT_AVAILABLE.equals(summary.getReportStatus())) {
            blockReason = "当前验证测试报告不可用（NOT_AVAILABLE），无法做基线差集";
        } else if (baselineSummary == null || !REPORT_AVAILABLE.equals(baselineSummary.getReportStatus())) {
            blockReason = "基线验证测试报告不可用（NOT_AVAILABLE），无法做基线差集";
        } else if (Boolean.TRUE.equals(summary.getCasesTruncated())
                || Boolean.TRUE.equals(baselineSummary.getCasesTruncated())) {
            blockReason = "当前或基线用例明细超出有界落库上限（cases_truncated），不做不完整差集";
        }
        if (blockReason != null) {
            summary.setCompareNote(blockReason);
            return;
        }

        List<TestCaseResult> baselineCases = safeList(caseMapper.findBySummaryId(baselineSummary.getId()));
        Map<String, TestCaseResult> baseByKey = new HashMap<>();
        for (TestCaseResult bc : baselineCases) {
            baseByKey.put(bc.getCaseKeyHash(), bc);
        }
        int newFailures = 0;
        int fixedFailures = 0;
        int unchangedFailures = 0;
        for (TestCaseResult c : currentCases) {
            TestCaseResult base = baseByKey.get(c.getCaseKeyHash());
            boolean baseFail = base != null && isFailure(base.getStatus());
            boolean curFail = isFailure(c.getStatus());
            if (curFail && !baseFail) {
                c.setCompareTag(TAG_NEW_FAILURE);
                newFailures++;
            } else if (curFail) {
                c.setCompareTag(TAG_UNCHANGED_FAILURE);
                unchangedFailures++;
            } else if ("PASSED".equals(c.getStatus()) && baseFail) {
                c.setCompareTag(TAG_FIXED_FAILURE);
                fixedFailures++;
            } else {
                c.setCompareTag(TAG_NONE);
            }
        }
        summary.setCompareStatus(COMPARE_COMPARED);
        summary.setNewFailureCount(newFailures);
        summary.setFixedFailureCount(fixedFailures);
        summary.setUnchangedFailureCount(unchangedFailures);
        summary.setCompareNote(COMPARE_RULE_NOTE);
    }

    private void persistCases(TestQualitySummary summary, List<TestCaseResult> cases) {
        caseMapper.deleteBySummaryId(summary.getId());
        LocalDateTime now = LocalDateTime.now();
        for (int start = 0; start < cases.size(); start += INSERT_CHUNK) {
            List<TestCaseResult> chunk = cases.subList(start, Math.min(cases.size(), start + INSERT_CHUNK));
            for (TestCaseResult c : chunk) {
                c.setSummaryId(summary.getId());
                c.setPatchValidationId(summary.getPatchValidationId());
                c.setCreatedAt(now);
            }
            caseMapper.insertBatch(chunk);
        }
    }

    private Long snapshotIdOf(PatchValidation v) {
        if (v == null || v.getPatchSuggestionId() == null) {
            return null;
        }
        PatchSuggestion p = patchMapper.findById(v.getPatchSuggestionId());
        if (p == null || p.getInvestigationTaskId() == null) {
            return null;
        }
        InvestigationTask t = taskMapper.findById(p.getInvestigationTaskId());
        return t == null ? null : t.getSnapshotId();
    }

    private String sanitize(String raw) {
        if (raw == null) {
            return null;
        }
        String clean = raw.replace("\u0000", "");
        clean = OSC.matcher(clean).replaceAll("");
        clean = ANSI.matcher(clean).replaceAll("");
        clean = clean.replace("\r\n", "\n").replace('\r', '\n');
        return secretScanner.redactText(clean, properties.getSecret().getMaxSnippetChars()).strip();
    }

    private TestQualitySummaryView toView(TestQualitySummary s, boolean caseListTruncated,
                                          List<TestCaseResultView> cases) {
        return new TestQualitySummaryView(s.getId(), s.getPatchValidationId(), s.getReportStatus(),
                s.getReasonCode(), s.getReason(), s.getParseNote(), s.getTestVerdict(), s.getValidationStatus(),
                s.getTotalCount(), s.getPassedCount(), s.getFailedCount(), s.getErrorCount(), s.getSkippedCount(),
                s.getCaseDurationMs(), s.getReportFileCount(), Boolean.TRUE.equals(s.getCasesTruncated()),
                s.getCoverageStatus(), s.getLineCoveragePct(), s.getBranchCoveragePct(),
                s.getBaselineValidationId(), s.getBaselineReportStatus(), s.getCompareStatus(), s.getCompareNote(),
                s.getNewFailureCount(), s.getFixedFailureCount(), s.getUnchangedFailureCount(),
                caseListTruncated, cases, s.getCreatedAt(), s.getUpdatedAt());
    }

    private TestCaseResultView toView(TestCaseResult c) {
        return new TestCaseResultView(c.getId(), c.getSummaryId(), c.getPatchValidationId(), c.getSuiteName(),
                c.getClassname(), c.getTestName(), c.getStatus(), c.getDurationMs(),
                c.getFailureMessage(), c.getFailureDetail(), c.getCompareTag());
    }

    private static boolean isActive(String status) {
        return "PENDING".equals(status) || "RUNNING".equals(status);
    }

    private static boolean isFailure(String status) {
        return "FAILED".equals(status) || "ERROR".equals(status);
    }

    private static <T> List<T> safeList(List<T> list) {
        return list == null ? List.of() : list;
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }

    private static String appendNote(String existing, String extra) {
        if (existing == null || existing.isBlank()) {
            return extra;
        }
        return existing + "；" + extra;
    }

    private record SummaryDraft(TestQualitySummary summary, List<TestCaseResult> cases) {
    }
}
