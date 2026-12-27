package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record EventServiceMappingView(
        Long id,
        String serviceName,
        Long repositoryId,
        String repositoryFullName,
        Long snapshotId,
        String snapshotCommitSha,
        boolean enabled,
        String createdBy,
        String updatedBy,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
