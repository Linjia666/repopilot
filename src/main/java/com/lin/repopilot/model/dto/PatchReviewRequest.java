package com.lin.repopilot.model.dto;

/**
 * Request body for G2 patch review. {@code decision} must be one of {@code APPROVED},
 * {@code REJECTED} or {@code REWORK_REQUESTED}. {@code reviewer} is overwritten with the
 * authenticated principal on protected endpoints (kept for standalone unit tests); {@code reason}
 * is required for REJECTED / REWORK_REQUESTED and optional for APPROVED.
 */
public record PatchReviewRequest(String decision, String reviewer, String reason) {
}
