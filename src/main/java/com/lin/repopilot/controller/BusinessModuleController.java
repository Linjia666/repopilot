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
import com.lin.repopilot.security.CurrentUser;
import com.lin.repopilot.service.BusinessModuleImportService;
import com.lin.repopilot.service.BusinessModuleService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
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
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ResponseEntity<ApiResponse<BusinessModuleDetailView>> create(
            @PathVariable Long repositoryId,
            @RequestBody(required = false) BusinessModuleCreateRequest request) {
        BusinessModuleCreateRequest resolved = request == null ? null
                : new BusinessModuleCreateRequest(request.name(), request.summary(), request.description(),
                        request.owner(), CurrentUser.resolve(request.operator()));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(moduleService.createModule(repositoryId, resolved)));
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
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<BusinessModuleImportReportView> importModules(
            @PathVariable Long repositoryId,
            @RequestBody(required = false) BusinessModuleImportRequest request) {
        BusinessModuleImportRequest resolved = request == null ? null
                : new BusinessModuleImportRequest(CurrentUser.resolve(request.operator()), request.modules());
        return ApiResponse.ok(importService.importModules(repositoryId, resolved));
    }

    @GetMapping("/api/business-modules/{id}")
    public ApiResponse<BusinessModuleDetailView> detail(@PathVariable Long id) {
        return ApiResponse.ok(moduleService.getModule(id));
    }

    @PutMapping("/api/business-modules/{id}")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<BusinessModuleDetailView> update(
            @PathVariable Long id,
            @RequestBody(required = false) BusinessModuleUpdateRequest request) {
        BusinessModuleUpdateRequest resolved = request == null ? null
                : new BusinessModuleUpdateRequest(request.name(), request.summary(), request.description(),
                        request.owner(), CurrentUser.resolve(request.operator()), request.lockVersion());
        return ApiResponse.ok(moduleService.updateModule(id, resolved));
    }

    @DeleteMapping("/api/business-modules/{id}")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<Void> delete(@PathVariable Long id,
                                    @RequestParam(name = "operator", required = false) String operator) {
        moduleService.deleteModule(id, CurrentUser.resolve(operator));
        return ApiResponse.ok(null);
    }

    @PostMapping("/api/business-modules/{id}/revalidate")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<BusinessModuleDetailView> revalidate(@PathVariable Long id) {
        return ApiResponse.ok(moduleService.revalidateModule(id));
    }

    @PostMapping("/api/business-modules/{id}/assets")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ResponseEntity<ApiResponse<BusinessAssetView>> addAsset(
            @PathVariable Long id,
            @RequestBody(required = false) BusinessAssetRequest request) {
        BusinessAssetRequest resolved = request == null ? null
                : new BusinessAssetRequest(request.assetType(), request.name(), request.identifier(),
                        request.detail(), request.url(), CurrentUser.resolve(request.operator()));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(moduleService.addAsset(id, resolved)));
    }

    @PutMapping("/api/business-modules/{id}/assets/{assetId}")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<BusinessAssetView> updateAsset(
            @PathVariable Long id, @PathVariable Long assetId,
            @RequestBody(required = false) BusinessAssetRequest request) {
        BusinessAssetRequest resolved = request == null ? null
                : new BusinessAssetRequest(request.assetType(), request.name(), request.identifier(),
                        request.detail(), request.url(), CurrentUser.resolve(request.operator()));
        return ApiResponse.ok(moduleService.updateAsset(id, assetId, resolved));
    }

    @DeleteMapping("/api/business-modules/{id}/assets/{assetId}")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<Void> deleteAsset(@PathVariable Long id, @PathVariable Long assetId,
                                         @RequestParam(name = "operator", required = false) String operator) {
        moduleService.deleteAsset(id, assetId, CurrentUser.resolve(operator));
        return ApiResponse.ok(null);
    }

    @PostMapping("/api/business-modules/{id}/code-refs")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ResponseEntity<ApiResponse<BusinessCodeRefView>> addCodeRef(
            @PathVariable Long id,
            @RequestBody(required = false) BusinessCodeRefRequest request) {
        BusinessCodeRefRequest resolved = request == null ? null
                : new BusinessCodeRefRequest(request.filePath(), request.qualifiedName(),
                        CurrentUser.resolve(request.operator()));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(moduleService.addCodeRef(id, resolved)));
    }

    @PutMapping("/api/business-modules/{id}/code-refs/{refId}")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<BusinessCodeRefView> updateCodeRef(
            @PathVariable Long id, @PathVariable Long refId,
            @RequestBody(required = false) BusinessCodeRefRequest request) {
        BusinessCodeRefRequest resolved = request == null ? null
                : new BusinessCodeRefRequest(request.filePath(), request.qualifiedName(),
                        CurrentUser.resolve(request.operator()));
        return ApiResponse.ok(moduleService.updateCodeRef(id, refId, resolved));
    }

    @DeleteMapping("/api/business-modules/{id}/code-refs/{refId}")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<Void> deleteCodeRef(@PathVariable Long id, @PathVariable Long refId,
                                           @RequestParam(name = "operator", required = false) String operator) {
        moduleService.deleteCodeRef(id, refId, CurrentUser.resolve(operator));
        return ApiResponse.ok(null);
    }
}
