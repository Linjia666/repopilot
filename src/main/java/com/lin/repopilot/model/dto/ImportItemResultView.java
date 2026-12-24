package com.lin.repopilot.model.dto;

import java.util.List;

public record ImportItemResultView(
        int index,
        String name,
        String status,
        Long moduleId,
        ImportCounts assets,
        ImportCounts codeRefs,
        List<String> errors) {
}
