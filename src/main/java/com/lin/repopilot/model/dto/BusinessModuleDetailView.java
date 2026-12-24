package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;
import java.util.List;

public record BusinessModuleDetailView(
        Long id,
        Long repositoryId,
        String repositoryFullName,
        String name,
        String summary,
        String description,
        String owner,
        Integer lockVersion,
        Long currentSnapshotId,
        String currentSnapshotCommitSha,
        Long currentIndexJobId,
        long assetCount,
        long codeRefCount,
        long foundCount,
        long notFoundCount,
        long noIndexCount,
        long noSnapshotCount,
        long linkedTicketCount,
        List<BusinessAssetView> assets,
        List<BusinessCodeRefView> codeRefs,
        List<LinkedTicketView> linkedTickets,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
