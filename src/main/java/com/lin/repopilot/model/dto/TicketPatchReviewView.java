package com.lin.repopilot.model.dto;

import java.util.List;

/**
 * Aggregate read view for the G2/G3 card. Flags are computed from the same server-side checks
 * used by the write endpoints; the endpoints always re-validate regardless of these flags.
 */
public record TicketPatchReviewView(
        Long ticketId,
        String ticketStatus,
        Integer lockVersion,
        Long latestInvestigationTaskId,
        PatchCandidateView candidate,
        PatchReviewView latestReview,
        List<PatchReviewView> reviews,
        PatchDeliveryView delivery,
        List<PatchDeliveryView> deliveries,
        boolean canApprove,
        boolean canReject,
        boolean canRework,
        boolean canDeliver,
        String approvalBlockReason,
        String deliveryBlockReason) {
}
