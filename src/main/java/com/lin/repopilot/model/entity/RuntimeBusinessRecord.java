package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

/** A sanitized read-only snapshot of a whitelisted business record. */
@Data
public class RuntimeBusinessRecord {
    private Long id;
    private String serviceName;
    private String recordType;
    private String recordKey;
    private String traceId;
    private LocalDateTime occurredAt;
    private LocalDateTime capturedAt;
    private String dataJson;
    private Boolean redactionApplied;
    private String payloadHash;
    private LocalDateTime retentionUntil;
}
