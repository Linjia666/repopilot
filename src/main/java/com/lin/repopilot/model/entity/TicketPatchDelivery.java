package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class TicketPatchDelivery {
    private Long id;
    private Long ticketId;
    private Long reviewId;
    private Long patchSuggestionId;
    private Integer patchVersion;
    private Long patchValidationId;
    private String diffHash;
    private String filename;
    private Long diffBytes;
    private String deliveredBy;
    private LocalDateTime deliveredAt;
}
