package com.lin.repopilot.model.dto;

import java.util.List;

/**
 * Read view of the Phase 15 automatic repair trajectory for one ticket. The loop and every round
 * are read from dedicated tables; ticket status, lock_version and G2/G3 state are never modified.
 */
public record PatchRepairTrajectoryView(
        Long ticketId,
        String ticketStatus,
        Integer lockVersion,
        Long latestInvestigationTaskId,
        Long latestPatchSuggestionId,
        Integer latestPatchVersion,
        String latestPatchStatus,
        String latestPatchModelName,
        Long latestValidationId,
        String latestValidationStatus,
        boolean canStart,
        String startBlockReason,
        int maxRounds,
        PatchRepairLoopView loop,
        List<PatchRepairRoundView> rounds) {
}
