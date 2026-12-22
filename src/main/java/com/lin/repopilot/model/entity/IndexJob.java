package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class IndexJob {
    private Long id;
    private Long snapshotId;
    private String status;
    private Integer totalFiles;
    private Integer processedFiles;
    private Integer parsed;
    private Integer parseFailed;
    private Integer skipped;
    private Integer skippedSensitive;
    private Integer symbolCount;
    private Integer callEdgeCount;
    private Integer resolved;
    private Integer unresolved;
    private Long durationMs;
    private String errorCode;
    private String errorMessage;
    private LocalDateTime createdAt;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
}
