package com.lin.repopilot.model.dto;

/** One source object referenced by a knowledge entry (task/patch/validation/review/delivery/...). */
public record KnowledgeRefView(
        Long id,
        String refType,
        Long refId,
        String refLabel,
        Integer sortOrder) {
}
