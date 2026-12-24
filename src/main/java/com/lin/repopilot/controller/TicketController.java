package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.AddTicketCommentRequest;
import com.lin.repopilot.model.dto.ConfirmRootCauseRequest;
import com.lin.repopilot.model.dto.CreateTicketRequest;
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.model.dto.ReinvestigateRequest;
import com.lin.repopilot.model.dto.RejectTicketRequest;
import com.lin.repopilot.model.dto.TicketActionRequest;
import com.lin.repopilot.model.dto.TicketAuditView;
import com.lin.repopilot.model.dto.TicketCommentView;
import com.lin.repopilot.model.dto.TicketDetailView;
import com.lin.repopilot.model.dto.TicketSummaryView;
import com.lin.repopilot.model.dto.UpdateTicketRequest;
import com.lin.repopilot.service.TicketService;
import com.lin.repopilot.service.TicketWorkflowService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/tickets")
public class TicketController {

    private final TicketService ticketService;
    private final TicketWorkflowService workflowService;

    public TicketController(TicketService ticketService, TicketWorkflowService workflowService) {
        this.ticketService = ticketService;
        this.workflowService = workflowService;
    }

    @PostMapping
    public ResponseEntity<ApiResponse<TicketDetailView>> create(
            @RequestBody(required = false) CreateTicketRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(ticketService.createTicket(request)));
    }

    @GetMapping
    public ApiResponse<PageView<TicketSummaryView>> list(
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "priority", required = false) String priority,
            @RequestParam(name = "bugType", required = false) String bugType,
            @RequestParam(name = "repositoryId", required = false) Long repositoryId,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(ticketService.listTickets(status, priority, bugType, repositoryId, keyword, page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<TicketDetailView> detail(@PathVariable Long id) {
        return ApiResponse.ok(ticketService.getTicket(id));
    }

    @PutMapping("/{id}")
    public ApiResponse<TicketDetailView> update(@PathVariable Long id,
                                                @RequestBody(required = false) UpdateTicketRequest request) {
        return ApiResponse.ok(ticketService.updateTicket(id, request));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id,
                                    @RequestParam(name = "operator", required = false) String operator) {
        workflowService.deleteTicket(id, operator);
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/start-investigation")
    public ApiResponse<TicketDetailView> startInvestigation(@PathVariable Long id,
                                                            @RequestBody(required = false) TicketActionRequest request) {
        workflowService.startInvestigation(id, request == null ? null : request.operator());
        return ApiResponse.ok(ticketService.getTicket(id));
    }

    @PostMapping("/{id}/confirm-root-cause")
    public ApiResponse<TicketDetailView> confirmRootCause(
            @PathVariable Long id,
            @RequestBody(required = false) ConfirmRootCauseRequest request) {
        workflowService.confirmRootCause(id, request);
        return ApiResponse.ok(ticketService.getTicket(id));
    }

    @PostMapping("/{id}/reinvestigate")
    public ApiResponse<TicketDetailView> reinvestigate(@PathVariable Long id,
                                                        @RequestBody(required = false) ReinvestigateRequest request) {
        workflowService.reinvestigate(id, request);
        return ApiResponse.ok(ticketService.getTicket(id));
    }

    @PostMapping("/{id}/reject")
    public ApiResponse<TicketDetailView> reject(@PathVariable Long id,
                                                @RequestBody(required = false) RejectTicketRequest request) {
        workflowService.reject(id, request);
        return ApiResponse.ok(ticketService.getTicket(id));
    }

    @GetMapping("/{id}/comments")
    public ApiResponse<List<TicketCommentView>> comments(@PathVariable Long id) {
        return ApiResponse.ok(ticketService.listComments(id));
    }

    @PostMapping("/{id}/comments")
    public ResponseEntity<ApiResponse<TicketCommentView>> addComment(
            @PathVariable Long id,
            @RequestBody(required = false) AddTicketCommentRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(ticketService.addComment(id, request)));
    }

    @GetMapping("/{id}/audits")
    public ApiResponse<List<TicketAuditView>> audits(
            @PathVariable Long id,
            @RequestParam(name = "limit", defaultValue = "200") int limit) {
        return ApiResponse.ok(ticketService.listAudits(id, limit));
    }
}
