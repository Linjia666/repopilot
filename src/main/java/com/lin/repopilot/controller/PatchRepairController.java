package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.model.dto.PatchRepairTrajectoryView;
import com.lin.repopilot.service.PatchRepairService;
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
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ResponseEntity<ApiResponse<PatchRepairTrajectoryView>> start(
            @PathVariable Long id,
            @RequestParam(name = "maxRounds", required = false) String maxRounds,
            @RequestBody(required = false) String body) {
        if (maxRounds != null && !maxRounds.isBlank()) {
            throw new BizException(ErrorCode.INVALID_PARAMETER,
                    "客户端不得传入 maxRounds，自动修复轮次上限由服务端配置决定");
        }
        if (body != null && !body.isBlank()) {
            throw new BizException(ErrorCode.INVALID_PARAMETER,
                    "自动修复启动接口不接受请求体参数（包括 maxRounds），轮次上限由服务端配置决定");
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.ok(repairService.startRepair(id)));
    }

    @GetMapping("/patch-repair")
    public ApiResponse<PatchRepairTrajectoryView> trajectory(@PathVariable Long id) {
        return ApiResponse.ok(repairService.getTrajectory(id));
    }
}
