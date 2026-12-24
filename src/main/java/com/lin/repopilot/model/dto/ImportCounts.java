package com.lin.repopilot.model.dto;

public record ImportCounts(int created, int updated, int unchanged) {

    public static ImportCounts zero() {
        return new ImportCounts(0, 0, 0);
    }
}
