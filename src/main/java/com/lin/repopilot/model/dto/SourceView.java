package com.lin.repopilot.model.dto;

import java.util.List;

public record SourceView(
        Long snapshotId,
        String commitSha,
        String path,
        String language,
        int startLine,
        int endLine,
        int totalLines,
        List<SourceLineView> lines) {
}
