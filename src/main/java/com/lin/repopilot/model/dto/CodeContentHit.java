package com.lin.repopilot.model.dto;

import java.util.List;

/**
 * One content-search hit together with its context lines (the hit line ±3 lines, clamped to the
 * file bounds). Both the hit line {@code text} and each context line text are clipped to 240
 * chars; {@code context} includes the hit line itself and covers {@code contextStart..contextEnd}.
 */
public record CodeContentHit(
        String path,
        int line,
        String text,
        int contextStart,
        int contextEnd,
        List<SourceLineView> context) {
}
