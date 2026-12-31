package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

/**
 * G4 pull request record created after G3 delivery. Only ticket_id has a foreign key (CASCADE):
 * the PR is bound to the exact delivery/review/patch/validation/diff hash at creation time and
 * the ticket itself stays in its terminal RESOLVED state.
 */
@Data
public class TicketPullRequest {
    private Long id;
    private Long ticketId;
    private Long deliveryId;
    private Long reviewId;
    private Long patchSuggestionId;
    private Integer patchVersion;
    private Long patchValidationId;
    private String diffHash;
    private Long repositoryId;
    private String baseBranch;
    private String baseCommitSha;
    private String branchName;
    private String commitSha;
    private Integer prNumber;
    private String prUrl;
    private String prState;
    private String ciStatus;
    private String ciSummary;
    private LocalDateTime ciCheckedAt;
    private String createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
