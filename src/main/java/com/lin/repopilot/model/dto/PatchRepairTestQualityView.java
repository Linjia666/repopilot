package com.lin.repopilot.model.dto;

/** Bounded test-quality summary attached to a repair round (never computed by an LLM). */
public record PatchRepairTestQualityView(
        Long summaryId,
        String reportStatus,
        String reasonCode,
        String reason,
        String testVerdict,
        Integer totalCount,
        Integer passedCount,
        Integer failedCount,
        Integer errorCount,
        Integer skippedCount,
        Long caseDurationMs,
        Long baselineValidationId,
        String baselineReportStatus,
        String compareStatus,
        String compareNote,
        Integer newFailureCount,
        Integer fixedFailureCount,
        Integer unchangedFailureCount) {
}
