package com.lin.repopilot.controller;

import static org.mockito.ArgumentMatchers.any;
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
import com.lin.repopilot.model.dto.BusinessAssetView;
import com.lin.repopilot.model.dto.BusinessCodeRefView;
import com.lin.repopilot.model.dto.BusinessModuleDetailView;
import com.lin.repopilot.model.dto.BusinessModuleImportReportView;
import com.lin.repopilot.model.dto.BusinessModuleSummaryView;
import com.lin.repopilot.model.dto.ImportCounts;
import com.lin.repopilot.model.dto.ImportItemResultView;
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.model.dto.TicketDetailView;
import com.lin.repopilot.service.BusinessModuleImportService;
import com.lin.repopilot.service.BusinessModuleService;
import com.lin.repopilot.service.TicketModuleLinkService;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class BusinessModuleControllerTest {

    private BusinessModuleService moduleService;
    private BusinessModuleImportService importService;
    private TicketModuleLinkService linkService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        moduleService = mock(BusinessModuleService.class);
        importService = mock(BusinessModuleImportService.class);
        linkService = mock(TicketModuleLinkService.class);
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new BusinessModuleController(moduleService, importService),
                        new TicketModuleController(linkService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .build();
    }

    @Test
    void createAndListModule() throws Exception {
        when(moduleService.createModule(eq(13L), any())).thenReturn(detail("支付回调"));
        when(moduleService.listModules(13L, "支付", 1, 20))
                .thenReturn(PageView.of(List.of(summary()), 1, 1, 20));

        mockMvc.perform(post("/api/repositories/13/business-modules")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"支付回调\",\"operator\":\"taylor\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.id").value(30))
                .andExpect(jsonPath("$.data.name").value("支付回调"));

        mockMvc.perform(get("/api/repositories/13/business-modules")
                        .param("keyword", "支付"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].name").value("支付回调"))
                .andExpect(jsonPath("$.data.items[0].foundCount").value(1));
    }

    @Test
    void importDetailAndRevalidate() throws Exception {
        when(importService.importModules(eq(13L), any())).thenReturn(new BusinessModuleImportReportView(
                13L, 1, 1, 0, 0, 0, List.of(new ImportItemResultView(0, "支付回调", "CREATED", 30L,
                new ImportCounts(1, 0, 0), new ImportCounts(0, 0, 0), List.of()))));
        when(moduleService.getModule(30L)).thenReturn(detail("支付回调"));
        when(moduleService.revalidateModule(30L)).thenReturn(detail("支付回调"));

        mockMvc.perform(post("/api/repositories/13/business-modules/import")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operator\":\"taylor\",\"modules\":[{\"name\":\"支付回调\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.created").value(1))
                .andExpect(jsonPath("$.data.items[0].status").value("CREATED"));

        mockMvc.perform(get("/api/business-modules/30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.currentSnapshotId").value(11))
                .andExpect(jsonPath("$.data.currentIndexJobId").value(12));

        mockMvc.perform(post("/api/business-modules/30/revalidate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"));
    }

    @Test
    void updateDeleteAndAssetAndCodeRefEndpoints() throws Exception {
        when(moduleService.updateModule(eq(30L), any())).thenReturn(detail("支付回调2"));
        when(moduleService.addAsset(eq(30L), any())).thenReturn(new BusinessAssetView(50L, 30L, "API", "接口",
                "POST /x", "说明", null, "taylor", "taylor", null, null));
        when(moduleService.updateAsset(eq(30L), eq(50L), any())).thenReturn(new BusinessAssetView(50L, 30L,
                "API", "接口2", "POST /x", "说明", null, "taylor", "alice", null, null));
        when(moduleService.addCodeRef(eq(30L), any())).thenReturn(new BusinessCodeRefView(60L, 30L,
                "src/A.java", "a.B.c", "FOUND", 11L, 12L, null, false, "taylor", "taylor", null, null));
        when(moduleService.updateCodeRef(eq(30L), eq(60L), any())).thenReturn(new BusinessCodeRefView(60L, 30L,
                "src/A.java", "a.B.c", "NOT_FOUND", 11L, 12L, null, false, "taylor", "alice", null, null));

        mockMvc.perform(put("/api/business-modules/30")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"支付回调2\",\"operator\":\"alice\",\"lockVersion\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("支付回调2"));

        mockMvc.perform(delete("/api/business-modules/30").param("operator", "alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"));

        mockMvc.perform(post("/api/business-modules/30/assets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assetType\":\"API\",\"name\":\"接口\",\"operator\":\"taylor\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.assetType").value("API"));

        mockMvc.perform(put("/api/business-modules/30/assets/50")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assetType\":\"API\",\"name\":\"接口2\",\"operator\":\"alice\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("接口2"));

        mockMvc.perform(delete("/api/business-modules/30/assets/50").param("operator", "alice"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/business-modules/30/code-refs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"filePath\":\"src/A.java\",\"qualifiedName\":\"a.B.c\",\"operator\":\"taylor\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.validationStatus").value("FOUND"));

        mockMvc.perform(put("/api/business-modules/30/code-refs/60")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"filePath\":\"src/A.java\",\"qualifiedName\":\"a.B.c\",\"operator\":\"alice\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.validationStatus").value("NOT_FOUND"));

        mockMvc.perform(delete("/api/business-modules/30/code-refs/60").param("operator", "alice"))
                .andExpect(status().isOk());
        verify(moduleService).deleteAsset(30L, 50L, "alice");
        verify(moduleService).deleteCodeRef(30L, 60L, "alice");
    }

    @Test
    void ticketLinkAndUnlinkEndpoints() throws Exception {
        when(linkService.linkModule(eq(1L), any())).thenReturn(ticketDetail());
        when(linkService.unlinkModule(1L, 30L, "taylor")).thenReturn(ticketDetail());

        mockMvc.perform(post("/api/tickets/1/modules")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"moduleId\":30,\"operator\":\"taylor\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(1))
                .andExpect(jsonPath("$.data.businessModules[0].moduleId").value(30));

        mockMvc.perform(delete("/api/tickets/1/modules/30").param("operator", "taylor"))
                .andExpect(status().isOk());
        verify(linkService).unlinkModule(1L, 30L, "taylor");
    }

    @Test
    void invalidJsonOnSubresourceUsesInvalidParameter() throws Exception {
        mockMvc.perform(post("/api/repositories/13/business-modules")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{broken"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.message").value("请求体不是合法 JSON"));
    }

    @Test
    void bizErrorsMapToStatusAndEnvelope() throws Exception {
        when(moduleService.getModule(404L))
                .thenThrow(new BizException(ErrorCode.MODULE_NOT_FOUND, "业务模块不存在"));
        doThrow(new BizException(ErrorCode.MODULE_IN_USE, "业务模块已被 1 个工单关联，拒绝删除"))
                .when(moduleService).deleteModule(30L, "alice");

        mockMvc.perform(get("/api/business-modules/404"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MODULE_NOT_FOUND"));

        mockMvc.perform(delete("/api/business-modules/30").param("operator", "alice"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MODULE_IN_USE"));
    }

    private static BusinessModuleSummaryView summary() {
        return new BusinessModuleSummaryView(30L, 13L, "fixture/mall-pay", "支付回调", "处理回调", "payment-team",
                0, 4L, 3L, 1L, 0L, 0L, 0L, 1L, null, null);
    }

    private static TicketDetailView ticketDetail() {
        return new TicketDetailView(1L, "BUG-20261224-0001", "支付回调重复通知", "描述", "P1", "DATA", "FIXING",
                13L, "fixture/mall-pay", 11L, "560cb84eb0c9367d9098e9f04d3a5ac3a2d9f51f", "main",
                "560cb84eb0c9367d9098e9f04d3a5ac3a2d9f51f", "main", "prod", "trace-1", null, null,
                "taylor", "lin", null, null, null, null, 3, null, null, List.of(), null, List.of(),
                List.of(new com.lin.repopilot.model.dto.TicketBusinessModuleView(30L, "支付回调", "处理回调",
                        "payment-team", 13L, 4L, 3L, 1L, 0L, 0L, 0L, "taylor", null)));
    }

    private static BusinessModuleDetailView detail(String name) {
        return new BusinessModuleDetailView(30L, 13L, "fixture/mall-pay", name, "处理回调", "说明",
                "payment-team", 0, 11L, "560cb84eb0c9367d9098e9f04d3a5ac3a2d9f51f", 12L,
                4L, 3L, 1L, 0L, 0L, 0L, 1L, List.of(), List.of(), List.of(),
                LocalDateTime.of(2026, 12, 24, 21, 0), LocalDateTime.of(2026, 12, 24, 21, 0));
    }
}
