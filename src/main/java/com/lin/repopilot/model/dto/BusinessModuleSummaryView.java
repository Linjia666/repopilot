package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record BusinessModuleSummaryView(
        Long id,
        Long repositoryId,
        String repositoryFullName,
        String name,
        String summary,
        String owner,
        Integer lockVersion,
        long assetCount,
        long codeRefCount,
        long foundCount,
        long notFoundCount,
        long noIndexCount,
        long noSnapshotCount,
        long linkedTicketCount,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
