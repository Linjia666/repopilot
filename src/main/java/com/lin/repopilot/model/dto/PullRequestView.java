package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record PullRequestView(
        Long id,
        Long ticketId,
        Long deliveryId,
        Long reviewId,
        Long patchSuggestionId,
        Integer patchVersion,
        Long patchValidationId,
        String diffHash,
        Long repositoryId,
        String repositoryFullName,
        String baseBranch,
        String baseCommitSha,
        String branchName,
        String commitSha,
        Integer prNumber,
        String prUrl,
        String prState,
        String ciStatus,
        String ciSummary,
        LocalDateTime ciCheckedAt,
        String createdBy,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
