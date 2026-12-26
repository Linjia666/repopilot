package com.lin.repopilot.model.dto;

import java.util.List;

/** Similar published knowledge for one ticket (same repository, excluding the ticket itself). */
public record SimilarKnowledgeView(
        Long ticketId,
        boolean fingerprintPresent,
        String errorFingerprint,
        int keywordCount,
        List<String> keywords,
        List<SimilarKnowledgeItemView> items) {
}
