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
import com.lin.repopilot.security.CurrentUser;
import com.lin.repopilot.service.TicketWorkflowService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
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
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ResponseEntity<ApiResponse<TicketDetailView>> create(
            @RequestBody(required = false) CreateTicketRequest request) {
        CreateTicketRequest resolved = request == null ? null : new CreateTicketRequest(
                request.repositoryId(), request.snapshotId(), request.commitSha(), request.title(),
                request.description(), request.priority(), request.bugType(), request.stackLog(),
                request.traceId(), request.environment(), CurrentUser.resolve(request.reporter()),
                request.assignee());
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(ticketService.createTicket(resolved)));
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
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<TicketDetailView> update(@PathVariable Long id,
                                                @RequestBody(required = false) UpdateTicketRequest request) {
        UpdateTicketRequest resolved = request == null ? null : new UpdateTicketRequest(
                request.repositoryId(), request.snapshotId(), request.commitSha(), request.title(),
                request.description(), request.priority(), request.bugType(), request.stackLog(),
                request.traceId(), request.environment(), request.assignee(),
                CurrentUser.resolve(request.operator()), request.lockVersion());
        return ApiResponse.ok(ticketService.updateTicket(id, resolved));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<Void> delete(@PathVariable Long id,
                                    @RequestParam(name = "operator", required = false) String operator) {
        workflowService.deleteTicket(id, CurrentUser.resolve(operator));
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/start-investigation")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<TicketDetailView> startInvestigation(@PathVariable Long id,
                                                            @RequestBody(required = false) TicketActionRequest request) {
        String actor = CurrentUser.resolve(request == null ? null : request.operator());
        workflowService.startInvestigation(id, actor);
        return ApiResponse.ok(ticketService.getTicket(id));
    }

    @PostMapping("/{id}/confirm-root-cause")
    @PreAuthorize("hasAnyRole('REVIEWER','ADMIN')")
    public ApiResponse<TicketDetailView> confirmRootCause(
            @PathVariable Long id,
            @RequestBody(required = false) ConfirmRootCauseRequest request) {
        ConfirmRootCauseRequest resolved = request == null ? null
                : new ConfirmRootCauseRequest(CurrentUser.resolve(request.reviewer()), request.comment());
        workflowService.confirmRootCause(id, resolved);
        return ApiResponse.ok(ticketService.getTicket(id));
    }

    @PostMapping("/{id}/reinvestigate")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<TicketDetailView> reinvestigate(@PathVariable Long id,
                                                        @RequestBody(required = false) ReinvestigateRequest request) {
        ReinvestigateRequest resolved = request == null ? null
                : new ReinvestigateRequest(CurrentUser.resolve(request.operator()), request.reason());
        workflowService.reinvestigate(id, resolved);
        return ApiResponse.ok(ticketService.getTicket(id));
    }

    @PostMapping("/{id}/reject")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<TicketDetailView> reject(@PathVariable Long id,
                                                @RequestBody(required = false) RejectTicketRequest request) {
        RejectTicketRequest resolved = request == null ? null
                : new RejectTicketRequest(CurrentUser.resolve(request.operator()), request.reason());
        workflowService.reject(id, resolved);
        return ApiResponse.ok(ticketService.getTicket(id));
    }

    @GetMapping("/{id}/comments")
    public ApiResponse<List<TicketCommentView>> comments(@PathVariable Long id) {
        return ApiResponse.ok(ticketService.listComments(id));
    }

    @PostMapping("/{id}/comments")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ResponseEntity<ApiResponse<TicketCommentView>> addComment(
            @PathVariable Long id,
            @RequestBody(required = false) AddTicketCommentRequest request) {
        AddTicketCommentRequest resolved = request == null ? null
                : new AddTicketCommentRequest(CurrentUser.resolve(request.author()), request.content());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(ticketService.addComment(id, resolved)));
    }

    @GetMapping("/{id}/audits")
    public ApiResponse<List<TicketAuditView>> audits(
            @PathVariable Long id,
            @RequestParam(name = "limit", defaultValue = "200") int limit) {
        return ApiResponse.ok(ticketService.listAudits(id, limit));
    }
}
