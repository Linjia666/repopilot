package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record BusinessCodeRefView(
        Long id,
        Long moduleId,
        String filePath,
        String qualifiedName,
        String validationStatus,
        Long validatedSnapshotId,
        Long validatedIndexJobId,
        LocalDateTime validatedAt,
        boolean stale,
        String createdBy,
        String updatedBy,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
