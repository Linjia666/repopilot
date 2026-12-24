package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class BugTicket {
    private Long id;
    private String ticketNo;
    private String title;
    private String description;
    private String priority;
    private String bugType;
    private String status;
    private Long repositoryId;
    private Long snapshotId;
    private String commitSha;
    private String branch;
    private String environment;
    private String traceId;
    private String errorFingerprint;
    private String stackLog;
    private String reporter;
    private String assignee;
    private String resolutionCode;
    private String resolutionSummary;
    private LocalDateTime resolvedAt;
    private String rejectedReason;
    private Integer lockVersion;
    private LocalDateTime deletedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
