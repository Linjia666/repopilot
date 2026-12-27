package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record EventSummaryView(
        Long id,
        String eventId,
        String serviceName,
        String severity,
        String eventType,
        String errorType,
        String errorFingerprint,
        String traceId,
        String status,
        String decisionReason,
        int mergeCount,
        Long primaryEventId,
        Long ticketId,
        boolean redactionApplied,
        LocalDateTime createdAt) {
}
