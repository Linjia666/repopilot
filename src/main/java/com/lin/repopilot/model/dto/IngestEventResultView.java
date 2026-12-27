package com.lin.repopilot.model.dto;

public record IngestEventResultView(
        Long id,
        String eventId,
        String status,
        boolean duplicated,
        Long ticketId,
        String ticketNo,
        Long primaryEventId,
        int mergeCount,
        String errorFingerprint,
        String decisionReason,
        boolean redactionApplied) {
}
