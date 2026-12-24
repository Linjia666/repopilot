package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class TicketBusinessModule {
    private Long id;
    private Long ticketId;
    private Long moduleId;
    private String createdBy;
    private LocalDateTime createdAt;
}
