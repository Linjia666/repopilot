package com.lin.repopilot.model.dto;

import java.util.Map;

/**
 * Business exception/anomaly event reported by a service. All text fields are untrusted and are
 * cleaned and secret-masked before persistence. eventId is the client-generated idempotency key.
 */
public record IngestEventRequest(
        String eventId,
        String serviceName,
        String severity,
        String eventType,
        String errorType,
        String anomalyCode,
        String traceId,
        String environment,
        String occurredAt,
        String title,
        String message,
        String stack,
        Map<String, Object> businessContext) {
}
