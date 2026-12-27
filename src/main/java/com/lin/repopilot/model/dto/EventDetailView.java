package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record EventDetailView(
        Long id,
        String eventId,
        String payloadHash,
        String serviceName,
        String severity,
        String eventType,
        String errorType,
        String anomalyCode,
        String errorFingerprint,
        String fingerprintSource,
        String mergeKey,
        String traceId,
        String environment,
        LocalDateTime occurredAt,
        String title,
        String description,
        String stackLog,
        String businessContextJson,
        boolean redactionApplied,
        String status,
        String decisionReason,
        Long primaryEventId,
        Long ticketId,
        int mergeCount,
        int retryCount,
        String lastErrorCode,
        String lastErrorMessage,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
