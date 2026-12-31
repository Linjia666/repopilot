package com.lin.repopilot.model.dto;

/** Publish request for a DRAFT knowledge entry; operator is overwritten with the authenticated principal. */
public record PublishKnowledgeRequest(
        String operator,
        Integer lockVersion) {
}
