package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record TicketBusinessModuleView(
        Long moduleId,
        String moduleName,
        String summary,
        String owner,
        Long repositoryId,
        long assetCount,
        long codeRefCount,
        long foundCount,
        long notFoundCount,
        long noIndexCount,
        long noSnapshotCount,
        String linkedBy,
        LocalDateTime linkedAt) {
}
