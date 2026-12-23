package com.lin.repopilot.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tracks which file line ranges were actually returned to the model by the read-only tools during
 * one investigation task: {@code get_source} returned lines and {@code search_code_content} hit
 * lines with their context. Evidence in the final report must be fully covered by these ranges;
 * otherwise it is rejected as "not actually read". Overlapping or adjacent ranges are merged so
 * evidence spanning consecutive reads is accepted.
 */
public class SourceReadTracker {

    private final Map<String, List<int[]>> ranges = new LinkedHashMap<>();

    public void record(String path, int startLine, int endLine) {
        if (path == null || path.isBlank() || startLine < 1 || endLine < startLine) {
            return;
        }
        ranges.computeIfAbsent(path, key -> new ArrayList<>()).add(new int[]{startLine, endLine});
    }

    public boolean covers(String path, int startLine, int endLine) {
        if (path == null || startLine < 1 || endLine < startLine) {
            return false;
        }
        List<int[]> merged = mergedRanges(path);
        for (int[] range : merged) {
            if (range[0] <= startLine && endLine <= range[1]) {
                return true;
            }
        }
        return false;
    }

    public List<int[]> mergedRanges(String path) {
        List<int[]> recorded = ranges.get(path);
        if (recorded == null || recorded.isEmpty()) {
            return List.of();
        }
        List<int[]> sorted = new ArrayList<>(recorded);
        sorted.sort(Comparator.comparingInt((int[] r) -> r[0]).thenComparingInt(r -> r[1]));
        List<int[]> merged = new ArrayList<>();
        for (int[] range : sorted) {
            if (merged.isEmpty()) {
                merged.add(new int[]{range[0], range[1]});
                continue;
            }
            int[] last = merged.get(merged.size() - 1);
            if (range[0] <= last[1] + 1) {
                last[1] = Math.max(last[1], range[1]);
            } else {
                merged.add(new int[]{range[0], range[1]});
            }
        }
        return merged;
    }
}
