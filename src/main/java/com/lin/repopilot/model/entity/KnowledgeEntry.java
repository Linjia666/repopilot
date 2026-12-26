package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;

/**
 * A knowledge entry distilled from a RESOLVED ticket. Knowledge is reference material for humans
 * only: it is never accepted as investigation evidence and never injected into any investigation
 * prompt. Status is strictly two-state: DRAFT -> PUBLISHED.
 */
@Data
public class KnowledgeEntry {
    private Long id;
    private Long sourceTicketId;
    private Long sourceTaskId;
    private Long repositoryId;
    private String errorFingerprint;
    private String title;
    private String rootCause;
    private String fixSummary;
    private String verificationSummary;
    private String status;
    private Boolean redactionApplied;
    private String editedBy;
    private String publishedBy;
    private LocalDateTime publishedAt;
    private Integer lockVersion;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
