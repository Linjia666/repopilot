package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.SecretFindingsView;
import com.lin.repopilot.service.SecretScanService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read-only secret scan results for a snapshot's latest successful index. Only masked snippets
 * (first two and last two characters) are returned; sensitive files are never read.
 */
@RestController
@RequestMapping("/api/snapshots")
public class SecretScanController {

    private final SecretScanService secretScanService;

    public SecretScanController(SecretScanService secretScanService) {
        this.secretScanService = secretScanService;
    }

    @GetMapping("/{id}/secret-findings")
    public ApiResponse<SecretFindingsView> findings(@PathVariable Long id) {
        return ApiResponse.ok(secretScanService.getFindings(id));
    }
}
