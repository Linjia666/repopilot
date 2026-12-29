package com.lin.repopilot.model.dto;

public record RuntimeLogView(
        String logId,
        String serviceName,
        String traceId,
        String level,
        String eventName,
        String message,
        String occurredAt,
        String receivedAt,
        String source,
        boolean redactionApplied,
        String queriedAt) {
}
