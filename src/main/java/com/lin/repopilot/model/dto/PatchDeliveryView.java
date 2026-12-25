package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record PatchDeliveryView(
        Long id,
        Long ticketId,
        Long reviewId,
        Long patchSuggestionId,
        int patchVersion,
        Long patchValidationId,
        String diffHash,
        String filename,
        long diffBytes,
        String deliveredBy,
        LocalDateTime deliveredAt) {
}
