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
import com.lin.repopilot.model.dto.PullRequestCreateOutcome;
import com.lin.repopilot.model.dto.PullRequestRequest;
import com.lin.repopilot.model.dto.PullRequestView;
import com.lin.repopilot.model.dto.TicketPullRequestView;
import com.lin.repopilot.service.TicketPullRequestService;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class TicketPullRequestControllerTest {

    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final String COMMIT = "b".repeat(40);
    private static final String DIFF_HASH = "c".repeat(64);
    private static final String BRANCH = "repopilot/ticket-1-patch-v1";
    private static final String PR_URL = "https://github.com/Linjia666/repopilot-phase16-demo/pull/7";

    private TicketPullRequestService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(TicketPullRequestService.class);
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mockMvc = MockMvcBuilders.standaloneSetup(new TicketPullRequestController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .build();
    }

    @Test
    void overviewReturnsAggregateView() throws Exception {
        when(service.getOverview(1L)).thenReturn(view(true, null));

        mockMvc.perform(get("/api/tickets/1/pull-request"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.ticketId").value(1))
                .andExpect(jsonPath("$.data.ticketStatus").value("RESOLVED"))
                .andExpect(jsonPath("$.data.tokenConfigured").value(true))
                .andExpect(jsonPath("$.data.repositoryAllowed").value(true))
                .andExpect(jsonPath("$.data.canCreate").value(true))
                .andExpect(jsonPath("$.data.branchNameCandidate").value(BRANCH))
                .andExpect(jsonPath("$.data.pullRequest").doesNotExist())
                .andExpect(jsonPath("$.data.blockReasons").isArray());
    }

    @Test
    void createReturns201WhenPullRequestWasCreated() throws Exception {
        when(service.create(eq(1L), any(PullRequestRequest.class)))
                .thenReturn(new PullRequestCreateOutcome(view(false, pullRequest()), true));

        mockMvc.perform(post("/api/tickets/1/pull-request")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestedBy\":\"taylor\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.pullRequest.prNumber").value(7))
                .andExpect(jsonPath("$.data.pullRequest.prUrl").value(PR_URL))
                .andExpect(jsonPath("$.data.pullRequest.ciStatus").value("PENDING"))
                .andExpect(jsonPath("$.data.canCreate").value(false));

        verify(service).create(1L, new PullRequestRequest("taylor"));
    }

    @Test
    void createReturns200WhenPullRequestAlreadyExists() throws Exception {
        when(service.create(eq(1L), any(PullRequestRequest.class)))
                .thenReturn(new PullRequestCreateOutcome(view(false, pullRequest()), false));

        mockMvc.perform(post("/api/tickets/1/pull-request")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestedBy\":\"taylor\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pullRequest.prNumber").value(7));
    }

    @Test
    void createReturns400WhenRequestInvalid() throws Exception {
        when(service.create(eq(1L), any())).thenThrow(new BizException(ErrorCode.INVALID_PARAMETER, "触发人不能为空"));

        mockMvc.perform(post("/api/tickets/1/pull-request")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
    }

    @Test
    void createReturns409WhenNotEligible() throws Exception {
        when(service.create(eq(1L), any())).thenThrow(
                new BizException(ErrorCode.PULL_REQUEST_NOT_ELIGIBLE, "工单尚未 RESOLVED"));

        mockMvc.perform(post("/api/tickets/1/pull-request")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestedBy\":\"taylor\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PULL_REQUEST_NOT_ELIGIBLE"));
    }

    @Test
    void createReturns403WhenRepositoryNotAllowed() throws Exception {
        when(service.create(eq(1L), any())).thenThrow(
                new BizException(ErrorCode.PULL_REQUEST_REPO_NOT_ALLOWED, "仓库不在白名单"));

        mockMvc.perform(post("/api/tickets/1/pull-request")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestedBy\":\"taylor\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PULL_REQUEST_REPO_NOT_ALLOWED"));
    }

    @Test
    void createReturns503WhenTokenNotConfigured() throws Exception {
        when(service.create(eq(1L), any())).thenThrow(
                new BizException(ErrorCode.PULL_REQUEST_TOKEN_NOT_CONFIGURED, "未配置 REPOPILOT_GITHUB_TOKEN"));

        mockMvc.perform(post("/api/tickets/1/pull-request")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestedBy\":\"taylor\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PULL_REQUEST_TOKEN_NOT_CONFIGURED"));
    }

    @Test
    void createReturns502WhenGitHubApiFails() throws Exception {
        when(service.create(eq(1L), any())).thenThrow(
                new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 请求失败"));

        mockMvc.perform(post("/api/tickets/1/pull-request")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestedBy\":\"taylor\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("GITHUB_API_ERROR"));
    }

    @Test
    void refreshReturnsUpdatedView() throws Exception {
        PullRequestView pr = pullRequest();
        pr = new PullRequestView(pr.id(), pr.ticketId(), pr.deliveryId(), pr.reviewId(), pr.patchSuggestionId(),
                pr.patchVersion(), pr.patchValidationId(), pr.diffHash(), pr.repositoryId(), pr.repositoryFullName(),
                pr.baseBranch(), pr.baseCommitSha(), pr.branchName(), pr.commitSha(), pr.prNumber(), pr.prUrl(),
                pr.prState(), "SUCCESS", "全部 1 项检查通过", LocalDateTime.of(2026, 12, 29, 12, 30),
                pr.createdBy(), pr.createdAt(), pr.updatedAt());
        when(service.refresh(eq(1L), any(PullRequestRequest.class))).thenReturn(view(false, pr));

        mockMvc.perform(post("/api/tickets/1/pull-request/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestedBy\":\"taylor\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pullRequest.ciStatus").value("SUCCESS"))
                .andExpect(jsonPath("$.data.pullRequest.ciSummary").value("全部 1 项检查通过"));

        verify(service).refresh(1L, new PullRequestRequest("taylor"));
    }

    @Test
    void refreshReturns404WhenNoPullRequest() throws Exception {
        when(service.refresh(eq(1L), any())).thenThrow(
                new BizException(ErrorCode.PULL_REQUEST_NOT_FOUND, "尚未创建 PR"));

        mockMvc.perform(post("/api/tickets/1/pull-request/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestedBy\":\"taylor\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PULL_REQUEST_NOT_FOUND"));
    }

    private static TicketPullRequestView view(boolean canCreate, PullRequestView pullRequest) {
        return new TicketPullRequestView(1L, "RESOLVED", 6, true, true, "Linjia666/repopilot-phase16-demo",
                "main", SHA, 900L, 700L, 101L, 1, 501L, "PASSED", DIFF_HASH, BRANCH, pullRequest, canCreate, List.of(),
                canCreate, canCreate ? null : "该工单已创建 PR #7");
    }

    private static PullRequestView pullRequest() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 29, 12, 0);
        return new PullRequestView(1000L, 1L, 900L, 700L, 101L, 1, 501L, DIFF_HASH, 8L,
                "Linjia666/repopilot-phase16-demo", "main", SHA, BRANCH, COMMIT, 7, PR_URL, "OPEN", "PENDING",
                "PR 已创建，尚未刷新 CI 状态", null, "taylor", now, now);
    }
}
