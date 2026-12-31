package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.CreateInvestigationRequest;
import com.lin.repopilot.model.dto.InvestigationStepView;
import com.lin.repopilot.model.dto.InvestigationSummaryView;
import com.lin.repopilot.model.dto.InvestigationTaskView;
import com.lin.repopilot.service.InvestigationService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/investigations")
public class InvestigationController {

    private final InvestigationService investigationService;

    public InvestigationController(InvestigationService investigationService) {
        this.investigationService = investigationService;
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ResponseEntity<ApiResponse<InvestigationTaskView>> create(
            @RequestBody(required = false) CreateInvestigationRequest request) {
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.ok(investigationService.startInvestigation(request)));
    }

    @GetMapping
    public ApiResponse<List<InvestigationSummaryView>> list(
            @RequestParam(name = "snapshotId", required = false) Long snapshotId) {
        return ApiResponse.ok(investigationService.listTasks(snapshotId));
    }

    @GetMapping("/{id}")
    public ApiResponse<InvestigationTaskView> detail(@PathVariable Long id) {
        return ApiResponse.ok(investigationService.getTask(id));
    }

    @GetMapping("/{id}/steps")
    public ApiResponse<List<InvestigationStepView>> steps(
            @PathVariable Long id,
            @RequestParam(name = "afterSeq", defaultValue = "0") int afterSeq) {
        return ApiResponse.ok(investigationService.getSteps(id, afterSeq));
    }
}
