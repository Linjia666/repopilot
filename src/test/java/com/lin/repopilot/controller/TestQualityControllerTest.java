package com.lin.repopilot.controller;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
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
import com.lin.repopilot.model.dto.TestQualitySummaryView;
import com.lin.repopilot.service.TestQualityService;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class TestQualityControllerTest {

    private TestQualityService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(TestQualityService.class);
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mockMvc = MockMvcBuilders.standaloneSetup(new TestQualityController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .build();
    }

    @Test
    void getReturnsSummaryView() throws Exception {
        when(service.getByValidationId(100L)).thenReturn(view("AVAILABLE", "PASSED"));

        mockMvc.perform(get("/api/patch-validations/100/test-quality"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.patchValidationId").value(100))
                .andExpect(jsonPath("$.data.reportStatus").value("AVAILABLE"))
                .andExpect(jsonPath("$.data.testVerdict").value("PASSED"))
                .andExpect(jsonPath("$.data.coverageStatus").value("NOT_AVAILABLE"))
                .andExpect(jsonPath("$.data.cases").isArray());
    }

    @Test
    void getMapsMissingValidationTo404() throws Exception {
        when(service.getByValidationId(999L))
                .thenThrow(new BizException(ErrorCode.PATCH_VALIDATION_NOT_FOUND, "沙箱验证不存在：999"));
        mockMvc.perform(get("/api/patch-validations/999/test-quality"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PATCH_VALIDATION_NOT_FOUND"));
    }

    @Test
    void postBaselinePassesExplicitId() throws Exception {
        when(service.updateBaseline(eq(100L), eq(200L))).thenReturn(view("AVAILABLE", "FAILED"));

        mockMvc.perform(post("/api/patch-validations/100/test-quality/baseline")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"baselineValidationId\":200}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.testVerdict").value("FAILED"));
        verify(service).updateBaseline(100L, 200L);
    }

    @Test
    void postBaselineWithEmptyBodyUsesAutoBaseline() throws Exception {
        when(service.updateBaseline(eq(100L), isNull())).thenReturn(view("AVAILABLE", "PASSED"));
        mockMvc.perform(post("/api/patch-validations/100/test-quality/baseline"))
                .andExpect(status().isOk());
        verify(service).updateBaseline(100L, null);
    }

    @Test
    void postBaselinePropagates409And404() throws Exception {
        when(service.updateBaseline(eq(100L), eq(101L)))
                .thenThrow(new BizException(ErrorCode.TEST_QUALITY_BASELINE_INVALID, "基线验证与当前验证不属于同一快照"));
        when(service.updateBaseline(eq(100L), eq(999L)))
                .thenThrow(new BizException(ErrorCode.PATCH_VALIDATION_NOT_FOUND, "基线验证不存在"));

        mockMvc.perform(post("/api/patch-validations/100/test-quality/baseline")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"baselineValidationId\":101}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TEST_QUALITY_BASELINE_INVALID"));

        mockMvc.perform(post("/api/patch-validations/100/test-quality/baseline")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"baselineValidationId\":999}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PATCH_VALIDATION_NOT_FOUND"));
    }

    private static TestQualitySummaryView view(String reportStatus, String verdict) {
        return new TestQualitySummaryView(1L, 100L, reportStatus, null, null, null, verdict, "PASSED",
                2, 2, 0, 0, 0, 12L, 1, false, "NOT_AVAILABLE", null, (BigDecimal) null,
                null, null, "NOT_COMPARED", null, null, null, null,
                false, List.of(), null, null);
    }
}
