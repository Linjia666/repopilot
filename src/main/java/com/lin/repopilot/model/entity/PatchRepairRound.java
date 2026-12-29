package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class PatchRepairRound {
    private Long id;
    private Long loopId;
    private Long ticketId;
    private Long investigationTaskId;
    private Integer roundNo;
    private String status;
    private String failureStage;
    private Long sourcePatchSuggestionId;
    private Integer sourcePatchVersion;
    private Long sourceValidationId;
    private String feedbackSummary;
    private String feedbackJson;
    private Long generatedPatchSuggestionId;
    private Integer generatedPatchVersion;
    private String patchModelName;
    private Long validationId;
    private String validationStatus;
    private String validationErrorCode;
    private String validationErrorMessage;
    private Long testQualitySummaryId;
    private Integer llmCallCount;
    private String errorCode;
    private String errorMessage;
    private LocalDateTime createdAt;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
}
