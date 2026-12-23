package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;
import java.util.List;

public record InvestigationStepView(
        Long id,
        Long taskId,
        int seq,
        String stepType,
        String toolName,
        String toolArgs,
        String resultSummary,
        String resultStatus,
        List<EvidenceRef> evidenceRefs,
        Long durationMs,
        LocalDateTime createdAt) {
}
