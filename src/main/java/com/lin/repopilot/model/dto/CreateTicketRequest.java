package com.lin.repopilot.model.dto;

public record CreateTicketRequest(
        Long repositoryId,
        Long snapshotId,
        String commitSha,
        String title,
        String description,
        String priority,
        String bugType,
        String stackLog,
        String traceId,
        String environment,
        String reporter,
        String assignee) {
}
