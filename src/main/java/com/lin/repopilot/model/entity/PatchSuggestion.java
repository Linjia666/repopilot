package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class PatchSuggestion {
    private Long id;
    private Long investigationTaskId;
    private Integer version;
    private String status;
    private String modelName;
    private String diffText;
    private String editsJson;
    private String validationJson;
    private String errorCode;
    private String errorMessage;
    private Long durationMs;
    private LocalDateTime createdAt;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
}
