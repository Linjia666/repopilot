package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

/**
 * Latest patch candidate for the ticket's latest linked investigation task. The patch and
 * validation are resolved server-side; the client never supplies patch/validation ids.
 */
public record PatchCandidateView(
        Long investigationTaskId,
        Long patchSuggestionId,
        int patchVersion,
        String patchStatus,
        String modelName,
        String diff,
        String diffHash,
        Long patchValidationId,
        String validationStatus,
        String validationErrorCode,
        String validationErrorMessage,
        Long validationDurationMs,
        LocalDateTime validationFinishedAt) {
}
