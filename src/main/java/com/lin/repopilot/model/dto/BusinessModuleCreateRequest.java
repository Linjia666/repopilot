package com.lin.repopilot.model.dto;

public record BusinessModuleCreateRequest(
        String name,
        String summary,
        String description,
        String owner,
        String operator) {
}
