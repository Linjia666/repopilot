package com.lin.repopilot.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.common.GlobalExceptionHandler;
import com.lin.repopilot.mapper.EventServiceMappingMapper;
import com.lin.repopilot.model.dto.EventDetailView;
import com.lin.repopilot.model.dto.EventServiceMappingView;
import com.lin.repopilot.model.dto.EventSummaryView;
import com.lin.repopilot.model.dto.IngestEventResultView;
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.model.entity.EventServiceMapping;
import com.lin.repopilot.service.EventIngestAuth;
import com.lin.repopilot.service.EventIngestService;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class EventControllerTest {

    private EventIngestService service;
    private EventIngestAuth auth;
    private EventServiceMappingMapper mappingMapper;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(EventIngestService.class);
        auth = mock(EventIngestAuth.class);
        mappingMapper = mock(EventServiceMappingMapper.class);
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mockMvc = MockMvcBuilders.standaloneSetup(new EventController(service, auth, mappingMapper))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .build();
    }

    private static final String BODY = "{\"eventId\":\"evt-1\",\"serviceName\":\"mall-pay\","
            + "\"severity\":\"ERROR\",\"eventType\":\"ANOMALY\",\"errorType\":\"DUPLICATE_CREDIT\"}";

    @Test
    void ingestReturns201WhenCreated() throws Exception {
        when(service.ingest(any())).thenReturn(new IngestEventResultView(1L, "evt-1",
                "TICKET_CREATED", false, 9L, "BUG-20261227-0002", null, 1, "fp", "规则命中", false));
        mockMvc.perform(post("/api/events").header("X-Ingest-Token", "tok")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.ticketId").value(9))
                .andExpect(jsonPath("$.data.duplicated").value(false));
        verify(auth).require("tok");
    }

    @Test
    void ingestReturns200WhenDuplicated() throws Exception {
        when(service.ingest(any())).thenReturn(new IngestEventResultView(1L, "evt-1",
                "TICKET_CREATED", true, 9L, "BUG-20261227-0002", null, 1, "fp", "幂等", false));
        mockMvc.perform(post("/api/events").header("X-Ingest-Token", "tok")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.duplicated").value(true));
    }

    @Test
    void authFailureReturns401() throws Exception {
        org.mockito.Mockito.doThrow(new BizException(ErrorCode.EVENT_AUTH_FAILED, "事件接入鉴权失败"))
                .when(auth).require(any());
        mockMvc.perform(post("/api/events").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("EVENT_AUTH_FAILED"));
    }

    @Test
    void missingTokenConfigurationReturns503() throws Exception {
        org.mockito.Mockito.doThrow(new BizException(ErrorCode.INGEST_NOT_CONFIGURED, "未配置 token"))
                .when(auth).require(any());
        mockMvc.perform(post("/api/events").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("INGEST_NOT_CONFIGURED"));
    }

    @Test
    void payloadConflictReturns409() throws Exception {
        when(service.ingest(any())).thenThrow(new BizException(ErrorCode.EVENT_PAYLOAD_CONFLICT, "冲突"));
        mockMvc.perform(post("/api/events").header("X-Ingest-Token", "tok")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EVENT_PAYLOAD_CONFLICT"));
    }

    @Test
    void listReturnsPage() throws Exception {
        when(service.listEvents(any(), any(), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(PageView.of(List.of(new EventSummaryView(1L, "evt-1", "mall-pay", "ERROR",
                        "ANOMALY", "DUP", "fp", "tr-1", "TICKET_CREATED", "规则命中", 1, null, 9L,
                        false, LocalDateTime.now())), 1, 1, 20));
        mockMvc.perform(get("/api/events").param("status", "TICKET_CREATED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].eventId").value("evt-1"));
    }

    @Test
    void detailAndRetryWork() throws Exception {
        when(service.getEvent(1L)).thenReturn(detail("TICKET_CREATED"));
        when(service.retry(1L)).thenReturn(detail("TICKET_CREATED"));
        mockMvc.perform(get("/api/events/1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.eventId").value("evt-1"));
        mockMvc.perform(post("/api/events/1/retry")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("TICKET_CREATED"));
    }

    @Test
    void missingEventReturns404() throws Exception {
        when(service.getEvent(99L)).thenThrow(new BizException(ErrorCode.EVENT_NOT_FOUND, "事件不存在"));
        mockMvc.perform(get("/api/events/99")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("EVENT_NOT_FOUND"));
    }

    @Test
    void mappingsCrud() throws Exception {
        EventServiceMappingView view = new EventServiceMappingView(1L, "mall-pay", 13L,
                "fixture/mall-pay", 13L, "fbb2f22", true, "alice", "alice",
                LocalDateTime.now(), LocalDateTime.now());
        when(service.listMappings()).thenReturn(List.of(view));
        when(service.upsertMapping(any())).thenReturn(view);
        EventServiceMapping entity = new EventServiceMapping();
        entity.setId(1L);
        entity.setServiceName("mall-pay");
        when(mappingMapper.findById(1L)).thenReturn(entity);
        mockMvc.perform(get("/api/events/service-mappings")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].serviceName").value("mall-pay"));
        mockMvc.perform(post("/api/events/service-mappings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"serviceName\":\"mall-pay\",\"repositoryId\":13,\"snapshotId\":13,\"operator\":\"alice\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.repositoryId").value(13));
        mockMvc.perform(put("/api/events/service-mappings/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"repositoryId\":13,\"snapshotId\":13,\"operator\":\"alice\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.serviceName").value("mall-pay"));
    }

    @Test
    void updateMappingRejectsServiceNameChange() throws Exception {
        EventServiceMapping entity = new EventServiceMapping();
        entity.setId(1L);
        entity.setServiceName("mall-pay");
        when(mappingMapper.findById(1L)).thenReturn(entity);
        mockMvc.perform(put("/api/events/service-mappings/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"serviceName\":\"other\",\"repositoryId\":13,\"operator\":\"alice\"}"))
                .andExpect(status().isBadRequest());
    }

    private static EventDetailView detail(String status) {
        return new EventDetailView(1L, "evt-1", "hash", "mall-pay", "ERROR", "ANOMALY",
                "DUP", "N-1001", "fp", "ANOMALY", "mk", "tr-1", "PROD", LocalDateTime.now(), "title", "desc", null,
                "{}", false, status, "reason", null, 9L, 1, 0, null, null,
                LocalDateTime.now(), LocalDateTime.now());
    }
}
