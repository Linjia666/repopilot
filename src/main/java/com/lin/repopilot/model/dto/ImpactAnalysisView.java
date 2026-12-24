package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;
import java.util.List;

public record ImpactAnalysisView(
        Long id,
        Long ticketId,
        Long repositoryId,
        Long baseSnapshotId,
        String baseSnapshotCommitSha,
        Long baseIndexJobId,
        String generatedBy,
        String inferenceStatus,
        String modelName,
        String inferenceErrorCode,
        String inferenceErrorMessage,
        String inferenceNote,
        LocalDateTime inferenceGeneratedAt,
        long staticCount,
        long inferenceCount,
        long confirmedCount,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        List<ImpactItemView> items) {
}
