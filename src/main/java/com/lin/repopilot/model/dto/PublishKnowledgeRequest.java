package com.lin.repopilot.model.dto;

/** Publish request for a DRAFT knowledge entry; operator is a local label, not authentication. */
public record PublishKnowledgeRequest(
        String operator,
        Integer lockVersion) {
}
