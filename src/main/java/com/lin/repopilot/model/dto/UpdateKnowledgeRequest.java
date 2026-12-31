package com.lin.repopilot.model.dto;

/** Edit request for a DRAFT knowledge entry; editedBy is overwritten with the authenticated principal. */
public record UpdateKnowledgeRequest(
        String title,
        String rootCause,
        String fixSummary,
        String verificationSummary,
        String editedBy,
        Integer lockVersion) {
}
