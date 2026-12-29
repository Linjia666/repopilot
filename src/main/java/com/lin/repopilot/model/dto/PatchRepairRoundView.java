package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record PatchRepairRoundView(
        Long id,
        Long loopId,
        int roundNo,
        String status,
        String failureStage,
        Long sourcePatchSuggestionId,
        int sourcePatchVersion,
        Long sourceValidationId,
        String feedbackSummary,
        PatchRepairFeedback feedback,
        Long generatedPatchSuggestionId,
        Integer generatedPatchVersion,
        String patchModelName,
        String generatedPatchStatus,
        String generatedPatchDiff,
        String generatedPatchErrorCode,
        String generatedPatchErrorMessage,
        Long validationId,
        String validationStatus,
        String validationErrorCode,
        String validationErrorMessage,
        PatchRepairTestQualityView testQuality,
        int llmCallCount,
        String errorCode,
        String errorMessage,
        LocalDateTime createdAt,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {
}
