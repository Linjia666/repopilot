package com.lin.repopilot.model.dto;

/**
 * Ticket update payload (OPEN only). {@code lockVersion} is optional for backward compatibility:
 * when present it is used as the expected optimistic-lock version, so a stale form gets 409
 * TICKET_CONFLICT instead of silently overwriting a newer edit.
 */
public record UpdateTicketRequest(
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
        String assignee,
        String operator,
        Integer lockVersion) {
}
