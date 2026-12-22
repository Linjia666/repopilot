package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record IndexJobView(
        Long id,
        Long snapshotId,
        Long latestSuccessJobId,
        String status,
        int totalFiles,
        int processedFiles,
        int parsed,
        int parseFailed,
        int skipped,
        int skippedSensitive,
        int symbolCount,
        int callEdgeCount,
        int resolved,
        int unresolved,
        Double parseSuccessRate,
        Double callResolutionRate,
        Long durationMs,
        String errorCode,
        String errorMessage,
        LocalDateTime createdAt,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {
}
