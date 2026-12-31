package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.ImpactAnalysisView;
import com.lin.repopilot.model.dto.ImpactOperatorRequest;
import com.lin.repopilot.security.CurrentUser;
import com.lin.repopilot.service.ImpactAnalysisService;
import com.lin.repopilot.service.ImpactInferenceService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ImpactAnalysisController {

    private final ImpactAnalysisService analysisService;
    private final ImpactInferenceService inferenceService;

    public ImpactAnalysisController(ImpactAnalysisService analysisService, ImpactInferenceService inferenceService) {
        this.analysisService = analysisService;
        this.inferenceService = inferenceService;
    }

    @PostMapping("/api/tickets/{id}/impact-analysis")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ResponseEntity<ApiResponse<ImpactAnalysisView>> generate(
            @PathVariable Long id,
            @RequestBody(required = false) ImpactOperatorRequest request) {
        ImpactOperatorRequest resolved = request == null ? null
                : new ImpactOperatorRequest(CurrentUser.resolve(request.operator()));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(analysisService.generateStatic(id, resolved)));
    }

    @GetMapping("/api/tickets/{id}/impact-analysis")
    public ApiResponse<ImpactAnalysisView> latest(@PathVariable Long id) {
        return ApiResponse.ok(analysisService.getLatestForTicket(id));
    }

    @GetMapping("/api/impact-analyses/{id}")
    public ApiResponse<ImpactAnalysisView> detail(@PathVariable Long id) {
        return ApiResponse.ok(analysisService.getAnalysisView(id));
    }

    @PostMapping("/api/impact-analyses/{id}/inference")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ResponseEntity<ApiResponse<ImpactAnalysisView>> inference(
            @PathVariable Long id,
            @RequestBody(required = false) ImpactOperatorRequest request) {
        ImpactOperatorRequest resolved = request == null ? null
                : new ImpactOperatorRequest(CurrentUser.resolve(request.operator()));
        ImpactInferenceService.InferenceResult result = inferenceService.requestInference(id, resolved);
        HttpStatus status = result.configured() ? HttpStatus.ACCEPTED : HttpStatus.OK;
        return ResponseEntity.status(status).body(ApiResponse.ok(result.analysis()));
    }

    @PostMapping("/api/impact-analyses/{analysisId}/items/{itemId}/confirm")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<ImpactAnalysisView> confirm(
            @PathVariable Long analysisId,
            @PathVariable Long itemId,
            @RequestBody(required = false) ImpactOperatorRequest request) {
        ImpactOperatorRequest resolved = request == null ? null
                : new ImpactOperatorRequest(CurrentUser.resolve(request.operator()));
        return ApiResponse.ok(analysisService.confirmInferenceItem(analysisId, itemId, resolved));
    }
}
