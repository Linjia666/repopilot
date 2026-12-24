package com.lin.repopilot.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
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
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.model.dto.TicketCommentView;
import com.lin.repopilot.model.dto.TicketDetailView;
import com.lin.repopilot.model.dto.TicketSummaryView;
import com.lin.repopilot.service.TicketService;
import com.lin.repopilot.service.TicketWorkflowService;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class TicketControllerTest {

    private TicketService ticketService;
    private TicketWorkflowService workflowService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        ticketService = mock(TicketService.class);
        workflowService = mock(TicketWorkflowService.class);
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mockMvc = MockMvcBuilders.standaloneSetup(new TicketController(ticketService, workflowService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .build();
    }

    @Test
    void createReturns201WithEnvelope() throws Exception {
        when(ticketService.createTicket(any())).thenReturn(detail("OPEN"));
        mockMvc.perform(post("/api/tickets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"repositoryId\":12,\"snapshotId\":20,\"title\":\"支付回调重复通知\","
                                + "\"description\":\"描述\",\"priority\":\"P1\",\"bugType\":\"DATA\","
                                + "\"reporter\":\"alice\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.id").value(1))
                .andExpect(jsonPath("$.data.status").value("OPEN"))
                .andExpect(jsonPath("$.data.ticketNo").value("BUG-20261224-0001"));
        verify(ticketService).createTicket(any());
    }

    @Test
    void listReturnsPageEnvelope() throws Exception {
        TicketSummaryView summary = new TicketSummaryView(1L, "BUG-20261224-0001", "标题", "P1", "DATA", "OPEN",
                12L, "fixture/mall-pay", 20L, "9f2c1ab", "trace-1", "alice", null, null, null);
        when(ticketService.listTickets("OPEN", "P1", "DATA", 12L, "支付", 1, 20))
                .thenReturn(PageView.of(List.of(summary), 1, 1, 20));

        mockMvc.perform(get("/api/tickets")
                        .param("status", "OPEN")
                        .param("priority", "P1")
                        .param("bugType", "DATA")
                        .param("repositoryId", "12")
                        .param("keyword", "支付"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].ticketNo").value("BUG-20261224-0001"));
    }

    @Test
    void detailAndNotFoundUseStandardErrorEnvelope() throws Exception {
        when(ticketService.getTicket(1L)).thenReturn(detail("OPEN"));
        when(ticketService.getTicket(404L))
                .thenThrow(new BizException(ErrorCode.TICKET_NOT_FOUND, "工单不存在"));

        mockMvc.perform(get("/api/tickets/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(1));

        mockMvc.perform(get("/api/tickets/404"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TICKET_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("工单不存在"));
    }

    @Test
    void updateReturnsDetailAndInvalidJsonIsRejected() throws Exception {
        when(ticketService.updateTicket(any(), any())).thenReturn(detail("OPEN"));
        mockMvc.perform(put("/api/tickets/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"t\",\"operator\":\"alice\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"));

        mockMvc.perform(put("/api/tickets/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
    }

    @Test
    void deletePassesOperatorQueryParameter() throws Exception {
        mockMvc.perform(delete("/api/tickets/1").param("operator", "alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"));
        verify(workflowService).deleteTicket(1L, "alice");
    }

    @Test
    void startInvestigationReturnsUpdatedDetail() throws Exception {
        when(ticketService.getTicket(1L)).thenReturn(detail("INVESTIGATING"));
        mockMvc.perform(post("/api/tickets/1/start-investigation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operator\":\"alice\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("INVESTIGATING"));
        verify(workflowService).startInvestigation(1L, "alice");
    }

    @Test
    void confirmRootCauseReturnsDetail() throws Exception {
        when(ticketService.getTicket(1L)).thenReturn(detail("FIXING"));
        mockMvc.perform(post("/api/tickets/1/confirm-root-cause")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reviewer\":\"carol\",\"comment\":\"确认\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("FIXING"));
        verify(workflowService).confirmRootCause(eq(1L), any());
    }

    @Test
    void reinvestigateAndRejectReturnDetail() throws Exception {
        when(ticketService.getTicket(1L)).thenReturn(detail("INVESTIGATING"));
        mockMvc.perform(post("/api/tickets/1/reinvestigate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operator\":\"alice\",\"reason\":\"证据不足\"}"))
                .andExpect(status().isOk());
        verify(workflowService).reinvestigate(eq(1L), any());

        when(ticketService.getTicket(1L)).thenReturn(detail("REJECTED"));
        mockMvc.perform(post("/api/tickets/1/reject")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operator\":\"alice\",\"reason\":\"重复工单\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"));
        verify(workflowService).reject(eq(1L), any());
    }

    @Test
    void illegalTransitionMapsTo409() throws Exception {
        doThrow(new BizException(ErrorCode.INVALID_STATE_TRANSITION, "非法状态迁移"))
                .when(workflowService).startInvestigation(1L, "alice");
        mockMvc.perform(post("/api/tickets/1/start-investigation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operator\":\"alice\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE_TRANSITION"));
    }

    @Test
    void commentsAndAuditsEndpoints() throws Exception {
        when(ticketService.listComments(1L)).thenReturn(List.of(
                new TicketCommentView(9L, 1L, "alice", "COMMENT", "评论", LocalDateTime.of(2026, 12, 24, 12, 0))));
        when(ticketService.addComment(eq(1L), any())).thenReturn(
                new TicketCommentView(10L, 1L, "alice", "COMMENT", "新评论", null));
        when(ticketService.listAudits(1L, 50)).thenReturn(List.of());

        mockMvc.perform(get("/api/tickets/1/comments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].content").value("评论"));

        mockMvc.perform(post("/api/tickets/1/comments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"author\":\"alice\",\"content\":\"新评论\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").value(10));

        mockMvc.perform(get("/api/tickets/1/audits").param("limit", "50"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());
        verify(ticketService).listAudits(1L, 50);
    }

    private static TicketDetailView detail(String status) {
        return new TicketDetailView(1L, "BUG-20261224-0001", "支付回调重复通知", "描述", "P1", "DATA", status,
                12L, "fixture/mall-pay", 20L, "9f2c1ab9f2c1ab9f2c1ab9f2c1ab9f2c1ab9f2c1", "main",
                "9f2c1ab9f2c1ab9f2c1ab9f2c1ab9f2c1ab9f2c1", "main", "prod", "trace-1", null, null,
                "alice", null, null, null, null, null, 0, null, null, List.of(), null, List.of());
    }
}
