package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class InvestigationStep {
    private Long id;
    private Long taskId;
    private Integer seq;
    private String stepType;
    private String toolName;
    private String toolArgs;
    private String resultSummary;
    private String resultStatus;
    private String evidenceRefs;
    private Long durationMs;
    private LocalDateTime createdAt;
}
