package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record TicketAuditView(
        Long id,
        Long ticketId,
        String entityType,
        Long entityId,
        String action,
        String fromState,
        String toState,
        String actorType,
        String actor,
        String detailJson,
        LocalDateTime createdAt) {
}
