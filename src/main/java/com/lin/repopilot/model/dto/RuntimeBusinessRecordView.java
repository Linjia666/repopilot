package com.lin.repopilot.model.dto;

public record RuntimeBusinessRecordView(
        Long id,
        String serviceName,
        String recordType,
        String recordKey,
        String traceId,
        String occurredAt,
        String capturedAt,
        String dataJson,
        boolean redactionApplied,
        String queriedAt) {
}
