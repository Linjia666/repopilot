package com.lin.repopilot.model.dto;

public record BusinessAssetRequest(
        String assetType,
        String name,
        String identifier,
        String detail,
        String url,
        String operator) {
}
