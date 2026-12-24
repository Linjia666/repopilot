package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

public record ImpactItemView(
        Long id,
        Long analysisId,
        String itemStatus,
        String category,
        String title,
        String detail,
        String evidenceFile,
        Integer evidenceStartLine,
        Integer evidenceEndLine,
        Long evidenceIndexJobId,
        String evidenceRef,
        Long relatedModuleId,
        String relatedModuleName,
        Long relatedAssetId,
        String relatedAssetName,
        String confirmedBy,
        LocalDateTime confirmedAt) {
}
