package com.lin.repopilot.model.dto;

import java.util.List;

public record RuntimeEvidenceBundleView(
        Long taskId,
        Long ticketId,
        String traceId,
        List<RuntimeEvidenceCitationView> accepted,
        List<RuntimeEvidenceCitationView> rejected,
        List<RuntimeLogView> logs,
        List<RuntimeBusinessRecordView> records,
        String queriedAt) {
}
