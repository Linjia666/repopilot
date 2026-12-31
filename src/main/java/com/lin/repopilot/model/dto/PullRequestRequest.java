package com.lin.repopilot.model.dto;

/** Request body for G4 PR creation / CI refresh. requestedBy is a local trusted identifier. */
public record PullRequestRequest(String requestedBy) {
}
