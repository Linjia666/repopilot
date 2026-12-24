package com.lin.repopilot.model.dto;

import java.util.List;

public record BusinessModuleImportReportView(
        Long repositoryId,
        int total,
        int created,
        int updated,
        int unchanged,
        int failed,
        List<ImportItemResultView> items) {
}
