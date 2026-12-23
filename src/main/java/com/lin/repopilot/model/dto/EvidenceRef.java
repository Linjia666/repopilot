package com.lin.repopilot.model.dto;

public record EvidenceRef(
        String file,
        Integer startLine,
        Integer endLine,
        String resolutionStatus,
        String calleeName) {
}
