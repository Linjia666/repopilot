package com.lin.repopilot.model.dto;

import java.util.List;

public record RejectedEvidenceItem(
        String file,
        Integer startLine,
        Integer endLine,
        String note,
        ReportCallEdge callEdge,
        List<String> reasons) {
}
