package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

/** A runtime evidence citation submitted by an investigation report and validated in code. */
@Data
public class RuntimeEvidenceCitation {
    private Long id;
    private Long taskId;
    private String citationType;
    private String sourceId;
    private String traceId;
    private String recordKey;
    private String note;
    private LocalDateTime queriedAt;
    private LocalDateTime verifiedAt;
    private String status;
    private String rejectReason;
    private LocalDateTime createdAt;
}
