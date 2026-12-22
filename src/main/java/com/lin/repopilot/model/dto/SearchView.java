package com.lin.repopilot.model.dto;

import java.util.List;

public record SearchView(
        String query,
        Long indexJobId,
        List<IndexedFileView> files,
        long filesTotal,
        List<SymbolDefinitionView> symbols,
        long symbolsTotal) {
}
