package com.lin.repopilot.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
import com.lin.repopilot.model.dto.PatchRepairLoopView;
import com.lin.repopilot.model.dto.PatchRepairTrajectoryView;
import com.lin.repopilot.service.PatchRepairService;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PatchRepairControllerTest {

    private PatchRepairService repairService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        repairService = mock(PatchRepairService.class);
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mockMvc = MockMvcBuilders.standaloneSetup(new PatchRepairController(repairService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .build();
    }

    @Test
    void postStartsRepairAndReturns202Trajectory() throws Exception {
        when(repairService.startRepair(23L)).thenReturn(trajectory(true));

        mockMvc.perform(post("/api/tickets/23/patch-repair"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.ticketId").value(23))
                .andExpect(jsonPath("$.data.canStart").value(true))
                .andExpect(jsonPath("$.data.maxRounds").value(3))
                .andExpect(jsonPath("$.data.loop.status").value("PENDING"))
                .andExpect(jsonPath("$.data.rounds").isArray());
        verify(repairService).startRepair(23L);
    }

    @Test
    void getReturnsEmptyTrajectoryWithoutLoop() throws Exception {
        when(repairService.getTrajectory(23L)).thenReturn(trajectory(false));

        mockMvc.perform(get("/api/tickets/23/patch-repair"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.ticketId").value(23))
                .andExpect(jsonPath("$.data.loop").doesNotExist())
                .andExpect(jsonPath("$.data.canStart").value(false))
                .andExpect(jsonPath("$.data.startBlockReason").value("manual-* 人工补丁拒绝进入自动修复"));
    }

    @Test
    void postRejectsClientSuppliedMaxRoundsQueryParameter() throws Exception {
        mockMvc.perform(post("/api/tickets/23/patch-repair").param("maxRounds", "9"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));

        verify(repairService, never()).startRepair(anyLong());
    }

    @Test
    void postRejectsRequestBodyIncludingMaxRounds() throws Exception {
        mockMvc.perform(post("/api/tickets/23/patch-repair")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"maxRounds\":9}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));

        verify(repairService, never()).startRepair(anyLong());
    }

    @Test
    void mapsNotFoundAndNotAllowedErrors() throws Exception {
        when(repairService.getTrajectory(999L))
                .thenThrow(new BizException(ErrorCode.TICKET_NOT_FOUND, "工单不存在"));
        when(repairService.startRepair(23L))
                .thenThrow(new BizException(ErrorCode.PATCH_REPAIR_NOT_ALLOWED, "manual-* 人工补丁拒绝进入自动修复"));

        mockMvc.perform(get("/api/tickets/999/patch-repair"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TICKET_NOT_FOUND"));
        mockMvc.perform(post("/api/tickets/23/patch-repair"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PATCH_REPAIR_NOT_ALLOWED"))
                .andExpect(jsonPath("$.message").value("manual-* 人工补丁拒绝进入自动修复"));
    }

    private static PatchRepairTrajectoryView trajectory(boolean withLoop) {
        PatchRepairLoopView loop = withLoop
                ? new PatchRepairLoopView(700L, 23L, 59L, 101L, 1, 501L, "PENDING", 3, 0, null, null, null,
                null, null, LocalDateTime.of(2026, 12, 29, 10, 0), null, null)
                : null;
        return new PatchRepairTrajectoryView(23L, "FIXING", 3, 59L, 101L, 1, "READY", "glm-4-flash",
                501L, "COMPILE_FAILED", withLoop, withLoop ? null : "manual-* 人工补丁拒绝进入自动修复",
                3, loop, List.of());
    }
}
