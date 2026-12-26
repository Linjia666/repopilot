package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Knowledge entry read view. Knowledge is human reference material only: it is never accepted as
 * investigation evidence and never injected into investigation prompts. editedBy / publishedBy are
 * local operator labels, not authenticated identities.
 */
public record KnowledgeEntryView(
        Long id,
        Long sourceTicketId,
        String sourceTicketNo,
        Long sourceTaskId,
        Long repositoryId,
        String repositoryFullName,
        String errorFingerprint,
        String title,
        String rootCause,
        String fixSummary,
        String verificationSummary,
        String status,
        boolean redactionApplied,
        String editedBy,
        String publishedBy,
        LocalDateTime publishedAt,
        Integer lockVersion,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        List<KnowledgeRefView> refs,
        Long investigationTaskId,
        Long patchSuggestionId,
        Long patchValidationId) {
}
