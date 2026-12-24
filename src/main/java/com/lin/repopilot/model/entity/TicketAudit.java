package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class TicketAudit {
    private Long id;
    private Long ticketId;
    private String entityType;
    private Long entityId;
    private String action;
    private String fromState;
    private String toState;
    private String actorType;
    private String actor;
    private String detailJson;
    private LocalDateTime createdAt;
}
