package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.TicketDetailView;
import com.lin.repopilot.model.dto.TicketModuleLinkRequest;
import com.lin.repopilot.service.TicketModuleLinkService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class TicketModuleController {

    private final TicketModuleLinkService linkService;

    public TicketModuleController(TicketModuleLinkService linkService) {
        this.linkService = linkService;
    }

    @PostMapping("/api/tickets/{id}/modules")
    public ApiResponse<TicketDetailView> link(@PathVariable Long id,
                                              @RequestBody(required = false) TicketModuleLinkRequest request) {
        return ApiResponse.ok(linkService.linkModule(id, request));
    }

    @DeleteMapping("/api/tickets/{id}/modules/{moduleId}")
    public ApiResponse<TicketDetailView> unlink(@PathVariable Long id, @PathVariable Long moduleId,
                                                @RequestParam(name = "operator", required = false) String operator) {
        return ApiResponse.ok(linkService.unlinkModule(id, moduleId, operator));
    }
}
