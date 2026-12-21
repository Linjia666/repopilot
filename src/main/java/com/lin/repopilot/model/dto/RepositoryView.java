package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record RepositoryView(
        Long id,
        String owner,
        String name,
        String fullName,
        String htmlUrl,
        String defaultBranch,
        Long sizeKb,
        String latestJobStatus,
        Long latestJobId,
        Integer snapshotCount,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
