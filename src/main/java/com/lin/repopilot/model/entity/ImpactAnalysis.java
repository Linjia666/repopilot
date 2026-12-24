package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class ImpactAnalysis {
    private Long id;
    private Long ticketId;
    private Long repositoryId;
    private Long baseSnapshotId;
    private Long baseIndexJobId;
    private String generatedBy;
    private String inferenceStatus;
    private String modelName;
    private String inferenceErrorCode;
    private String inferenceErrorMessage;
    private String inferenceNote;
    private LocalDateTime inferenceGeneratedAt;
    private Integer staticCount;
    private Integer inferenceCount;
    private Integer confirmedCount;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
