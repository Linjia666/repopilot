package com.lin.repopilot.model.dto;

import java.util.List;

public record PatchValidationView(
        int submitted,
        int accepted,
        int rejected,
        List<String> filesChanged,
        List<PatchValidationItem> items) {
}
