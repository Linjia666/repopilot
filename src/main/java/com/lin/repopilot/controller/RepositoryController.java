package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.AddRepositoryRequest;
import com.lin.repopilot.model.dto.CreateRepositoryResponse;
import com.lin.repopilot.model.dto.RepositoryView;
import com.lin.repopilot.model.dto.SnapshotView;
import com.lin.repopilot.service.RepositoryService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/repositories")
public class RepositoryController {

    private final RepositoryService repositoryService;

    public RepositoryController(RepositoryService repositoryService) {
        this.repositoryService = repositoryService;
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ResponseEntity<ApiResponse<CreateRepositoryResponse>> create(
            @RequestBody(required = false) AddRepositoryRequest request) {
        CreateRepositoryResponse data = repositoryService.createRepository(request == null ? null : request.url());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.ok(data));
    }

    @GetMapping
    public ApiResponse<List<RepositoryView>> list() {
        return ApiResponse.ok(repositoryService.listRepositories());
    }

    @GetMapping("/{id}")
    public ApiResponse<RepositoryView> get(@PathVariable Long id) {
        return ApiResponse.ok(repositoryService.getRepository(id));
    }

    @PostMapping("/{id}/sync")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ResponseEntity<ApiResponse<CreateRepositoryResponse>> sync(@PathVariable Long id) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.ok(repositoryService.syncRepository(id)));
    }

    @GetMapping("/{id}/snapshots")
    public ApiResponse<List<SnapshotView>> snapshots(@PathVariable Long id) {
        return ApiResponse.ok(repositoryService.listSnapshots(id));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        repositoryService.deleteRepository(id);
        return ApiResponse.ok(null);
    }
}
