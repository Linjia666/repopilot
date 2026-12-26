package com.lin.repopilot.model.dto;

import java.util.List;

/** Published-only public search result with the deterministic query context used for matching. */
public record KnowledgeSearchResultView(
        boolean fingerprintProvided,
        String errorFingerprint,
        int keywordCount,
        List<String> keywords,
        List<KnowledgeEntryView> items) {
}
