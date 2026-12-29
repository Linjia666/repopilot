package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.PatchRepairTrajectoryView;
import com.lin.repopilot.service.PatchRepairService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Phase 15 automatic patch repair API. Clients never supply maxRounds, patch ids or validation ids;
 * the server resolves the latest linked task/patch/validation and enforces the round cap.
 */
@RestController
@RequestMapping("/api/tickets/{id}")
public class PatchRepairController {

    private final PatchRepairService repairService;

    public PatchRepairController(PatchRepairService repairService) {
        this.repairService = repairService;
    }

    @PostMapping("/patch-repair")
    public ResponseEntity<ApiResponse<PatchRepairTrajectoryView>> start(@PathVariable Long id) {
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.ok(repairService.startRepair(id)));
    }

    @GetMapping("/patch-repair")
    public ApiResponse<PatchRepairTrajectoryView> trajectory(@PathVariable Long id) {
        return ApiResponse.ok(repairService.getTrajectory(id));
    }
}
