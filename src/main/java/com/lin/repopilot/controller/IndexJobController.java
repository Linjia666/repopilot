package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.IndexJobView;
import com.lin.repopilot.service.IndexJobService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/index-jobs")
public class IndexJobController {

    private final IndexJobService indexJobService;

    public IndexJobController(IndexJobService indexJobService) {
        this.indexJobService = indexJobService;
    }

    @GetMapping("/{id}")
    public ApiResponse<IndexJobView> get(@PathVariable Long id) {
        return ApiResponse.ok(indexJobService.getJob(id));
    }
}
