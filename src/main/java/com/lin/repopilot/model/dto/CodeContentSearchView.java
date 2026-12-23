package com.lin.repopilot.model.dto;

import java.util.List;

/**
 * Result of a case-insensitive literal search over the indexed Java file contents of a snapshot.
 * {@code total} counts collected hits (capped at {@code hitLimit}); when {@code truncated} is true
 * at least one more hit exists beyond the cap, so {@code total} is a lower bound.
 */
public record CodeContentSearchView(
        String keyword,
        Long indexJobId,
        List<CodeContentHit> hits,
        long total,
        int page,
        int size,
        int totalPages,
        int returned,
        boolean truncated,
        int hitLimit,
        int filesScanned,
        int filesSkippedSensitive) {
}
