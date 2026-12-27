package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

/**
 * A business exception/anomaly event accepted by the Phase 13 ingestion center. Events are
 * append-only: deduplication uses the unique event_id, storm suppression uses merge_key +
 * created_at, and ticket_id is a plain BIGINT (no FK to bug_ticket) so deleting a ticket never
 * destroys the ingest audit trail.
 */
@Data
public class EventIngest {
    private Long id;
    private String eventId;
    private String payloadHash;
    private String serviceName;
    private String severity;
    private String eventType;
    private String errorType;
    private String anomalyCode;
    private String errorFingerprint;
    private String fingerprintSource;
    private String mergeKey;
    private String traceId;
    private String environment;
    private LocalDateTime occurredAt;
    private String title;
    private String description;
    private String stackLog;
    private String businessContextJson;
    private Boolean redactionApplied;
    private String status;
    private String decisionReason;
    private Long primaryEventId;
    private Long ticketId;
    private Integer mergeCount;
    private Integer retryCount;
    private String lastErrorCode;
    private String lastErrorMessage;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
