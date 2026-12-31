package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.model.dto.EventDetailView;
import com.lin.repopilot.model.dto.EventServiceMappingView;
import com.lin.repopilot.model.dto.EventSummaryView;
import com.lin.repopilot.model.dto.IngestEventRequest;
import com.lin.repopilot.model.dto.IngestEventResultView;
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.model.dto.UpsertEventServiceMappingRequest;
import com.lin.repopilot.model.entity.EventServiceMapping;
import com.lin.repopilot.mapper.EventServiceMappingMapper;
import com.lin.repopilot.security.CurrentUser;
import com.lin.repopilot.service.EventIngestAuth;
import com.lin.repopilot.service.EventIngestService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Phase 13 event ingestion API. Ingest is fail-closed on X-Ingest-Token and never calls an LLM. */
@RestController
public class EventController {

    private final EventIngestService eventService;
    private final EventIngestAuth auth;
    private final EventServiceMappingMapper mappingMapper;

    public EventController(EventIngestService eventService, EventIngestAuth auth,
                           EventServiceMappingMapper mappingMapper) {
        this.eventService = eventService;
        this.auth = auth;
        this.mappingMapper = mappingMapper;
    }

    @PostMapping("/api/events")
    public ResponseEntity<ApiResponse<IngestEventResultView>> ingest(
            @RequestHeader(name = "X-Ingest-Token", required = false) String token,
            @RequestBody(required = false) IngestEventRequest request) {
        auth.require(token);
        IngestEventResultView result = eventService.ingest(request);
        HttpStatus status = result.duplicated() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(ApiResponse.ok(result));
    }

    @GetMapping("/api/events")
    public ApiResponse<PageView<EventSummaryView>> list(
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "serviceName", required = false) String serviceName,
            @RequestParam(name = "severity", required = false) String severity,
            @RequestParam(name = "ticketId", required = false) Long ticketId,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(eventService.listEvents(status, serviceName, severity, ticketId, keyword, page, size));
    }

    @GetMapping("/api/events/{id:[0-9]+}")
    public ApiResponse<EventDetailView> detail(@PathVariable Long id) {
        return ApiResponse.ok(eventService.getEvent(id));
    }

    @PostMapping("/api/events/{id:[0-9]+}/retry")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<EventDetailView> retry(@PathVariable Long id) {
        return ApiResponse.ok(eventService.retry(id));
    }

    @GetMapping("/api/events/service-mappings")
    public ApiResponse<List<EventServiceMappingView>> listMappings() {
        return ApiResponse.ok(eventService.listMappings());
    }

    @PostMapping("/api/events/service-mappings")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<EventServiceMappingView> createMapping(
            @RequestBody(required = false) UpsertEventServiceMappingRequest request) {
        UpsertEventServiceMappingRequest resolved = request == null ? null
                : new UpsertEventServiceMappingRequest(request.serviceName(), request.repositoryId(),
                        request.snapshotId(), CurrentUser.resolve(request.operator()), request.enabled());
        return ApiResponse.ok(eventService.upsertMapping(resolved));
    }

    @PutMapping("/api/events/service-mappings/{id:[0-9]+}")
    @PreAuthorize("hasAnyRole('OPERATOR','ADMIN')")
    public ApiResponse<EventServiceMappingView> updateMapping(
            @PathVariable Long id, @RequestBody(required = false) UpsertEventServiceMappingRequest request) {
        EventServiceMapping existing = mappingMapper.findById(id);
        if (existing == null) {
            throw new BizException(ErrorCode.EVENT_SERVICE_MAPPING_NOT_FOUND, "服务映射不存在");
        }
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_PARAMETER, "请求体不能为空");
        }
        if (request.serviceName() != null && !request.serviceName().isBlank()
                && !existing.getServiceName().equals(request.serviceName().trim())) {
            throw new BizException(ErrorCode.INVALID_PARAMETER, "不能修改已登记的服务名");
        }
        UpsertEventServiceMappingRequest resolved = new UpsertEventServiceMappingRequest(
                existing.getServiceName(), request.repositoryId(), request.snapshotId(),
                CurrentUser.resolve(request.operator()), request.enabled());
        return ApiResponse.ok(eventService.upsertMapping(resolved));
    }
}
