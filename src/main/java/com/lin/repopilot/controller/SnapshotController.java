package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.CallEdgeView;
import com.lin.repopilot.model.dto.IndexJobView;
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.model.dto.SearchView;
import com.lin.repopilot.model.dto.SourceView;
import com.lin.repopilot.model.dto.SymbolDefinitionView;
import com.lin.repopilot.model.dto.TreeView;
import com.lin.repopilot.service.FileTreeService;
import com.lin.repopilot.service.IndexJobService;
import com.lin.repopilot.service.SourceService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/snapshots")
public class SnapshotController {

    private final FileTreeService fileTreeService;
    private final IndexJobService indexJobService;
    private final SourceService sourceService;

    public SnapshotController(FileTreeService fileTreeService, IndexJobService indexJobService,
                              SourceService sourceService) {
        this.fileTreeService = fileTreeService;
        this.indexJobService = indexJobService;
        this.sourceService = sourceService;
    }

    @GetMapping("/{id}/tree")
    public ApiResponse<TreeView> tree(@PathVariable Long id, @RequestParam(required = false) String path) {
        return ApiResponse.ok(fileTreeService.listTree(id, path));
    }

    @PostMapping("/{id}/index")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ResponseEntity<ApiResponse<IndexJobView>> startIndex(@PathVariable Long id) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.ok(indexJobService.startIndex(id)));
    }

    @GetMapping("/{id}/index")
    public ApiResponse<IndexJobView> latestIndex(@PathVariable Long id) {
        return ApiResponse.ok(indexJobService.getLatestIndex(id));
    }

    @GetMapping("/{id}/symbols/definitions")
    public ApiResponse<PageView<SymbolDefinitionView>> definitions(
            @PathVariable Long id,
            @RequestParam(name = "name", required = false) String name,
            @RequestParam(name = "exact", defaultValue = "false") boolean exact,
            @RequestParam(name = "kind", required = false) String kind,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(indexJobService.getDefinitions(id, name, exact, kind, page, size));
    }

    @GetMapping("/{id}/symbols/{symbolId}")
    public ApiResponse<SymbolDefinitionView> symbol(@PathVariable Long id, @PathVariable Long symbolId) {
        return ApiResponse.ok(indexJobService.getSymbol(id, symbolId));
    }

    @GetMapping("/{id}/symbols/{symbolId}/callers")
    public ApiResponse<PageView<CallEdgeView>> callers(
            @PathVariable Long id, @PathVariable Long symbolId,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "50") int size) {
        return ApiResponse.ok(indexJobService.getCallers(id, symbolId, page, size));
    }

    @GetMapping("/{id}/symbols/{symbolId}/callees")
    public ApiResponse<PageView<CallEdgeView>> callees(
            @PathVariable Long id, @PathVariable Long symbolId,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "50") int size) {
        return ApiResponse.ok(indexJobService.getCallees(id, symbolId, page, size));
    }

    @GetMapping("/{id}/search")
    public ApiResponse<SearchView> search(@PathVariable Long id,
                                          @RequestParam(name = "q", required = false) String q) {
        return ApiResponse.ok(indexJobService.search(id, q));
    }

    @GetMapping("/{id}/source")
    public ApiResponse<SourceView> source(
            @PathVariable Long id,
            @RequestParam(name = "path", required = false) String path,
            @RequestParam(name = "startLine", required = false) Integer startLine,
            @RequestParam(name = "endLine", required = false) Integer endLine) {
        return ApiResponse.ok(sourceService.getSource(id, path, startLine, endLine));
    }
}
