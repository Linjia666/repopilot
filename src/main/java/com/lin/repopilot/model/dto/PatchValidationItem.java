package com.lin.repopilot.model.dto;

/**
 * Deterministic validation result for one submitted edit. {@code status} is ACCEPTED or REJECTED;
 * {@code reason} is null for accepted edits and a human readable reason otherwise.
 */
public record PatchValidationItem(
        int index,
        String file,
        String status,
        String reason,
        Integer matchStartLine,
        Integer matchEndLine) {
}
