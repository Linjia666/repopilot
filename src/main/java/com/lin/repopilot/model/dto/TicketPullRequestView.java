package com.lin.repopilot.model.dto;

import java.util.List;

/**
 * Aggregate read view for the G4 pull request panel. Flags are computed with the same server-side
 * checks used by the write endpoints; the endpoints always re-validate regardless of these flags.
 */
public record TicketPullRequestView(
        Long ticketId,
        String ticketStatus,
        Integer lockVersion,
        boolean tokenConfigured,
        boolean repositoryAllowed,
        String repositoryFullName,
        String baseBranch,
        String baseCommitSha,
        Long deliveryId,
        Long reviewId,
        Long patchSuggestionId,
        Integer patchVersion,
        Long patchValidationId,
        String validationStatus,
        String diffHash,
        String branchNameCandidate,
        PullRequestView pullRequest,
        boolean eligible,
        List<String> blockReasons,
        boolean canCreate,
        String createBlockReason) {
}
