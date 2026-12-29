package com.lin.repopilot.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.common.GlobalExceptionHandler;
import com.lin.repopilot.model.dto.BatchIngestResultView;
import com.lin.repopilot.model.dto.RuntimeEvidenceBundleView;
import com.lin.repopilot.service.RuntimeEvidenceService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class RuntimeControllerTest {

    private RuntimeEvidenceService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(RuntimeEvidenceService.class);
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mockMvc = MockMvcBuilders.standaloneSetup(new RuntimeController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .build();
    }

    @Test
    void ingestEndpointsFailClosedWhenTokenMissingOrWrong() throws Exception {
        when(service.ingestLogs(eq("wrong"), any())).thenThrow(
                new BizException(ErrorCode.EVENT_AUTH_FAILED, "事件接入鉴权失败"));
        when(service.ingestLogs(eq(null), any())).thenThrow(
                new BizException(ErrorCode.INGEST_NOT_CONFIGURED, "未配置"));
        String body = "{\"serviceName\":\"mall-pay\",\"entries\":[]}";
        mockMvc.perform(post("/api/runtime/logs").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("INGEST_NOT_CONFIGURED"));
        mockMvc.perform(post("/api/runtime/logs").header("X-Ingest-Token", "wrong")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("EVENT_AUTH_FAILED"));
    }

    @Test
    void ingestAndQueryEndpointsReturnBoundedResults() throws Exception {
        when(service.ingestLogs(eq("tok"), any())).thenReturn(new BatchIngestResultView(1, 0, 0, 1, List.of()));
        when(service.queryLogs(eq("trace-1"), any(), any(), any(), any(), eq(50)))
                .thenReturn(new com.lin.repopilot.model.dto.RuntimeQueryResultView<>(
                        "runtime_log_entry", 50, false, "2026-12-28 10:00:00", List.of()));
        mockMvc.perform(post("/api/runtime/logs").header("X-Ingest-Token", "tok")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"serviceName\":\"mall-pay\",\"entries\":[{\"logId\":\"l-1\","
                                + "\"level\":\"INFO\",\"message\":\"ok\"}]}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.accepted").value(1));
        mockMvc.perform(get("/api/runtime/logs").param("traceId", "trace-1").param("limit", "50"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.source").value("runtime_log_entry"));
        verify(service).queryLogs(eq("trace-1"), any(), any(), any(), any(), eq(50));
    }

    @Test
    void investigationAndTicketRuntimeEvidenceEndpointsExposePartition() throws Exception {
        RuntimeEvidenceBundleView bundle = new RuntimeEvidenceBundleView(55L, 17L, "trace-1",
                List.of(), List.of(), List.of(), List.of(), "2026-12-28 10:00:00");
        when(service.getRuntimeEvidenceForTask(55L)).thenReturn(bundle);
        when(service.getRuntimeEvidenceForTicket(17L)).thenReturn(bundle);
        mockMvc.perform(get("/api/investigations/55/runtime-evidence"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskId").value(55));
        mockMvc.perform(get("/api/tickets/17/runtime-evidence"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ticketId").value(17));
    }
}
