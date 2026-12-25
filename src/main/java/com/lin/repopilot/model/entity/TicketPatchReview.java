package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class TicketPatchReview {
    private Long id;
    private Long ticketId;
    private Long investigationTaskId;
    private Long patchSuggestionId;
    private Integer patchVersion;
    private Long patchValidationId;
    private String diffHash;
    private String decision;
    private String reviewer;
    private String reason;
    private LocalDateTime createdAt;
}
