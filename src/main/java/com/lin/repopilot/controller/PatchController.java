package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.PatchDownload;
import com.lin.repopilot.model.dto.PatchSuggestionSummaryView;
import com.lin.repopilot.model.dto.PatchSuggestionView;
import com.lin.repopilot.model.dto.SandboxValidationView;
import com.lin.repopilot.service.PatchGenerationService;
import com.lin.repopilot.service.PatchValidationService;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Patch suggestion API. Only CONCLUDED investigation tasks can generate patches; generation is
 * asynchronous (202 + polling). Downloads always use a server generated file name and return the
 * stored unified diff text as-is.
 */
@RestController
@RequestMapping("/api/investigations/{id}")
public class PatchController {

    private static final MediaType PATCH_MEDIA_TYPE = MediaType.parseMediaType("text/x-diff; charset=UTF-8");

    private final PatchGenerationService patchService;
    private final PatchValidationService validationService;

    public PatchController(PatchGenerationService patchService, PatchValidationService validationService) {
        this.patchService = patchService;
        this.validationService = validationService;
    }

    @PostMapping("/patch")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ResponseEntity<ApiResponse<PatchSuggestionView>> generate(@PathVariable Long id) {
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.ok(patchService.startGeneration(id)));
    }

    @GetMapping("/patch")
    public ApiResponse<PatchSuggestionView> latest(
            @PathVariable Long id,
            @RequestParam(name = "version", required = false) Integer version) {
        return ApiResponse.ok(patchService.getLatest(id, version));
    }

    @GetMapping("/patches")
    public ApiResponse<List<PatchSuggestionSummaryView>> versions(@PathVariable Long id) {
        return ApiResponse.ok(patchService.listVersions(id));
    }

    @GetMapping("/patch/download")
    public ResponseEntity<byte[]> download(
            @PathVariable Long id,
            @RequestParam(name = "version", required = false) Integer version) {
        PatchDownload download = patchService.download(id, version);
        byte[] body = download.diffText().getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .contentType(PATCH_MEDIA_TYPE)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + download.filename() + "\"")
                .contentLength(body.length)
                .body(body);
    }

    @PostMapping("/patch/validate")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ResponseEntity<ApiResponse<SandboxValidationView>> validate(
            @PathVariable Long id,
            @RequestParam(name = "version", required = false) Integer version) {
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.ok(validationService.startValidation(id, version)));
    }

    @GetMapping("/patch/validation")
    public ApiResponse<SandboxValidationView> validation(
            @PathVariable Long id,
            @RequestParam(name = "version", required = false) Integer version) {
        return ApiResponse.ok(validationService.getLatest(id, version));
    }
}
