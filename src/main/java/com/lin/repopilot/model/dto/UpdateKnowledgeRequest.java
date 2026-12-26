package com.lin.repopilot.model.dto;

/** Edit request for a DRAFT knowledge entry; editedBy is a local operator label, not authentication. */
public record UpdateKnowledgeRequest(
        String title,
        String rootCause,
        String fixSummary,
        String verificationSummary,
        String editedBy,
        Integer lockVersion) {
}
