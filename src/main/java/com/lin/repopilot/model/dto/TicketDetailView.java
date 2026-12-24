package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;
import java.util.List;

public record TicketDetailView(
        Long id,
        String ticketNo,
        String title,
        String description,
        String priority,
        String bugType,
        String status,
        Long repositoryId,
        String repositoryFullName,
        Long snapshotId,
        String commitSha,
        String branch,
        String snapshotCommitSha,
        String snapshotBranch,
        String environment,
        String traceId,
        String errorFingerprint,
        String stackLog,
        String reporter,
        String assignee,
        String resolutionCode,
        String resolutionSummary,
        LocalDateTime resolvedAt,
        String rejectedReason,
        Integer lockVersion,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        List<TicketInvestigationView> investigations,
        TicketInvestigationView latestInvestigation,
        List<TicketCommentView> comments) {
}
