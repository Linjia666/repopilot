package com.lin.repopilot.model.dto;

/** Request body for G4 PR creation / CI refresh. requestedBy is overwritten with the authenticated principal. */
public record PullRequestRequest(String requestedBy) {
}
