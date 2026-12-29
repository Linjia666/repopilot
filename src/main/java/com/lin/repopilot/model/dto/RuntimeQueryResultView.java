package com.lin.repopilot.model.dto;

import java.util.List;

public record RuntimeQueryResultView<T>(
        String source,
        int limit,
        boolean truncated,
        String queriedAt,
        List<T> items) {
}
