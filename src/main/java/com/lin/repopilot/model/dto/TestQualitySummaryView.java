package com.lin.repopilot.model.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Read view of test quality for one sandbox validation. Counts are null (never zero-filled) whenever
 * {@code reportStatus} is {@code NOT_AVAILABLE}; LLM never participates in any field here.
 */
public record TestQualitySummaryView(
        Long id,
        Long patchValidationId,
        String reportStatus,
        String reasonCode,
        String reason,
        String parseNote,
        String testVerdict,
        String validationStatus,
        Integer totalCount,
        Integer passedCount,
        Integer failedCount,
        Integer errorCount,
        Integer skippedCount,
        Long caseDurationMs,
        Integer reportFileCount,
        boolean casesTruncated,
        String coverageStatus,
        BigDecimal lineCoveragePct,
        BigDecimal branchCoveragePct,
        Long baselineValidationId,
        String baselineReportStatus,
        String compareStatus,
        String compareNote,
        Integer newFailureCount,
        Integer fixedFailureCount,
        Integer unchangedFailureCount,
        boolean caseListTruncated,
        List<TestCaseResultView> cases,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
