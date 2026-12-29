package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

/** A sanitized runtime log line accepted from a registered business service. */
@Data
public class RuntimeLogEntry {
    private Long id;
    private String logId;
    private String serviceName;
    private String traceId;
    private String level;
    private String eventName;
    private String message;
    private LocalDateTime occurredAt;
    private LocalDateTime receivedAt;
    private String source;
    private String payloadHash;
    private Boolean redactionApplied;
    private LocalDateTime retentionUntil;
}
