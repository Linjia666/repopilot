package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record PatchRepairLoopView(
        Long id,
        Long ticketId,
        Long investigationTaskId,
        Long initialPatchSuggestionId,
        int initialPatchVersion,
        Long initialValidationId,
        String status,
        int maxRounds,
        int roundsUsed,
        Long finalPatchSuggestionId,
        Integer finalPatchVersion,
        Long finalValidationId,
        String errorCode,
        String errorMessage,
        LocalDateTime createdAt,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {
}
