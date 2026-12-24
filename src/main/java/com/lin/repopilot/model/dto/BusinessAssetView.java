package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record BusinessAssetView(
        Long id,
        Long moduleId,
        String assetType,
        String name,
        String identifier,
        String detail,
        String url,
        String createdBy,
        String updatedBy,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
