package com.lin.repopilot.model.dto;

import java.util.List;

public record InvestigationReport(
        String problemRestatement,
        List<RootCauseHypothesis> rootCauseHypotheses,
        List<ReportEvidenceItem> evidence,
        String impactScope,
        List<String> fixSuggestions,
        String confidence,
        List<String> uncertainties,
        EvidenceSummary evidenceSummary,
        List<RejectedEvidenceItem> rejectedEvidence,
        List<String> warnings,
        boolean confidenceAdjusted,
        int unresolvedEvidenceCount) {
}
