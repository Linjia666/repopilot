package com.lin.repopilot.model.dto;

public record TestCaseResultView(
        Long id,
        Long summaryId,
        Long patchValidationId,
        String suiteName,
        String classname,
        String testName,
        String status,
        Long durationMs,
        String failureMessage,
        String failureDetail,
        String compareTag) {
}
