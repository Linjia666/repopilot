package com.lin.repopilot.model.dto;

public record BusinessCodeRefRequest(
        String filePath,
        String qualifiedName,
        String operator) {
}
