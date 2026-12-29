package com.lin.repopilot.model.dto;

import java.util.List;

/**
 * Structured failure feedback handed to the next patch-generation round. Every text field is
 * sanitized (secret values masked) and bounded before being persisted or injected into a prompt.
 */
public record PatchRepairFeedback(
        int round,
        int sourcePatchVersion,
        Long sourceValidationId,
        String sandboxStatus,
        String errorCode,
        String errorMessage,
        List<CompileErrorItem> compileErrors,
        List<FailedTestItem> failedTests,
        BaselineCompare baselineCompare,
        List<String> editRejections,
        String logExcerpt) {

    public record CompileErrorItem(String file, Integer line, String message) {
    }

    public record FailedTestItem(String classname, String testName, String status, String message) {
    }

    public record BaselineCompare(Long baselineValidationId,
                                  String baselineReportStatus,
                                  String compareStatus,
                                  Integer newFailureCount,
                                  Integer fixedFailureCount,
                                  Integer unchangedFailureCount,
                                  String compareNote) {
    }
}
