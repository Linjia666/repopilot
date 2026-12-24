package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

/**
 * Read view of one sandbox validation attempt for a READY patch suggestion. {@code logText} is
 * already truncated and sanitized (secrets masked, host paths removed) before it is persisted.
 */
public record SandboxValidationView(
        Long id,
        Long patchSuggestionId,
        int patchVersion,
        String status,
        String errorCode,
        String errorMessage,
        String logText,
        Integer exitCode,
        String image,
        Long durationMs,
        LocalDateTime createdAt,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {
}
