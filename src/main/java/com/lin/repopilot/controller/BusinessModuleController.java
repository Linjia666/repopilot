package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.BusinessAssetRequest;
import com.lin.repopilot.model.dto.BusinessAssetView;
import com.lin.repopilot.model.dto.BusinessCodeRefRequest;
import com.lin.repopilot.model.dto.BusinessCodeRefView;
import com.lin.repopilot.model.dto.BusinessModuleCreateRequest;
import com.lin.repopilot.model.dto.BusinessModuleDetailView;
import com.lin.repopilot.model.dto.BusinessModuleImportReportView;
import com.lin.repopilot.model.dto.BusinessModuleImportRequest;
import com.lin.repopilot.model.dto.BusinessModuleSummaryView;
import com.lin.repopilot.model.dto.BusinessModuleUpdateRequest;
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.service.BusinessModuleImportService;
import com.lin.repopilot.service.BusinessModuleService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BusinessModuleController {

    private final BusinessModuleService moduleService;
    private final BusinessModuleImportService importService;

    public BusinessModuleController(BusinessModuleService moduleService,
                                    BusinessModuleImportService importService) {
        this.moduleService = moduleService;
        this.importService = importService;
    }

    @PostMapping("/api/repositories/{repositoryId}/business-modules")
    public ResponseEntity<ApiResponse<BusinessModuleDetailView>> create(
            @PathVariable Long repositoryId,
            @RequestBody(required = false) BusinessModuleCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(moduleService.createModule(repositoryId, request)));
    }

    @GetMapping("/api/repositories/{repositoryId}/business-modules")
    public ApiResponse<PageView<BusinessModuleSummaryView>> list(
            @PathVariable Long repositoryId,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(moduleService.listModules(repositoryId, keyword, page, size));
    }

    @PostMapping("/api/repositories/{repositoryId}/business-modules/import")
    public ApiResponse<BusinessModuleImportReportView> importModules(
            @PathVariable Long repositoryId,
            @RequestBody(required = false) BusinessModuleImportRequest request) {
        return ApiResponse.ok(importService.importModules(repositoryId, request));
    }

    @GetMapping("/api/business-modules/{id}")
    public ApiResponse<BusinessModuleDetailView> detail(@PathVariable Long id) {
        return ApiResponse.ok(moduleService.getModule(id));
    }

    @PutMapping("/api/business-modules/{id}")
    public ApiResponse<BusinessModuleDetailView> update(
            @PathVariable Long id,
            @RequestBody(required = false) BusinessModuleUpdateRequest request) {
        return ApiResponse.ok(moduleService.updateModule(id, request));
    }

    @DeleteMapping("/api/business-modules/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id,
                                    @RequestParam(name = "operator", required = false) String operator) {
        moduleService.deleteModule(id, operator);
        return ApiResponse.ok(null);
    }

    @PostMapping("/api/business-modules/{id}/revalidate")
    public ApiResponse<BusinessModuleDetailView> revalidate(@PathVariable Long id) {
        return ApiResponse.ok(moduleService.revalidateModule(id));
    }

    @PostMapping("/api/business-modules/{id}/assets")
    public ResponseEntity<ApiResponse<BusinessAssetView>> addAsset(
            @PathVariable Long id,
            @RequestBody(required = false) BusinessAssetRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(moduleService.addAsset(id, request)));
    }

    @PutMapping("/api/business-modules/{id}/assets/{assetId}")
    public ApiResponse<BusinessAssetView> updateAsset(
            @PathVariable Long id, @PathVariable Long assetId,
            @RequestBody(required = false) BusinessAssetRequest request) {
        return ApiResponse.ok(moduleService.updateAsset(id, assetId, request));
    }

    @DeleteMapping("/api/business-modules/{id}/assets/{assetId}")
    public ApiResponse<Void> deleteAsset(@PathVariable Long id, @PathVariable Long assetId,
                                         @RequestParam(name = "operator", required = false) String operator) {
        moduleService.deleteAsset(id, assetId, operator);
        return ApiResponse.ok(null);
    }

    @PostMapping("/api/business-modules/{id}/code-refs")
    public ResponseEntity<ApiResponse<BusinessCodeRefView>> addCodeRef(
            @PathVariable Long id,
            @RequestBody(required = false) BusinessCodeRefRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(moduleService.addCodeRef(id, request)));
    }

    @PutMapping("/api/business-modules/{id}/code-refs/{refId}")
    public ApiResponse<BusinessCodeRefView> updateCodeRef(
            @PathVariable Long id, @PathVariable Long refId,
            @RequestBody(required = false) BusinessCodeRefRequest request) {
        return ApiResponse.ok(moduleService.updateCodeRef(id, refId, request));
    }

    @DeleteMapping("/api/business-modules/{id}/code-refs/{refId}")
    public ApiResponse<Void> deleteCodeRef(@PathVariable Long id, @PathVariable Long refId,
                                           @RequestParam(name = "operator", required = false) String operator) {
        moduleService.deleteCodeRef(id, refId, operator);
        return ApiResponse.ok(null);
    }
}
