package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Read view of a patch suggestion. {@code diff} is only populated for READY rows; {@code edits}
 * and {@code validation} come from the persisted JSON columns (null/empty when unavailable).
 */
public record PatchSuggestionView(
        Long id,
        Long taskId,
        int version,
        String status,
        String modelName,
        String diff,
        List<PatchEditItem> edits,
        PatchValidationView validation,
        String errorCode,
        String errorMessage,
        Long durationMs,
        LocalDateTime createdAt,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {
}
