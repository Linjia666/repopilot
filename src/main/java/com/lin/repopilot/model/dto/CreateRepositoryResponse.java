package com.lin.repopilot.model.dto;

public record CreateRepositoryResponse(Long repositoryId, Long cloneJobId, Long snapshotId, String status) {
}
