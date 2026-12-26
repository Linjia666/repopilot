package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * One published knowledge entry matched for a ticket. Reference only: never evidence. matchType is
 * FINGERPRINT, KEYWORD or FINGERPRINT_AND_KEYWORD; entries with neither are never returned.
 */
public record SimilarKnowledgeItemView(
        Long id,
        String title,
        Long sourceTicketId,
        String sourceTicketNo,
        String errorFingerprint,
        String matchType,
        boolean fingerprintMatched,
        List<String> matchedKeywords,
        Integer keywordScore,
        String rootCauseExcerpt,
        String fixSummaryExcerpt,
        String verificationSummaryExcerpt,
        String publishedBy,
        LocalDateTime publishedAt) {
}
