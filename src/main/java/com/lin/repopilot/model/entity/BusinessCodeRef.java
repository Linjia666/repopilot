package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class BusinessCodeRef {
    private Long id;
    private Long moduleId;
    private String filePath;
    private String qualifiedName;
    private String refKey;
    private String validationStatus;
    private Long validatedSnapshotId;
    private Long validatedIndexJobId;
    private LocalDateTime validatedAt;
    private String createdBy;
    private String updatedBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
