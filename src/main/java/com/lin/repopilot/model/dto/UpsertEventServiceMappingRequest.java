package com.lin.repopilot.model.dto;

public record UpsertEventServiceMappingRequest(
        String serviceName,
        Long repositoryId,
        Long snapshotId,
        String operator,
        Boolean enabled) {
}
