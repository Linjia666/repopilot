package com.lin.repopilot.model.dto;

public record BusinessModuleUpdateRequest(
        String name,
        String summary,
        String description,
        String owner,
        String operator,
        Integer lockVersion) {
}
