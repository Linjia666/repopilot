package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class TicketComment {
    private Long id;
    private Long ticketId;
    private String author;
    private String commentType;
    private String content;
    private LocalDateTime createdAt;
}
