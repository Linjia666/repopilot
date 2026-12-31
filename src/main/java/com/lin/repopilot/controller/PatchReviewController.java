package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.PatchDeliveryRequest;
import com.lin.repopilot.model.dto.PatchDeliveryView;
import com.lin.repopilot.model.dto.PatchDownload;
import com.lin.repopilot.model.dto.PatchReviewRequest;
import com.lin.repopilot.model.dto.PatchReviewView;
import com.lin.repopilot.model.dto.TicketPatchReviewView;
import com.lin.repopilot.service.PatchDeliveryService;
import com.lin.repopilot.security.CurrentUser;
import com.lin.repopilot.service.PatchReviewService;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * G2 patch review and G3 delivery endpoints. Patch/validation rows are always resolved on the
 * server; clients only submit the decision/reviewer/reason or deliveredBy identifier. The old
 * /api/investigations/{id}/patch/download endpoint is intentionally left unchanged.
 */
@RestController
@RequestMapping("/api/tickets/{id}")
public class PatchReviewController {

    private static final MediaType PATCH_MEDIA_TYPE = MediaType.parseMediaType("text/x-diff; charset=UTF-8");

    private final PatchReviewService reviewService;
    private final PatchDeliveryService deliveryService;

    public PatchReviewController(PatchReviewService reviewService, PatchDeliveryService deliveryService) {
        this.reviewService = reviewService;
        this.deliveryService = deliveryService;
    }

    @GetMapping("/patch-review")
    public ApiResponse<TicketPatchReviewView> overview(@PathVariable Long id) {
        return ApiResponse.ok(reviewService.getOverview(id));
    }

    @GetMapping("/patch-review/{reviewId}")
    public ApiResponse<PatchReviewView> reviewDetail(@PathVariable Long id, @PathVariable Long reviewId) {
        return ApiResponse.ok(reviewService.getReview(id, reviewId));
    }

    @PostMapping("/patch-review")
    @PreAuthorize("hasAnyRole('REVIEWER','ADMIN')")
    public ApiResponse<TicketPatchReviewView> review(
            @PathVariable Long id,
            @RequestBody(required = false) PatchReviewRequest request) {
        PatchReviewRequest resolved = request == null ? null
                : new PatchReviewRequest(request.decision(), CurrentUser.resolve(request.reviewer()), request.reason());
        return ApiResponse.ok(reviewService.review(id, resolved));
    }

    @GetMapping("/patch-delivery")
    public ApiResponse<PatchDeliveryView> delivery(@PathVariable Long id) {
        return ApiResponse.ok(deliveryService.getLatestDelivery(id));
    }

    @PostMapping("/patch-delivery")
    @PreAuthorize("hasAnyRole('REVIEWER','ADMIN')")
    public ApiResponse<TicketPatchReviewView> deliver(
            @PathVariable Long id,
            @RequestBody(required = false) PatchDeliveryRequest request) {
        PatchDeliveryRequest resolved = request == null ? null
                : new PatchDeliveryRequest(CurrentUser.resolve(request.deliveredBy()));
        return ApiResponse.ok(deliveryService.deliver(id, resolved));
    }

    @GetMapping("/patch-delivery/download")
    public ResponseEntity<byte[]> download(@PathVariable Long id) {
        PatchDownload download = deliveryService.download(id);
        byte[] body = download.diffText().getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .contentType(PATCH_MEDIA_TYPE)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + download.filename() + "\"")
                .contentLength(body.length)
                .body(body);
    }
}
