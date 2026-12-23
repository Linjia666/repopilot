package com.lin.repopilot.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Line based unified diff generator with configurable context lines. Uses Myers' O(ND) shortest
 * edit script for normal sized inputs and falls back to a common prefix/suffix replacement for
 * very large inputs so memory stays bounded. No external dependency is required.
 */
@Component
public class UnifiedDiffGenerator {

    /** Above this many input lines (old + new) the linear fallback is used instead of Myers. */
    private static final int MYERS_MAX_TOTAL_LINES = 4000;
    /** Myers gives up (falling back to the linear diff) when the edit distance exceeds this. */
    private static final int MYERS_MAX_D = 1500;

    public record FileChange(String path, String originalContent, String modifiedContent) {
    }

    private enum OpType { EQUAL, DELETE, INSERT }

    private record Op(OpType type, String line, int oldIndex, int newIndex) {
    }

    private record Lines(List<String> lines, boolean endsWithNewline) {
    }

    /**
     * Renders unified diff text (with {@code a/} and {@code b/} headers and 3 context lines by
     * default) for every changed file in the order given. Unchanged files produce no output; an
     * empty list or all-unchanged input returns an empty string.
     */
    public String generate(List<FileChange> changes, int contextLines) {
        if (changes == null || changes.isEmpty()) {
            return "";
        }
        int ctx = Math.max(0, contextLines);
        StringBuilder out = new StringBuilder();
        for (FileChange change : changes) {
            if (change == null || change.path() == null || change.originalContent() == null
                    || change.modifiedContent() == null
                    || change.originalContent().equals(change.modifiedContent())) {
                continue;
            }
            Lines a = splitLines(change.originalContent());
            Lines b = splitLines(change.modifiedContent());
            List<Op> ops = diffOps(a.lines(), b.lines());
            List<int[]> hunks = buildHunks(ops, ctx);
            if (hunks.isEmpty()) {
                continue;
            }
            out.append("--- a/").append(change.path()).append('\n');
            out.append("+++ b/").append(change.path()).append('\n');
            for (int[] hunk : hunks) {
                appendHunk(out, ops, hunk[0], hunk[1], a, b);
            }
        }
        return out.toString();
    }

    private static Lines splitLines(String text) {
        if (text.isEmpty()) {
            return new Lines(List.of(), false);
        }
        boolean nl = text.endsWith("\n");
        String[] parts = text.split("\n", -1);
        int len = nl ? parts.length - 1 : parts.length;
        return new Lines(Arrays.asList(Arrays.copyOf(parts, len)), nl);
    }

    private List<Op> diffOps(List<String> a, List<String> b) {
        int n = a.size();
        int m = b.size();
        if (n + m <= MYERS_MAX_TOTAL_LINES) {
            List<Op> myers = myersDiff(a, b);
            if (myers != null) {
                return myers;
            }
        }
        return linearFallbackDiff(a, b);
    }

    /**
     * Myers shortest edit script. Returns null when the edit distance exceeds {@link #MYERS_MAX_D}
     * so the caller can use the bounded linear fallback instead.
     */
    private List<Op> myersDiff(List<String> a, List<String> b) {
        int n = a.size();
        int m = b.size();
        int max = n + m;
        int maxD = Math.min(max, MYERS_MAX_D);
        int offset = max + 1;
        int[] v = new int[2 * max + 3];
        List<int[]> trace = new ArrayList<>();
        int finalD = -1;
        outer:
        for (int d = 0; d <= maxD; d++) {
            int[] row = new int[2 * d + 1];
            for (int k = -d; k <= d; k++) {
                row[k + d] = v[k + offset];
            }
            trace.add(row);
            for (int k = -d; k <= d; k += 2) {
                int x;
                if (k == -d || (k != d && v[k - 1 + offset] < v[k + 1 + offset])) {
                    x = v[k + 1 + offset];
                } else {
                    x = v[k - 1 + offset] + 1;
                }
                int y = x - k;
                while (x < n && y < m && a.get(x).equals(b.get(y))) {
                    x++;
                    y++;
                }
                v[k + offset] = x;
                if (x >= n && y >= m) {
                    finalD = d;
                    break outer;
                }
            }
        }
        if (finalD < 0) {
            return null;
        }
        List<Op> rev = new ArrayList<>();
        int x = n;
        int y = m;
        for (int d = finalD; d >= 0; d--) {
            if (d == 0) {
                while (x > 0 && y > 0) {
                    rev.add(new Op(OpType.EQUAL, a.get(x - 1), x - 1, y - 1));
                    x--;
                    y--;
                }
                break;
            }
            int[] row = trace.get(d);
            int k = x - y;
            int prevK;
            if (k == -d || (k != d && row[k - 1 + d] < row[k + 1 + d])) {
                prevK = k + 1;
            } else {
                prevK = k - 1;
            }
            int prevX = row[prevK + d];
            int prevY = prevX - prevK;
            while (x > prevX && y > prevY) {
                rev.add(new Op(OpType.EQUAL, a.get(x - 1), x - 1, y - 1));
                x--;
                y--;
            }
            if (x == prevX) {
                rev.add(new Op(OpType.INSERT, b.get(y - 1), -1, y - 1));
                y--;
            } else {
                rev.add(new Op(OpType.DELETE, a.get(x - 1), x - 1, -1));
                x--;
            }
        }
        Collections.reverse(rev);
        return rev;
    }

    private List<Op> linearFallbackDiff(List<String> a, List<String> b) {
        int n = a.size();
        int m = b.size();
        int p = 0;
        while (p < n && p < m && a.get(p).equals(b.get(p))) {
            p++;
        }
        int s = 0;
        while (s < n - p && s < m - p && a.get(n - 1 - s).equals(b.get(m - 1 - s))) {
            s++;
        }
        List<Op> ops = new ArrayList<>(n + m);
        for (int i = 0; i < p; i++) {
            ops.add(new Op(OpType.EQUAL, a.get(i), i, i));
        }
        for (int i = p; i < n - s; i++) {
            ops.add(new Op(OpType.DELETE, a.get(i), i, -1));
        }
        for (int j = p; j < m - s; j++) {
            ops.add(new Op(OpType.INSERT, b.get(j), -1, j));
        }
        for (int t = 0; t < s; t++) {
            int oi = n - s + t;
            int ni = m - s + t;
            ops.add(new Op(OpType.EQUAL, a.get(oi), oi, ni));
        }
        return ops;
    }

    private List<int[]> buildHunks(List<Op> ops, int ctx) {
        // Consecutive non-equal operations (for example a replacement rendered as DELETE + INSERT)
        // form one change block; context lines are expanded from the block boundaries, never
        // counted inside the block itself.
        List<int[]> blocks = new ArrayList<>();
        int i = 0;
        while (i < ops.size()) {
            if (ops.get(i).type() == OpType.EQUAL) {
                i++;
                continue;
            }
            int blockStart = i;
            int blockEnd = i;
            while (blockEnd + 1 < ops.size() && ops.get(blockEnd + 1).type() != OpType.EQUAL) {
                blockEnd++;
            }
            blocks.add(new int[]{blockStart, blockEnd});
            i = blockEnd + 1;
        }
        List<int[]> hunks = new ArrayList<>();
        int curStart = -1;
        int curEnd = -1;
        for (int[] block : blocks) {
            if (curStart < 0) {
                curStart = block[0];
                curEnd = block[1];
            } else if (block[0] - curEnd - 1 <= 2 * ctx) {
                curEnd = block[1];
            } else {
                hunks.add(new int[]{Math.max(0, curStart - ctx), Math.min(ops.size() - 1, curEnd + ctx)});
                curStart = block[0];
                curEnd = block[1];
            }
        }
        if (curStart >= 0) {
            hunks.add(new int[]{Math.max(0, curStart - ctx), Math.min(ops.size() - 1, curEnd + ctx)});
        }
        return hunks;
    }

    private void appendHunk(StringBuilder out, List<Op> ops, int start, int end, Lines a, Lines b) {
        int oldBefore = 0;
        int newBefore = 0;
        for (int i = 0; i < start; i++) {
            Op op = ops.get(i);
            if (op.type() != OpType.INSERT) {
                oldBefore++;
            }
            if (op.type() != OpType.DELETE) {
                newBefore++;
            }
        }
        int oldCount = 0;
        int newCount = 0;
        for (int i = start; i <= end; i++) {
            Op op = ops.get(i);
            if (op.type() != OpType.INSERT) {
                oldCount++;
            }
            if (op.type() != OpType.DELETE) {
                newCount++;
            }
        }
        int oldStart = oldCount == 0 ? oldBefore : oldBefore + 1;
        int newStart = newCount == 0 ? newBefore : newBefore + 1;
        out.append("@@ -").append(oldCount == 1 ? String.valueOf(oldStart) : oldStart + "," + oldCount)
                .append(" +").append(newCount == 1 ? String.valueOf(newStart) : newStart + "," + newCount)
                .append(" @@\n");
        int oldSize = a.lines().size();
        int newSize = b.lines().size();
        for (int i = start; i <= end; i++) {
            Op op = ops.get(i);
            char prefix = op.type() == OpType.EQUAL ? ' ' : (op.type() == OpType.DELETE ? '-' : '+');
            out.append(prefix).append(op.line()).append('\n');
            boolean oldLast = op.type() != OpType.INSERT && op.oldIndex() == oldSize - 1 && !a.endsWithNewline();
            boolean newLast = op.type() != OpType.DELETE && op.newIndex() == newSize - 1 && !b.endsWithNewline();
            if (oldLast || newLast) {
                out.append("\\ No newline at end of file\n");
            }
        }
    }
}
