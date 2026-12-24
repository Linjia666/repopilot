package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record LinkedTicketView(
        Long ticketId,
        String ticketNo,
        String title,
        String status,
        String priority,
        String bugType,
        Long repositoryId,
        LocalDateTime deletedAt,
        String linkedBy,
        LocalDateTime linkedAt) {
}
