package com.lin.repopilot.model.dto;

public record IndexedFileView(
        Long id,
        String path,
        String language,
        long sizeBytes,
        Integer lineCount,
        String parseStatus,
        String parseError) {
}
