package com.lin.repopilot.model.dto;

/** Minimal symbol row resolved against the baseline index job. */
public record ImpactSymbol(
        Long id,
        Long fileId,
        String filePath,
        String kind,
        String name,
        String qualifiedName,
        Integer startLine,
        Integer endLine) {
}
