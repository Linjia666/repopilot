package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record PatchSuggestionSummaryView(
        Long id,
        Long taskId,
        int version,
        String status,
        String modelName,
        Long durationMs,
        String errorCode,
        String errorMessage,
        LocalDateTime createdAt,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {
}
