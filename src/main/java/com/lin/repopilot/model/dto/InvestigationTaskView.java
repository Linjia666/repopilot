package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record InvestigationTaskView(
        Long id,
        Long snapshotId,
        Long indexJobId,
        String question,
        String status,
        String modelName,
        int maxSteps,
        int maxDurationSeconds,
        int stepCount,
        int llmRounds,
        int toolCallCount,
        int duplicateCallCount,
        Long durationMs,
        String errorCode,
        String errorMessage,
        LocalDateTime createdAt,
        LocalDateTime startedAt,
        LocalDateTime finishedAt,
        InvestigationReport report) {
}
