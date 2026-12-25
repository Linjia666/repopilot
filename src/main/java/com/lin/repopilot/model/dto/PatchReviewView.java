package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record PatchReviewView(
        Long id,
        Long ticketId,
        Long investigationTaskId,
        Long patchSuggestionId,
        int patchVersion,
        Long patchValidationId,
        String diffHash,
        String decision,
        String reviewer,
        String reason,
        LocalDateTime createdAt) {
}
