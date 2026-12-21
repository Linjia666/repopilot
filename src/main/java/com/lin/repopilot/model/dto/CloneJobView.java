package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record CloneJobView(
        Long id,
        Long repositoryId,
        Long snapshotId,
        String status,
        String errorCode,
        String errorMessage,
        LocalDateTime createdAt,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {
}
