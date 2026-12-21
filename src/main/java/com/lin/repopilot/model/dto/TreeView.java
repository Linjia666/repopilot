package com.lin.repopilot.model.dto;

import java.util.List;

public record TreeView(String path, String commitSha, List<TreeEntry> entries) {
}
