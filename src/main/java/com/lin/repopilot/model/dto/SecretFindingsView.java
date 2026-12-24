package com.lin.repopilot.model.dto;

import java.util.List;

/**
 * Secret scan result for a snapshot's latest successful index. When {@code scanned} is false the
 * current index version has no scan summary (legacy index built before content scanning existed)
 * and the snapshot must be re-indexed.
 */
public record SecretFindingsView(
        Long snapshotId,
        Long indexJobId,
        boolean scanned,
        int filesScanned,
        int filesSkippedSensitive,
        int findingCount,
        boolean truncated,
        List<SecretFindingView> findings) {
}
