package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class PatchValidation {
    private Long id;
    private Long patchSuggestionId;
    private String status;
    private String errorCode;
    private String errorMessage;
    private String logText;
    private Integer exitCode;
    private String image;
    private Long durationMs;
    private LocalDateTime createdAt;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
}
