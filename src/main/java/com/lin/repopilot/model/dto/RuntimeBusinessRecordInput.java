package com.lin.repopilot.model.dto;

import java.util.Map;

public record RuntimeBusinessRecordInput(
        String recordType,
        String recordKey,
        String traceId,
        String occurredAt,
        Map<String, Object> data) {
}
