package com.lin.repopilot.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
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
import com.lin.repopilot.model.dto.KnowledgeEntryView;
import com.lin.repopilot.model.dto.KnowledgeSearchResultView;
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.model.dto.SimilarKnowledgeView;
import com.lin.repopilot.service.KnowledgeService;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class KnowledgeControllerTest {

    private KnowledgeService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(KnowledgeService.class);
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mockMvc = MockMvcBuilders.standaloneSetup(new KnowledgeController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .build();
    }

    @Test
    void postKnowledgeDraftDelegatesAndReturnsDraft() throws Exception {
        when(service.ensureDraftFromResolvedTicket(4L)).thenReturn(view("DRAFT", 0));

        mockMvc.perform(post("/api/tickets/4/knowledge-draft"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.sourceTicketId").value(4))
                .andExpect(jsonPath("$.data.refs").isArray());
        verify(service).ensureDraftFromResolvedTicket(4L);
    }

    @Test
    void postKnowledgeDraftMapsNonResolvedTicketTo409() throws Exception {
        when(service.ensureDraftFromResolvedTicket(1L))
                .thenThrow(new BizException(ErrorCode.KNOWLEDGE_TICKET_NOT_RESOLVED,
                        "工单当前状态 FIXING 不是 RESOLVED，不能生成知识草稿"));

        mockMvc.perform(post("/api/tickets/1/knowledge-draft"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("KNOWLEDGE_TICKET_NOT_RESOLVED"));
    }

    @Test
    void similarReturnsPublishedOnlyMetaAndItems() throws Exception {
        when(service.similarForTicket(1L, 3)).thenReturn(new SimilarKnowledgeView(1L, true,
                "a".repeat(64), 2, List.of("幂等", "notify"), List.of()));

        mockMvc.perform(get("/api/tickets/1/similar-knowledge").param("limit", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ticketId").value(1))
                .andExpect(jsonPath("$.data.fingerprintPresent").value(true))
                .andExpect(jsonPath("$.data.keywordCount").value(2))
                .andExpect(jsonPath("$.data.items").isArray());
        verify(service).similarForTicket(1L, 3);
    }

    @Test
    void similarMapsInvalidLimitTo400() throws Exception {
        when(service.similarForTicket(1L, 21))
                .thenThrow(new BizException(ErrorCode.INVALID_PARAMETER, "参数 limit 必须在 1 到 20 之间"));

        mockMvc.perform(get("/api/tickets/1/similar-knowledge").param("limit", "21"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
    }

    @Test
    void listPassesManagementFiltersAndReturnsPage() throws Exception {
        when(service.listManagement("DRAFT", 13L, "幂等", 1, 20))
                .thenReturn(PageView.of(List.of(view("DRAFT", 0)), 1, 1, 20));

        mockMvc.perform(get("/api/knowledge-entries")
                        .param("status", "DRAFT")
                        .param("repositoryId", "13")
                        .param("keyword", "幂等")
                        .param("page", "1")
                        .param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].status").value("DRAFT"));
        verify(service).listManagement("DRAFT", 13L, "幂等", 1, 20);
    }

    @Test
    void searchRouteIsNotShadowedByDetailRouteAndReturnsPublishedResult() throws Exception {
        when(service.searchPublished("幂等", null, 13L, 5)).thenReturn(new KnowledgeSearchResultView(
                false, null, 1, List.of("幂等"), List.of(view("PUBLISHED", 1))));

        mockMvc.perform(get("/api/knowledge-entries/search")
                        .param("keyword", "幂等")
                        .param("repositoryId", "13")
                        .param("limit", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].status").value("PUBLISHED"));
        verify(service).searchPublished("幂等", null, 13L, 5);
    }

    @Test
    void detailUpdatePublishDelegateAndMapErrors() throws Exception {
        when(service.getById(700L)).thenReturn(view("PUBLISHED", 2));
        mockMvc.perform(get("/api/knowledge-entries/700"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(700))
                .andExpect(jsonPath("$.data.status").value("PUBLISHED"));

        when(service.getById(999L))
                .thenThrow(new BizException(ErrorCode.KNOWLEDGE_ENTRY_NOT_FOUND, "知识条目不存在：999"));
        mockMvc.perform(get("/api/knowledge-entries/999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("KNOWLEDGE_ENTRY_NOT_FOUND"));

        when(service.updateDraft(eq(700L), any())).thenReturn(view("DRAFT", 1));
        mockMvc.perform(put("/api/knowledge-entries/700")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"t\",\"rootCause\":\"r\",\"fixSummary\":\"f\","
                                + "\"verificationSummary\":\"v\",\"editedBy\":\"taylor\",\"lockVersion\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.lockVersion").value(1));

        when(service.publish(eq(700L), any()))
                .thenThrow(new BizException(ErrorCode.KNOWLEDGE_CONFLICT, "版本冲突"));
        mockMvc.perform(post("/api/knowledge-entries/700/publish")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operator\":\"taylor\",\"lockVersion\":0}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("KNOWLEDGE_CONFLICT"));
    }

    @Test
    void publishMapsPublishedStateTo409() throws Exception {
        when(service.publish(eq(700L), any()))
                .thenThrow(new BizException(ErrorCode.KNOWLEDGE_STATE_INVALID, "知识条目已发布，不能重复发布"));
        mockMvc.perform(post("/api/knowledge-entries/700/publish")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operator\":\"taylor\",\"lockVersion\":2}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("KNOWLEDGE_STATE_INVALID"));
    }

    private static KnowledgeEntryView view(String status, int lock) {
        return new KnowledgeEntryView(700L, 4L, "BUG-20261226-0002", 50L, 13L, "fixture/mall-pay",
                "a".repeat(64), "标题", "根因", "修复", "验证", status, false, "taylor",
                "PUBLISHED".equals(status) ? "taylor" : null,
                "PUBLISHED".equals(status) ? LocalDateTime.of(2026, 12, 26, 21, 0) : null,
                lock, LocalDateTime.of(2026, 12, 26, 20, 0), LocalDateTime.of(2026, 12, 26, 21, 0),
                List.of(), 50L, 10L, 16L);
    }
}
