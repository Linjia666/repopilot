package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class PatchRepairLoop {
    private Long id;
    private Long ticketId;
    private Long investigationTaskId;
    private Long initialPatchSuggestionId;
    private Integer initialPatchVersion;
    private Long initialValidationId;
    private String status;
    private Integer maxRounds;
    private Integer roundsUsed;
    private Long finalPatchSuggestionId;
    private Integer finalPatchVersion;
    private Long finalValidationId;
    private String errorCode;
    private String errorMessage;
    private LocalDateTime createdAt;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
}
