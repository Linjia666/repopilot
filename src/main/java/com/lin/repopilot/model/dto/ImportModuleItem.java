package com.lin.repopilot.model.dto;

import java.util.List;

public record ImportModuleItem(
        String name,
        String summary,
        String description,
        String owner,
        List<ImportAssetItem> assets,
        List<ImportCodeRefItem> codeRefs) {
}
