package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.PullRequestCreateOutcome;
import com.lin.repopilot.model.dto.PullRequestRequest;
import com.lin.repopilot.model.dto.TicketPullRequestView;
import com.lin.repopilot.security.CurrentUser;
import com.lin.repopilot.service.TicketPullRequestService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * G4 pull request endpoints. Target repository, base commit, branch name, patch diff and PR body
 * are always resolved on the server; the client only submits the local trusted actor identifier.
 * Creation is idempotent: an existing PR record returns 200 with the same view, 201 means a new
 * PR was created by this call.
 */
@RestController
@RequestMapping("/api/tickets/{id}")
public class TicketPullRequestController {

    private final TicketPullRequestService service;

    public TicketPullRequestController(TicketPullRequestService service) {
        this.service = service;
    }

    @GetMapping("/pull-request")
    public ApiResponse<TicketPullRequestView> overview(@PathVariable Long id) {
        return ApiResponse.ok(service.getOverview(id));
    }

    @PostMapping("/pull-request")
    @PreAuthorize("hasAnyRole('REVIEWER','ADMIN')")
    public ResponseEntity<ApiResponse<TicketPullRequestView>> create(
            @PathVariable Long id,
            @RequestBody(required = false) PullRequestRequest request) {
        PullRequestRequest resolved = request == null ? null
                : new PullRequestRequest(CurrentUser.resolve(request.requestedBy()));
        PullRequestCreateOutcome outcome = service.create(id, resolved);
        HttpStatus status = outcome.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(ApiResponse.ok(outcome.view()));
    }

    @PostMapping("/pull-request/refresh")
    @PreAuthorize("hasAnyRole('REVIEWER','ADMIN')")
    public ApiResponse<TicketPullRequestView> refresh(
            @PathVariable Long id,
            @RequestBody(required = false) PullRequestRequest request) {
        PullRequestRequest resolved = request == null ? null
                : new PullRequestRequest(CurrentUser.resolve(request.requestedBy()));
        return ApiResponse.ok(service.refresh(id, resolved));
    }
}
