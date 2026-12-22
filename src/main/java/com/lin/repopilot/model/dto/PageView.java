package com.lin.repopilot.model.dto;

import java.util.List;

public record PageView<T>(List<T> items, long total, int page, int size, int totalPages) {

    public static <T> PageView<T> of(List<T> items, long total, int page, int size) {
        int totalPages = total == 0 ? 0 : (int) ((total + size - 1) / size);
        return new PageView<>(items, total, page, size, totalPages);
    }
}
