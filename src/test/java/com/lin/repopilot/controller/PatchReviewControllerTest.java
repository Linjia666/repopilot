package com.lin.repopilot.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.common.GlobalExceptionHandler;
import com.lin.repopilot.model.dto.PatchDeliveryRequest;
import com.lin.repopilot.model.dto.PatchDeliveryView;
import com.lin.repopilot.model.dto.PatchDownload;
import com.lin.repopilot.model.dto.PatchReviewRequest;
import com.lin.repopilot.model.dto.PatchReviewView;
import com.lin.repopilot.model.dto.TicketPatchReviewView;
import com.lin.repopilot.service.PatchDeliveryService;
import com.lin.repopilot.service.PatchReviewService;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PatchReviewControllerTest {

    private static final String DIFF = "--- a/A.java\n+++ b/A.java\n@@ -1 +1 @@\n-a\n+b\n";
    private static final String FILENAME = "repopilot-ticket-1-patch-v1.patch";

    private PatchReviewService reviewService;
    private PatchDeliveryService deliveryService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        reviewService = mock(PatchReviewService.class);
        deliveryService = mock(PatchDeliveryService.class);
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mockMvc = MockMvcBuilders.standaloneSetup(new PatchReviewController(reviewService, deliveryService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new ByteArrayHttpMessageConverter(),
                        new MappingJackson2HttpMessageConverter(mapper))
                .build();
    }

    @Test
    void overviewReturnsAggregateView() throws Exception {
        when(reviewService.getOverview(1L)).thenReturn(overview());
        mockMvc.perform(get("/api/tickets/1/patch-review"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.ticketId").value(1))
                .andExpect(jsonPath("$.data.ticketStatus").value("FIXING"))
                .andExpect(jsonPath("$.data.candidate.patchVersion").value(1))
                .andExpect(jsonPath("$.data.candidate.patchStatus").value("READY"))
                .andExpect(jsonPath("$.data.candidate.validationStatus").value("PASSED"))
                .andExpect(jsonPath("$.data.canApprove").value(true))
                .andExpect(jsonPath("$.data.canDeliver").value(false))
                .andExpect(jsonPath("$.data.reviews").isArray())
                .andExpect(jsonPath("$.data.deliveries").isArray());
    }

    @Test
    void reviewDetailReturnsReviewAndMaps404() throws Exception {
        PatchReviewView review = new PatchReviewView(700L, 1L, 49L, 101L, 1, 501L, "a".repeat(64), "APPROVED",
                "carol", null, LocalDateTime.of(2026, 12, 25, 12, 0));
        when(reviewService.getReview(1L, 700L)).thenReturn(review);
        when(reviewService.getReview(1L, 999L))
                .thenThrow(new BizException(ErrorCode.PATCH_REVIEW_NOT_FOUND, "补丁审核记录不存在"));

        mockMvc.perform(get("/api/tickets/1/patch-review/700"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(700))
                .andExpect(jsonPath("$.data.decision").value("APPROVED"));
        mockMvc.perform(get("/api/tickets/1/patch-review/999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PATCH_REVIEW_NOT_FOUND"));
    }

    @Test
    void postReviewReturnsOverviewAndMapsValidationErrors() throws Exception {
        when(reviewService.review(eq(1L), any(PatchReviewRequest.class))).thenReturn(overview());
        mockMvc.perform(post("/api/tickets/1/patch-review")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\",\"reviewer\":\"carol\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.ticketId").value(1));
        verify(reviewService).review(eq(1L), any(PatchReviewRequest.class));

        mockMvc.perform(post("/api/tickets/1/patch-review")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
    }

    @Test
    void postReviewMapsNotApprovableAndConflictTo409() throws Exception {
        doThrow(new BizException(ErrorCode.PATCH_NOT_APPROVABLE, "沙箱验证未通过"))
                .when(reviewService).review(eq(1L), any());
        mockMvc.perform(post("/api/tickets/1/patch-review")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\",\"reviewer\":\"carol\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PATCH_NOT_APPROVABLE"))
                .andExpect(jsonPath("$.message").value("沙箱验证未通过"));

        doThrow(new BizException(ErrorCode.PATCH_REVIEW_CONFLICT, "已存在审核记录"))
                .when(reviewService).review(eq(1L), any());
        mockMvc.perform(post("/api/tickets/1/patch-review")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\",\"reviewer\":\"carol\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PATCH_REVIEW_CONFLICT"));
    }

    @Test
    void getAndPostDeliveryEndpoints() throws Exception {
        PatchDeliveryView delivery = new PatchDeliveryView(900L, 1L, 700L, 101L, 1, 501L, "a".repeat(64),
                FILENAME, 57L, "dave", LocalDateTime.of(2026, 12, 25, 12, 5));
        when(deliveryService.getLatestDelivery(1L)).thenReturn(delivery);
        when(deliveryService.getLatestDelivery(2L))
                .thenThrow(new BizException(ErrorCode.PATCH_DELIVERY_NOT_FOUND, "该工单尚未确认交付"));
        when(deliveryService.deliver(eq(1L), any(PatchDeliveryRequest.class))).thenReturn(overview());

        mockMvc.perform(get("/api/tickets/1/patch-delivery"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(900))
                .andExpect(jsonPath("$.data.filename").value(FILENAME));
        mockMvc.perform(get("/api/tickets/2/patch-delivery"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PATCH_DELIVERY_NOT_FOUND"));

        mockMvc.perform(post("/api/tickets/1/patch-delivery")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveredBy\":\"dave\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ticketId").value(1));
        verify(deliveryService).deliver(eq(1L), any(PatchDeliveryRequest.class));
    }

    @Test
    void deliveryDownloadReturnsPatchBytesAndMaps409() throws Exception {
        when(deliveryService.download(1L)).thenReturn(new PatchDownload(FILENAME, DIFF));
        when(deliveryService.download(2L))
                .thenThrow(new BizException(ErrorCode.PATCH_NOT_DELIVERED, "该工单尚未确认交付，不提供导出"));

        mockMvc.perform(get("/api/tickets/1/patch-delivery/download"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("text/x-diff;charset=UTF-8"))
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"" + FILENAME + "\""))
                .andExpect(content().bytes(DIFF.getBytes(StandardCharsets.UTF_8)));

        mockMvc.perform(get("/api/tickets/2/patch-delivery/download"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PATCH_NOT_DELIVERED"));
    }

    private static TicketPatchReviewView overview() {
        com.lin.repopilot.model.dto.PatchCandidateView candidate = new com.lin.repopilot.model.dto.PatchCandidateView(
                49L, 101L, 1, "READY", "glm-4-flash", DIFF, "a".repeat(64), 501L, "PASSED", null, null, 1234L,
                LocalDateTime.of(2026, 12, 25, 12, 0));
        return new TicketPatchReviewView(1L, "FIXING", 3, 49L, candidate, null, List.of(), null, List.of(),
                true, true, true, false, null, "当前状态为 FIXING，仅 VERIFYING（G2 已批准）可确认交付");
    }
}
