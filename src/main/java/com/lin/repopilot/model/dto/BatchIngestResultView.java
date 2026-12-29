package com.lin.repopilot.model.dto;

import java.util.List;

public record BatchIngestResultView(
        int accepted,
        int duplicates,
        int rejected,
        int redacted,
        List<String> errors) {
}
