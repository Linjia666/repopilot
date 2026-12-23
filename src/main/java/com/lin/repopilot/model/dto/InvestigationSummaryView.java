package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record InvestigationSummaryView(
        Long id,
        Long snapshotId,
        Long indexJobId,
        String question,
        String status,
        String modelName,
        int stepCount,
        int llmRounds,
        int toolCallCount,
        int duplicateCallCount,
        Long durationMs,
        String errorCode,
        String errorMessage,
        LocalDateTime createdAt,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {
}
