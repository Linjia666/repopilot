package com.lin.repopilot.model.dto;

public record SymbolDefinitionView(
        Long id,
        Long indexJobId,
        Long fileId,
        String filePath,
        Long parentSymbolId,
        String kind,
        String name,
        String qualifiedName,
        String signature,
        String qualifiedSignature,
        String visibility,
        int startLine,
        int endLine) {
}
