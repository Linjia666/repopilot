package com.lin.repopilot.model.dto;

public record RuntimeEvidenceCitationView(
        Long id,
        Long taskId,
        String citationType,
        String sourceId,
        String traceId,
        String recordKey,
        String note,
        String queriedAt,
        String verifiedAt,
        String status,
        String rejectReason) {
}
