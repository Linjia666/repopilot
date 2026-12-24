package com.lin.repopilot.model.dto;

import java.util.List;

/** One RESOLVED call edge used by the deterministic impact traversal (never UNRESOLVED). */
public record ResolvedCallEdge(
        Long id,
        Long callerSymbolId,
        Long calleeSymbolId,
        String callerQualifiedName,
        String callerFilePath,
        Integer callerStartLine,
        Integer callerEndLine,
        String calleeQualifiedName,
        String calleeFilePath,
        Integer calleeStartLine,
        Integer calleeEndLine,
        String callFilePath,
        Integer callLine) {
}
