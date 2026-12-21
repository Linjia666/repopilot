package com.lin.repopilot.model.dto;

public record TreeEntry(
        String path,
        String name,
        String type,
        Long size,
        String blobId,
        Boolean sensitive,
        Boolean hasChildren) {
}
