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
import com.lin.repopilot.model.dto.ImpactAnalysisView;
import com.lin.repopilot.model.dto.ImpactItemView;
import com.lin.repopilot.model.dto.ImpactOperatorRequest;
import com.lin.repopilot.service.ImpactAnalysisService;
import com.lin.repopilot.service.ImpactInferenceService;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ImpactAnalysisControllerTest {

    private ImpactAnalysisService analysisService;
    private ImpactInferenceService inferenceService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        analysisService = mock(ImpactAnalysisService.class);
        inferenceService = mock(ImpactInferenceService.class);
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mockMvc = MockMvcBuilders.standaloneSetup(new ImpactAnalysisController(analysisService, inferenceService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .build();
    }

    @Test
    void generateStaticReturns201AndPassesOperator() throws Exception {
        when(analysisService.generateStatic(eq(1L), any())).thenReturn(view("NOT_REQUESTED", 0, 0));

        mockMvc.perform(post("/api/tickets/1/impact-analysis")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operator\":\"taylor\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.id").value(500))
                .andExpect(jsonPath("$.data.staticCount").value(2))
                .andExpect(jsonPath("$.data.items[0].category").value("UPSTREAM"))
                .andExpect(jsonPath("$.data.items[0].evidenceIndexJobId").value(12));

        ArgumentCaptor<ImpactOperatorRequest> captor = ArgumentCaptor.forClass(ImpactOperatorRequest.class);
        verify(analysisService).generateStatic(eq(1L), captor.capture());
        org.junit.jupiter.api.Assertions.assertEquals("taylor", captor.getValue().operator());
    }

    @Test
    void getLatestAndByIdReturnViewsAndMapNotFound() throws Exception {
        when(analysisService.getLatestForTicket(1L)).thenReturn(view("NOT_REQUESTED", 0, 0));
        when(analysisService.getLatestForTicket(2L))
                .thenThrow(new BizException(ErrorCode.TICKET_NOT_FOUND, "工单不存在"));
        when(analysisService.getLatestForTicket(3L))
                .thenThrow(new BizException(ErrorCode.IMPACT_ANALYSIS_NOT_FOUND, "尚未生成影响分析"));
        when(analysisService.getAnalysisView(500L)).thenReturn(view("READY", 1, 0));
        when(analysisService.getAnalysisView(999L))
                .thenThrow(new BizException(ErrorCode.IMPACT_ANALYSIS_NOT_FOUND, "影响分析不存在"));

        mockMvc.perform(get("/api/tickets/1/impact-analysis"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(500));
        mockMvc.perform(get("/api/tickets/2/impact-analysis"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TICKET_NOT_FOUND"));
        mockMvc.perform(get("/api/tickets/3/impact-analysis"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IMPACT_ANALYSIS_NOT_FOUND"));
        mockMvc.perform(get("/api/impact-analyses/500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.inferenceStatus").value("READY"));
        mockMvc.perform(get("/api/impact-analyses/999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IMPACT_ANALYSIS_NOT_FOUND"));
    }

    @Test
    void inferenceReturns202WhenConfiguredAnd200WhenSkipped() throws Exception {
        when(inferenceService.requestInference(eq(500L), any()))
                .thenReturn(new ImpactInferenceService.InferenceResult(true, view("PENDING", 0, 0)));
        when(inferenceService.requestInference(eq(501L), any()))
                .thenReturn(new ImpactInferenceService.InferenceResult(false, view("SKIPPED_NO_LLM", 0, 0)));

        mockMvc.perform(post("/api/impact-analyses/500/inference")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operator\":\"taylor\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.inferenceStatus").value("PENDING"));
        mockMvc.perform(post("/api/impact-analyses/501/inference")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operator\":\"taylor\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.inferenceStatus").value("SKIPPED_NO_LLM"));

        ArgumentCaptor<ImpactOperatorRequest> captor = ArgumentCaptor.forClass(ImpactOperatorRequest.class);
        verify(inferenceService, org.mockito.Mockito.times(2)).requestInference(any(), captor.capture());
        org.junit.jupiter.api.Assertions.assertEquals("taylor", captor.getAllValues().get(0).operator());
    }

    @Test
    void inferenceMapsMissingAnalysisAndInvalidJson() throws Exception {
        when(inferenceService.requestInference(eq(999L), any()))
                .thenThrow(new BizException(ErrorCode.IMPACT_ANALYSIS_NOT_FOUND, "影响分析不存在"));

        mockMvc.perform(post("/api/impact-analyses/999/inference")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operator\":\"taylor\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IMPACT_ANALYSIS_NOT_FOUND"));
        mockMvc.perform(post("/api/tickets/1/impact-analysis")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
    }

    @Test
    void confirmReturns200AndMaps409And404() throws Exception {
        when(analysisService.confirmInferenceItem(eq(500L), eq(902L), any()))
                .thenReturn(view("READY", 1, 1));
        when(analysisService.confirmInferenceItem(eq(500L), eq(901L), any()))
                .thenThrow(new BizException(ErrorCode.IMPACT_ITEM_NOT_CONFIRMABLE,
                        "仅 LLM_INFERENCE 推断项可人工确认（静态事实无需确认）"));
        when(analysisService.confirmInferenceItem(eq(500L), eq(999L), any()))
                .thenThrow(new BizException(ErrorCode.IMPACT_ITEM_NOT_FOUND, "影响分析条目不存在"));

        mockMvc.perform(post("/api/impact-analyses/500/items/902/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operator\":\"taylor\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.confirmedCount").value(1));
        mockMvc.perform(post("/api/impact-analyses/500/items/901/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operator\":\"taylor\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IMPACT_ITEM_NOT_CONFIRMABLE"));
        mockMvc.perform(post("/api/impact-analyses/500/items/999/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operator\":\"taylor\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IMPACT_ITEM_NOT_FOUND"));
    }

    private static ImpactAnalysisView view(String inferenceStatus, long inferenceCount, long confirmedCount) {
        LocalDateTime now = LocalDateTime.of(2026, 12, 24, 12, 0);
        ImpactItemView item = new ImpactItemView(901L, 500L, "STATIC_FACT", "UPSTREAM",
                "com.mall.pay.controller.PayNotifyController.notify", "上游调用", "src/PayNotifyController.java",
                17, 17, 12L, null, null, null, null, null, null, null);
        return new ImpactAnalysisView(500L, 1L, 13L, 11L, "560cb84e", 12L, "taylor", inferenceStatus,
                "glm-4-flash", null, null, null, null, 2, inferenceCount, confirmedCount, now, now, List.of(item));
    }
}
