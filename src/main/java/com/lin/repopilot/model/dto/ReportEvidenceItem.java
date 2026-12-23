package com.lin.repopilot.model.dto;

import java.util.List;

public record ReportEvidenceItem(
        String file,
        Integer startLine,
        Integer endLine,
        String note,
        ReportCallEdge callEdge,
        Boolean unresolved,
        List<UnresolvedCallEdge> unresolvedCallEdges) {
}
