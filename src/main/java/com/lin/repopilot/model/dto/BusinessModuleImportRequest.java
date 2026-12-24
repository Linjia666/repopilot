package com.lin.repopilot.model.dto;

import java.util.List;

public record BusinessModuleImportRequest(
        String operator,
        List<ImportModuleItem> modules) {
}
