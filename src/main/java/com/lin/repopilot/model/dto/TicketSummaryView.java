package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record TicketSummaryView(
        Long id,
        String ticketNo,
        String title,
        String priority,
        String bugType,
        String status,
        Long repositoryId,
        String repositoryFullName,
        Long snapshotId,
        String commitSha,
        String traceId,
        String reporter,
        String assignee,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
