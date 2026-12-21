package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record SnapshotView(
        Long id,
        Long repositoryId,
        String commitSha,
        String branch,
        Integer fileCount,
        Long totalBytes,
        LocalDateTime createdAt) {
}
