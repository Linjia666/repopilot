package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record TicketInvestigationView(
        Long id,
        Long ticketId,
        Long investigationTaskId,
        String relationType,
        String createdBy,
        LocalDateTime createdAt,
        String taskStatus,
        String question,
        String errorCode,
        String errorMessage,
        Integer stepCount,
        Long durationMs,
        LocalDateTime taskCreatedAt,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {
}
