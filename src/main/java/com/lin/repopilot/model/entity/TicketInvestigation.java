package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class TicketInvestigation {
    private Long id;
    private Long ticketId;
    private Long investigationTaskId;
    private String relationType;
    private String createdBy;
    private LocalDateTime createdAt;
}
