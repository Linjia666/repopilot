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
        List<TicketCommentView> comments,
        List<TicketBusinessModuleView> businessModules) {

    /** Backwards-compatible constructor for callers/tests predating business context. */
    public TicketDetailView(Long id, String ticketNo, String title, String description, String priority,
                            String bugType, String status, Long repositoryId, String repositoryFullName,
                            Long snapshotId, String commitSha, String branch, String snapshotCommitSha,
                            String snapshotBranch, String environment, String traceId, String errorFingerprint,
                            String stackLog, String reporter, String assignee, String resolutionCode,
                            String resolutionSummary, java.time.LocalDateTime resolvedAt, String rejectedReason,
                            Integer lockVersion, java.time.LocalDateTime createdAt,
                            java.time.LocalDateTime updatedAt, List<TicketInvestigationView> investigations,
                            TicketInvestigationView latestInvestigation, List<TicketCommentView> comments) {
        this(id, ticketNo, title, description, priority, bugType, status, repositoryId, repositoryFullName,
                snapshotId, commitSha, branch, snapshotCommitSha, snapshotBranch, environment, traceId,
                errorFingerprint, stackLog, reporter, assignee, resolutionCode, resolutionSummary, resolvedAt,
                rejectedReason, lockVersion, createdAt, updatedAt, investigations, latestInvestigation,
                comments, List.of());
    }
}
