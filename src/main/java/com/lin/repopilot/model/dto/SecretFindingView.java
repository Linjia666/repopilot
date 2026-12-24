package com.lin.repopilot.model.dto;

/** One masked secret finding. Never carries the full secret value or the raw source line. */
public record SecretFindingView(String path, int line, String type, String maskedSnippet) {
}
