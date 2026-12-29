package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.BatchIngestResultView;
import com.lin.repopilot.model.dto.IngestRuntimeLogRequest;
import com.lin.repopilot.model.dto.IngestRuntimeRecordRequest;
import com.lin.repopilot.model.dto.RuntimeBusinessRecordView;
import com.lin.repopilot.model.dto.RuntimeEvidenceBundleView;
import com.lin.repopilot.model.dto.RuntimeLogView;
import com.lin.repopilot.model.dto.RuntimePullRequest;
import com.lin.repopilot.model.dto.RuntimeQueryResultView;
import com.lin.repopilot.service.RuntimeEvidenceService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Phase 14 runtime evidence API. Ingestion is fail-closed on X-Ingest-Token; reads are bounded. */
@RestController
public class RuntimeController {

    private final RuntimeEvidenceService service;

    public RuntimeController(RuntimeEvidenceService service) {
        this.service = service;
    }

    @PostMapping("/api/runtime/logs")
    public ResponseEntity<ApiResponse<BatchIngestResultView>> ingestLogs(
            @RequestHeader(name = "X-Ingest-Token", required = false) String token,
            @RequestBody(required = false) IngestRuntimeLogRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(service.ingestLogs(token, request)));
    }

    @PostMapping("/api/runtime/business-records")
    public ResponseEntity<ApiResponse<BatchIngestResultView>> ingestBusinessRecords(
            @RequestHeader(name = "X-Ingest-Token", required = false) String token,
            @RequestBody(required = false) IngestRuntimeRecordRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(service.ingestBusinessRecords(token, request)));
    }

    @PostMapping("/api/runtime/pull")
    public ResponseEntity<ApiResponse<BatchIngestResultView>> pullOrderSnapshot(
            @RequestHeader(name = "X-Ingest-Token", required = false) String token,
            @RequestBody(required = false) RuntimePullRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(service.pullOrderSnapshot(token, request)));
    }

    @GetMapping("/api/runtime/logs")
    public ApiResponse<RuntimeQueryResultView<RuntimeLogView>> queryLogs(
            @RequestParam(name = "traceId", required = false) String traceId,
            @RequestParam(name = "serviceName", required = false) String serviceName,
            @RequestParam(name = "level", required = false) String level,
            @RequestParam(name = "from", required = false) String from,
            @RequestParam(name = "to", required = false) String to,
            @RequestParam(name = "limit", required = false) Integer limit) {
        return ApiResponse.ok(service.queryLogs(traceId, serviceName, level, from, to, limit));
    }

    @GetMapping("/api/runtime/business-records")
    public ApiResponse<RuntimeQueryResultView<RuntimeBusinessRecordView>> queryBusinessRecords(
            @RequestParam(name = "serviceName", required = false) String serviceName,
            @RequestParam(name = "recordType", required = false) String recordType,
            @RequestParam(name = "recordKey", required = false) String recordKey,
            @RequestParam(name = "traceId", required = false) String traceId,
            @RequestParam(name = "limit", required = false) Integer limit) {
        return ApiResponse.ok(service.queryBusinessRecords(serviceName, recordType, recordKey, traceId, limit));
    }

    @GetMapping("/api/investigations/{id:[0-9]+}/runtime-evidence")
    public ApiResponse<RuntimeEvidenceBundleView> taskRuntimeEvidence(@PathVariable Long id) {
        return ApiResponse.ok(service.getRuntimeEvidenceForTask(id));
    }

    @GetMapping("/api/tickets/{id:[0-9]+}/runtime-evidence")
    public ApiResponse<RuntimeEvidenceBundleView> ticketRuntimeEvidence(@PathVariable Long id) {
        return ApiResponse.ok(service.getRuntimeEvidenceForTicket(id));
    }
}
