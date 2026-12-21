package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.TreeView;
import com.lin.repopilot.service.FileTreeService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/snapshots")
public class SnapshotController {

    private final FileTreeService fileTreeService;

    public SnapshotController(FileTreeService fileTreeService) {
        this.fileTreeService = fileTreeService;
    }

    @GetMapping("/{id}/tree")
    public ApiResponse<TreeView> tree(@PathVariable Long id, @RequestParam(required = false) String path) {
        return ApiResponse.ok(fileTreeService.listTree(id, path));
    }
}
