package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.TestQualityBaselineRequest;
import com.lin.repopilot.model.dto.TestQualitySummaryView;
import com.lin.repopilot.service.TestQualityService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/patch-validations/{validationId}")
public class TestQualityController {

    private final TestQualityService testQualityService;

    public TestQualityController(TestQualityService testQualityService) {
        this.testQualityService = testQualityService;
    }

    @GetMapping("/test-quality")
    public ApiResponse<TestQualitySummaryView> get(@PathVariable Long validationId) {
        return ApiResponse.ok(testQualityService.getByValidationId(validationId));
    }

    @PostMapping("/test-quality/baseline")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<TestQualitySummaryView> baseline(@PathVariable Long validationId,
            @RequestBody(required = false) TestQualityBaselineRequest request) {
        Long baselineId = request == null ? null : request.baselineValidationId();
        return ApiResponse.ok(testQualityService.updateBaseline(validationId, baselineId));
    }
}
