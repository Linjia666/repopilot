package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class InvestigationTask {
    private Long id;
    private Long snapshotId;
    private Long indexJobId;
    private String question;
    private String status;
    private String modelName;
    private Integer maxSteps;
    private Integer maxDurationSeconds;
    private Integer stepCount;
    private Integer llmRounds;
    private Integer toolCallCount;
    private Integer duplicateCallCount;
    private Long durationMs;
    private String errorCode;
    private String errorMessage;
    private String reportJson;
    private LocalDateTime createdAt;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
}
