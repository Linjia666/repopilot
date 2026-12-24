package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record TicketCommentView(
        Long id,
        Long ticketId,
        String author,
        String commentType,
        String content,
        LocalDateTime createdAt) {
}
