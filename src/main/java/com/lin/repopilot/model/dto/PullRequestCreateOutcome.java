package com.lin.repopilot.model.dto;

/** Outcome of a create request: created=true only when this call actually created the PR (201). */
public record PullRequestCreateOutcome(TicketPullRequestView view, boolean created) {
}
