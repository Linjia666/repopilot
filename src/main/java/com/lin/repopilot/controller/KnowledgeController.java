package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.KnowledgeEntryView;
import com.lin.repopilot.model.dto.KnowledgeSearchResultView;
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.model.dto.PublishKnowledgeRequest;
import com.lin.repopilot.model.dto.SimilarKnowledgeView;
import com.lin.repopilot.model.dto.UpdateKnowledgeRequest;
import com.lin.repopilot.security.CurrentUser;
import com.lin.repopilot.service.KnowledgeService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Phase 11 knowledge endpoints. Management list can show DRAFT entries for human editing; the
 * similar-knowledge and published-search endpoints only ever return PUBLISHED entries. Knowledge
 * is reference material only and is never wired into investigation evidence or prompts.
 */
@RestController
public class KnowledgeController {

    private final KnowledgeService knowledgeService;

    public KnowledgeController(KnowledgeService knowledgeService) {
        this.knowledgeService = knowledgeService;
    }

    @PostMapping("/api/tickets/{ticketId}/knowledge-draft")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<KnowledgeEntryView> ensureDraft(@PathVariable Long ticketId) {
        return ApiResponse.ok(knowledgeService.ensureDraftFromResolvedTicket(ticketId));
    }

    @GetMapping("/api/tickets/{ticketId}/similar-knowledge")
    public ApiResponse<SimilarKnowledgeView> similar(@PathVariable Long ticketId,
            @RequestParam(name = "limit", defaultValue = "5") int limit) {
        return ApiResponse.ok(knowledgeService.similarForTicket(ticketId, limit));
    }

    @GetMapping("/api/knowledge-entries")
    public ApiResponse<PageView<KnowledgeEntryView>> list(
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "repositoryId", required = false) Long repositoryId,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(knowledgeService.listManagement(status, repositoryId, keyword, page, size));
    }

    @GetMapping("/api/knowledge-entries/search")
    public ApiResponse<KnowledgeSearchResultView> search(
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "errorFingerprint", required = false) String errorFingerprint,
            @RequestParam(name = "repositoryId", required = false) Long repositoryId,
            @RequestParam(name = "limit", defaultValue = "5") int limit) {
        return ApiResponse.ok(knowledgeService.searchPublished(keyword, errorFingerprint, repositoryId, limit));
    }

    @GetMapping("/api/knowledge-entries/{id:[0-9]+}")
    public ApiResponse<KnowledgeEntryView> detail(@PathVariable Long id) {
        return ApiResponse.ok(knowledgeService.getById(id));
    }

    @PutMapping("/api/knowledge-entries/{id:[0-9]+}")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<KnowledgeEntryView> update(@PathVariable Long id,
            @RequestBody(required = false) UpdateKnowledgeRequest request) {
        UpdateKnowledgeRequest resolved = request == null ? null
                : new UpdateKnowledgeRequest(request.title(), request.rootCause(), request.fixSummary(),
                        request.verificationSummary(), CurrentUser.resolve(request.editedBy()),
                        request.lockVersion());
        return ApiResponse.ok(knowledgeService.updateDraft(id, resolved));
    }

    @PostMapping("/api/knowledge-entries/{id:[0-9]+}/publish")
    @PreAuthorize("hasAnyRole('REVIEWER','ADMIN')")
    public ApiResponse<KnowledgeEntryView> publish(@PathVariable Long id,
            @RequestBody(required = false) PublishKnowledgeRequest request) {
        PublishKnowledgeRequest resolved = request == null ? null
                : new PublishKnowledgeRequest(CurrentUser.resolve(request.operator()), request.lockVersion());
        return ApiResponse.ok(knowledgeService.publish(id, resolved));
    }
}
