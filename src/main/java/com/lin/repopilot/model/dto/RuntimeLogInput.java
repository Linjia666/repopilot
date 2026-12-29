package com.lin.repopilot.model.dto;

public record RuntimeLogInput(
        String logId,
        String traceId,
        String level,
        String eventName,
        String message,
        String occurredAt) {
}
