package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.CloneJobView;
import com.lin.repopilot.service.RepositoryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/clone-jobs")
public class CloneJobController {

    private final RepositoryService repositoryService;

    public CloneJobController(RepositoryService repositoryService) {
        this.repositoryService = repositoryService;
    }

    @GetMapping("/{id}")
    public ApiResponse<CloneJobView> get(@PathVariable Long id) {
        return ApiResponse.ok(repositoryService.getCloneJob(id));
    }
}
