package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.config.PullRequestSettings;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.PatchSuggestionMapper;
import com.lin.repopilot.mapper.PatchValidationMapper;
import com.lin.repopilot.mapper.RepositoryMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.mapper.TicketCommentMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.mapper.TicketPatchDeliveryMapper;
import com.lin.repopilot.mapper.TicketPatchReviewMapper;
import com.lin.repopilot.mapper.TicketPullRequestMapper;
import com.lin.repopilot.model.dto.PullRequestCreateOutcome;
import com.lin.repopilot.model.dto.PullRequestRequest;
import com.lin.repopilot.model.dto.TicketPullRequestView;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.PatchSuggestion;
import com.lin.repopilot.model.entity.PatchValidation;
import com.lin.repopilot.model.entity.RepositoryEntity;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import com.lin.repopilot.model.entity.TicketInvestigation;
import com.lin.repopilot.model.entity.TicketPatchDelivery;
import com.lin.repopilot.model.entity.TicketPatchReview;
import com.lin.repopilot.model.entity.TicketPullRequest;
import com.lin.repopilot.service.GitHubPullRequestClient.CiState;
import com.lin.repopilot.service.GitHubPullRequestClient.CreatedPullRequest;
import com.lin.repopilot.service.GitHubPullRequestClient.PullRequestStatus;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

class TicketPullRequestServiceTest {

    private static final long TICKET_ID = 1L;
    private static final long TASK_ID = 49L;
    private static final long PATCH_ID = 101L;
    private static final long VALIDATION_ID = 501L;
    private static final long REVIEW_ID = 700L;
    private static final long DELIVERY_ID = 900L;
    private static final long REPO_ID = 8L;
    private static final long SNAPSHOT_ID = 11L;
    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final String COMMIT = "b".repeat(40);
    private static final String HEAD_SHA = "c".repeat(40);
    private static final String TOKEN = "ghp_unitTestToken_1234567890";
    private static final String OWNER = "Linjia666";
    private static final String REPO_NAME = "repopilot-phase16-demo";
    private static final String REMOTE = "https://github.com/Linjia666/repopilot-phase16-demo.git";
    private static final String PR_URL = "https://github.com/Linjia666/repopilot-phase16-demo/pull/7";
    private static final String BRANCH = "repopilot/ticket-1-patch-v1";
    private static final String DIFF = "--- a/A.java\n+++ b/A.java\n@@ -1 +1 @@\n-a\n+b\n";
    private static final String DIFF_HASH = PatchReviewSupport.sha256Hex(DIFF);
    private static final int DIFF_BYTES = DIFF.getBytes(StandardCharsets.UTF_8).length;
    private static final String FILENAME = "repopilot-ticket-1-patch-v1.patch";
    private static final String REPORT_JSON = "{\"problemRestatement\":\"支付回调重复扣款\","
            + "\"rootCauseHypotheses\":[{\"hypothesis\":\"notifyId 幂等缺失 token=abcdefgh1234567890\","
            + "\"confidence\":\"HIGH\"}],"
            + "\"evidence\":[{\"file\":\"src/Main.java\",\"startLine\":10,\"endLine\":12,"
            + "\"note\":\"password=hunter2\"},{\"file\":\"../secret.env\",\"startLine\":1,\"endLine\":2},"
            + "{\"file\":\"a.pem\",\"startLine\":1,\"endLine\":2}]}";

    @TempDir
    Path snapshotDir;

    private BugTicketMapper ticketMapper;
    private TicketPatchReviewMapper reviewMapper;
    private TicketPatchDeliveryMapper deliveryMapper;
    private PatchValidationMapper validationMapper;
    private TicketInvestigationMapper investigationMapper;
    private PatchSuggestionMapper patchMapper;
    private SnapshotMapper snapshotMapper;
    private RepositoryMapper repositoryMapper;
    private TicketPullRequestMapper prMapper;
    private TicketAuditService auditService;
    private PullRequestSettings settings;
    private PullRequestGitService gitService;
    private GitHubPullRequestClient githubClient;
    private WorkspaceManager workspaceManager;
    private TicketPullRequestService service;
    private final java.util.concurrent.atomic.AtomicReference<TicketPullRequest> storedPullRequest =
            new java.util.concurrent.atomic.AtomicReference<>();

    @BeforeEach
    void setUp() {
        ticketMapper = mock(BugTicketMapper.class);
        reviewMapper = mock(TicketPatchReviewMapper.class);
        deliveryMapper = mock(TicketPatchDeliveryMapper.class);
        validationMapper = mock(PatchValidationMapper.class);
        investigationMapper = mock(TicketInvestigationMapper.class);
        patchMapper = mock(PatchSuggestionMapper.class);
        snapshotMapper = mock(SnapshotMapper.class);
        repositoryMapper = mock(RepositoryMapper.class);
        prMapper = mock(TicketPullRequestMapper.class);
        auditService = mock(TicketAuditService.class);
        settings = mock(PullRequestSettings.class);
        gitService = mock(PullRequestGitService.class);
        githubClient = mock(GitHubPullRequestClient.class);
        workspaceManager = mock(WorkspaceManager.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        AppProperties properties = new AppProperties();
        TicketTextProcessor textProcessor = new TicketTextProcessor(new SecretScanner(properties), properties);
        TicketMutationLock lock = new TicketMutationLock();
        TicketService ticketService = new TicketService(ticketMapper, repositoryMapper, snapshotMapper,
                investigationMapper, mock(TicketCommentMapper.class), textProcessor, auditService, txManager,
                new RepositoryMutationLock(), lock, mock(BusinessModuleService.class));
        PatchReviewSupport support = new PatchReviewSupport(investigationMapper, patchMapper, validationMapper);
        service = new TicketPullRequestService(ticketService, reviewMapper, deliveryMapper, validationMapper,
                support, snapshotMapper, repositoryMapper, investigationMapper, prMapper, auditService,
                textProcessor, lock, settings, gitService, githubClient, workspaceManager, new ObjectMapper(),
                txManager);

        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("RESOLVED", 6));
        when(repositoryMapper.findById(REPO_ID)).thenReturn(repository());
        when(snapshotMapper.findById(SNAPSHOT_ID)).thenReturn(snapshot());
        when(workspaceManager.resolveWithinRoot("snapshots/abc")).thenReturn(snapshotDir);
        when(investigationMapper.findLatestByTicketId(TICKET_ID)).thenReturn(relation());
        when(patchMapper.findLatestByTaskId(TASK_ID)).thenReturn(patch(PATCH_ID, 1, "READY", DIFF));
        when(validationMapper.findLatestByPatchId(PATCH_ID)).thenReturn(validation(VALIDATION_ID, "PASSED"));
        when(validationMapper.findById(VALIDATION_ID)).thenReturn(validation(VALIDATION_ID, "PASSED"));
        when(deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(delivery());
        when(reviewMapper.findById(REVIEW_ID)).thenReturn(review());
        when(prMapper.findByTicketId(TICKET_ID)).thenAnswer(inv -> storedPullRequest.get());
        doAnswer(inv -> {
            TicketPullRequest pr = inv.getArgument(0);
            pr.setId(1000L);
            storedPullRequest.set(pr);
            return 1;
        }).when(prMapper).insert(any(TicketPullRequest.class));
        when(settings.token()).thenReturn(TOKEN);
        when(settings.isTokenConfigured()).thenReturn(true);
        when(settings.isRepoAllowed(OWNER, REPO_NAME)).thenReturn(true);
        when(settings.publicBaseUrl()).thenReturn(null);
        when(gitService.remoteBranchExists(anyString(), anyString(), anyString())).thenReturn(false);
        when(gitService.createBranchWithPatch(any(), eq(SHA), eq(BRANCH), eq(DIFF), anyString(), eq(REMOTE),
                eq(TOKEN))).thenReturn(COMMIT);
        when(githubClient.createPullRequest(eq(TOKEN), eq(OWNER), eq(REPO_NAME), eq(BRANCH), eq("main"),
                anyString(), anyString())).thenReturn(new CreatedPullRequest(7, PR_URL, "OPEN"));
    }

    // ---------- overview ----------

    @Test
    void overviewIsNotEligibleWhenTicketNotResolved() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 3));

        TicketPullRequestView view = service.getOverview(TICKET_ID);

        assertFalse(view.canCreate());
        assertFalse(view.eligible());
        assertEquals("FIXING", view.ticketStatus());
        assertTrue(view.blockReasons().stream().anyMatch(r -> r.contains("尚未 RESOLVED")));
    }

    @Test
    void overviewIsNotEligibleWhenDeliveryMissing() {
        when(deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(null);

        TicketPullRequestView view = service.getOverview(TICKET_ID);

        assertFalse(view.canCreate());
        assertNull(view.deliveryId());
        assertTrue(view.blockReasons().stream().anyMatch(r -> r.contains("尚未确认 G3 交付")));
    }

    @Test
    void overviewReportsTokenAndWhitelistAndSnapshotProblems() {
        when(settings.token()).thenReturn(null);
        when(settings.isTokenConfigured()).thenReturn(false);
        when(settings.isRepoAllowed(OWNER, REPO_NAME)).thenReturn(false);
        when(workspaceManager.resolveWithinRoot("snapshots/abc"))
                .thenThrow(new BizException(ErrorCode.PATH_FORBIDDEN, "bad path"));

        TicketPullRequestView view = service.getOverview(TICKET_ID);

        assertFalse(view.canCreate());
        assertFalse(view.tokenConfigured());
        assertFalse(view.repositoryAllowed());
        String joined = String.join("|", view.blockReasons());
        assertTrue(joined.contains("REPOPILOT_GITHUB_TOKEN"));
        assertTrue(joined.contains("白名单"));
        assertTrue(joined.contains("快照工作区"));
    }

    @Test
    void overviewIsEligibleWithAllConditionsMet() {
        TicketPullRequestView view = service.getOverview(TICKET_ID);

        assertTrue(view.eligible());
        assertTrue(view.canCreate());
        assertNull(view.createBlockReason());
        assertNull(view.pullRequest());
        assertTrue(view.blockReasons().isEmpty());
        assertTrue(view.tokenConfigured());
        assertTrue(view.repositoryAllowed());
        assertEquals(OWNER + "/" + REPO_NAME, view.repositoryFullName());
        assertEquals("main", view.baseBranch());
        assertEquals(SHA, view.baseCommitSha());
        assertEquals(DELIVERY_ID, view.deliveryId());
        assertEquals(REVIEW_ID, view.reviewId());
        assertEquals(PATCH_ID, view.patchSuggestionId());
        assertEquals(1, view.patchVersion());
        assertEquals(DIFF_HASH, view.diffHash());
        assertEquals(BRANCH, view.branchNameCandidate());
    }

    @Test
    void overviewWithExistingPullRequestIsNotCreatable() {
        when(prMapper.findByTicketId(TICKET_ID)).thenReturn(existingPr());

        TicketPullRequestView view = service.getOverview(TICKET_ID);

        assertFalse(view.canCreate());
        assertNotNull(view.pullRequest());
        assertEquals(7, view.pullRequest().prNumber());
        assertEquals(PR_URL, view.pullRequest().prUrl());
        assertEquals("OPEN", view.pullRequest().prState());
        assertEquals("PENDING", view.pullRequest().ciStatus());
        assertEquals(OWNER + "/" + REPO_NAME, view.pullRequest().repositoryFullName());
        assertTrue(view.createBlockReason().contains("PR #7"));
    }

    @Test
    void overviewDetectsNewerPatchVersionAfterDelivery() {
        when(patchMapper.findLatestByTaskId(TASK_ID)).thenReturn(patch(PATCH_ID, 2, "READY", DIFF));

        TicketPullRequestView view = service.getOverview(TICKET_ID);

        assertFalse(view.canCreate());
        assertTrue(view.blockReasons().stream().anyMatch(r -> r.contains("更新")));
    }

    @Test
    void overviewDetectsDeliveryHashMismatch() {
        TicketPatchDelivery changed = delivery();
        changed.setDiffHash("0".repeat(64));
        when(deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(changed);

        TicketPullRequestView view = service.getOverview(TICKET_ID);

        assertFalse(view.canCreate());
        assertTrue(view.blockReasons().stream().anyMatch(r -> r.contains("不一致")));
    }

    // ---------- create ----------

    @Test
    void createAppliesPatchCreatesPullRequestPersistsRecordAndAudits() {
        PullRequestCreateOutcome outcome = service.create(TICKET_ID, new PullRequestRequest(" taylor "));

        assertTrue(outcome.created());
        assertEquals(7, outcome.view().pullRequest().prNumber());
        verify(gitService).remoteBranchExists(REMOTE, BRANCH, TOKEN);
        verify(gitService).createBranchWithPatch(eq(snapshotDir), eq(SHA), eq(BRANCH), eq(DIFF),
                eq("fix: apply RepoPilot approved patch v1 for BUG-20261224-0001"), eq(REMOTE), eq(TOKEN));
        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(githubClient).createPullRequest(eq(TOKEN), eq(OWNER), eq(REPO_NAME), eq(BRANCH), eq("main"),
                eq("fix: apply RepoPilot approved patch v1 (BUG-20261224-0001)"), bodyCaptor.capture());
        assertFalse(bodyCaptor.getValue().contains(TOKEN));

        ArgumentCaptor<TicketPullRequest> captor = ArgumentCaptor.forClass(TicketPullRequest.class);
        verify(prMapper).insert(captor.capture());
        TicketPullRequest saved = captor.getValue();
        assertEquals(1000L, saved.getId());
        assertEquals(TICKET_ID, saved.getTicketId());
        assertEquals(DELIVERY_ID, saved.getDeliveryId());
        assertEquals(REVIEW_ID, saved.getReviewId());
        assertEquals(PATCH_ID, saved.getPatchSuggestionId());
        assertEquals(1, saved.getPatchVersion());
        assertEquals(VALIDATION_ID, saved.getPatchValidationId());
        assertEquals(DIFF_HASH, saved.getDiffHash());
        assertEquals(REPO_ID, saved.getRepositoryId());
        assertEquals("main", saved.getBaseBranch());
        assertEquals(SHA, saved.getBaseCommitSha());
        assertEquals(BRANCH, saved.getBranchName());
        assertEquals(COMMIT, saved.getCommitSha());
        assertEquals(7, saved.getPrNumber());
        assertEquals(PR_URL, saved.getPrUrl());
        assertEquals("OPEN", saved.getPrState());
        assertEquals("PENDING", saved.getCiStatus());
        assertEquals("taylor", saved.getCreatedBy());

        ArgumentCaptor<Map<String, Object>> detail = mapCaptor();
        verify(auditService).record(eq(TICKET_ID), eq("PULL_REQUEST"), eq(1000L), eq("PULL_REQUEST_CREATED"),
                eq("RESOLVED"), eq("RESOLVED"), eq("HUMAN"), eq("taylor"), detail.capture());
        assertEquals(BRANCH, detail.getValue().get("branchName"));
        assertEquals(7, detail.getValue().get("prNumber"));
        assertEquals(PR_URL, detail.getValue().get("prUrl"));
        assertEquals(COMMIT, detail.getValue().get("commitSha"));
        // G4 never changes the ticket status or lock_version.
        verify(ticketMapper, never()).transitionStatus(anyLong(), anyString(), anyString(), anyInt(), any());
        verify(ticketMapper, never()).updateOpen(any(), anyInt());
    }

    @Test
    void createIsIdempotentWhenPullRequestAlreadyExistsWithoutTouchingServices() {
        when(prMapper.findByTicketId(TICKET_ID)).thenReturn(existingPr());
        when(settings.token()).thenReturn(null);
        when(settings.isTokenConfigured()).thenReturn(false);

        PullRequestCreateOutcome outcome = service.create(TICKET_ID, new PullRequestRequest("taylor"));

        assertFalse(outcome.created());
        assertEquals(7, outcome.view().pullRequest().prNumber());
        assertFalse(outcome.view().canCreate());
        verifyNoInteractions(gitService, githubClient);
        verify(prMapper, never()).insert(any());
        verify(auditService, never()).record(anyLong(), anyString(), any(), anyString(), any(), any(), anyString(),
                anyString(), any());
    }

    @Test
    void createRejectsInvalidRequests() {
        assertEquals(ErrorCode.INVALID_PARAMETER,
                assertThrows(BizException.class, () -> service.create(TICKET_ID, null)).errorCode());
        assertEquals(ErrorCode.INVALID_PARAMETER,
                assertThrows(BizException.class,
                        () -> service.create(TICKET_ID, new PullRequestRequest("  "))).errorCode());
        verifyNoInteractions(gitService, githubClient);
    }

    @Test
    void createRejectsNotResolvedTicket() {
        when(ticketMapper.findById(TICKET_ID)).thenReturn(ticket("FIXING", 3));

        BizException e = assertThrows(BizException.class,
                () -> service.create(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.PULL_REQUEST_NOT_ELIGIBLE, e.errorCode());
        assertTrue(e.getMessage().contains("RESOLVED"));
        verifyNoInteractions(gitService, githubClient);
        verify(prMapper, never()).insert(any());
    }

    @Test
    void createRejectsMissingDelivery() {
        when(deliveryMapper.findLatestByTicketId(TICKET_ID)).thenReturn(null);

        BizException e = assertThrows(BizException.class,
                () -> service.create(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.PULL_REQUEST_NOT_ELIGIBLE, e.errorCode());
        verifyNoInteractions(gitService, githubClient);
    }

    @Test
    void createRejectsWhenDeliveredValidationIsNotPassed() {
        when(validationMapper.findById(VALIDATION_ID)).thenReturn(validation(VALIDATION_ID, "FAILED"));

        BizException e = assertThrows(BizException.class,
                () -> service.create(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.PULL_REQUEST_NOT_ELIGIBLE, e.errorCode());
        assertTrue(e.getMessage().contains("验证"));
        verifyNoInteractions(gitService, githubClient);
    }

    @Test
    void createRejectsWhenTokenNotConfigured() {
        when(settings.token()).thenReturn(null);
        when(settings.isTokenConfigured()).thenReturn(false);

        BizException e = assertThrows(BizException.class,
                () -> service.create(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.PULL_REQUEST_TOKEN_NOT_CONFIGURED, e.errorCode());
        assertTrue(e.getMessage().contains("REPOPILOT_GITHUB_TOKEN"));
        verifyNoInteractions(gitService, githubClient);
    }

    @Test
    void createRejectsRepositoryOutsideWhitelist() {
        when(settings.isRepoAllowed(OWNER, REPO_NAME)).thenReturn(false);

        BizException e = assertThrows(BizException.class,
                () -> service.create(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.PULL_REQUEST_REPO_NOT_ALLOWED, e.errorCode());
        verifyNoInteractions(gitService, githubClient);
    }

    @Test
    void createRejectsNonGitHubRepository() {
        RepositoryEntity repo = repository();
        repo.setHtmlUrl("https://example.invalid/fixture/mall-pay");
        when(repositoryMapper.findById(REPO_ID)).thenReturn(repo);

        BizException e = assertThrows(BizException.class,
                () -> service.create(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.PULL_REQUEST_REPO_NOT_ALLOWED, e.errorCode());
        verifyNoInteractions(gitService, githubClient);
    }

    @Test
    void createRejectsMissingSnapshot() {
        when(snapshotMapper.findById(SNAPSHOT_ID)).thenReturn(null);

        BizException e = assertThrows(BizException.class,
                () -> service.create(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.PULL_REQUEST_NOT_ELIGIBLE, e.errorCode());
        verifyNoInteractions(gitService, githubClient);
    }

    @Test
    void createRejectsWhenRemoteBranchAlreadyExists() {
        when(gitService.remoteBranchExists(REMOTE, BRANCH, TOKEN)).thenReturn(true);

        BizException e = assertThrows(BizException.class,
                () -> service.create(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.PULL_REQUEST_BRANCH_EXISTS, e.errorCode());
        verify(gitService, never()).createBranchWithPatch(any(), any(), any(), any(), any(), any(), any());
        verifyNoInteractions(githubClient);
    }

    @Test
    void createPropagatesPatchConflictWithoutCreatingPrOrRecord() {
        when(gitService.createBranchWithPatch(any(), anyString(), anyString(), anyString(), anyString(), anyString(),
                anyString())).thenThrow(new BizException(ErrorCode.PULL_REQUEST_PATCH_CONFLICT, "补丁无法应用"));

        BizException e = assertThrows(BizException.class,
                () -> service.create(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.PULL_REQUEST_PATCH_CONFLICT, e.errorCode());
        verifyNoInteractions(githubClient);
        verify(prMapper, never()).insert(any());
        verifyNoInteractions(auditService);
        // Only the existence check ran; no remote branch was created so nothing to delete.
        verify(gitService, never()).deleteRemoteBranch(anyString(), anyString(), anyString());
    }

    @Test
    void createPropagatesPushFailureWithoutCreatingPrOrRecord() {
        when(gitService.createBranchWithPatch(any(), anyString(), anyString(), anyString(), anyString(), anyString(),
                anyString())).thenThrow(new BizException(ErrorCode.PULL_REQUEST_PUSH_FAILED, "推送新分支失败"));

        BizException e = assertThrows(BizException.class,
                () -> service.create(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.PULL_REQUEST_PUSH_FAILED, e.errorCode());
        verifyNoInteractions(githubClient);
        verify(prMapper, never()).insert(any());
        verifyNoInteractions(auditService);
    }

    @Test
    void createRollsBackRemoteBranchWhenPrCreationFails() {
        when(githubClient.createPullRequest(anyString(), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString())).thenThrow(new BizException(ErrorCode.GITHUB_API_ERROR,
                "GitHub API 拒绝创建 PR（HTTP 422）"));

        BizException e = assertThrows(BizException.class,
                () -> service.create(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.GITHUB_API_ERROR, e.errorCode());
        assertTrue(e.getMessage().contains("422"));
        assertTrue(e.getMessage().contains("已尝试回滚"));
        assertTrue(e.getMessage().contains(BRANCH));
        verify(gitService).deleteRemoteBranch(REMOTE, BRANCH, TOKEN);
        verify(prMapper, never()).insert(any());
        verifyNoInteractions(auditService);
    }

    @Test
    void createReportsManualCleanupWhenBranchRollbackFails() {
        when(githubClient.createPullRequest(anyString(), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString())).thenThrow(new BizException(ErrorCode.GITHUB_API_ERROR, "HTTP 500"));
        doAnswer(inv -> {
            throw new BizException(ErrorCode.PULL_REQUEST_PUSH_FAILED, "delete failed");
        }).when(gitService).deleteRemoteBranch(anyString(), anyString(), anyString());

        BizException e = assertThrows(BizException.class,
                () -> service.create(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.GITHUB_API_ERROR, e.errorCode());
        assertTrue(e.getMessage().contains("回滚失败"));
        assertTrue(e.getMessage().contains("请手工清理"));
        verify(prMapper, never()).insert(any());
        verifyNoInteractions(auditService);
    }

    @Test
    void createCompensatesPullRequestAndBranchWhenPersistFails() {
        when(prMapper.insert(any(TicketPullRequest.class))).thenThrow(new RuntimeException("db down"));

        BizException e = assertThrows(BizException.class,
                () -> service.create(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.INTERNAL_ERROR, e.errorCode());
        assertTrue(e.getMessage().contains("PR 记录写入失败"));
        verify(githubClient).closePullRequest(TOKEN, OWNER, REPO_NAME, 7);
        verify(gitService).deleteRemoteBranch(REMOTE, BRANCH, TOKEN);
        verifyNoInteractions(auditService);
    }

    @Test
    void createCompensatesAndReturnsExistingWhenConcurrentInsertConflicts() {
        when(prMapper.insert(any(TicketPullRequest.class))).thenThrow(new DuplicateKeyException("dup"));
        when(prMapper.findByTicketId(TICKET_ID)).thenReturn(null, existingPr());

        PullRequestCreateOutcome outcome = service.create(TICKET_ID, new PullRequestRequest("taylor"));

        assertFalse(outcome.created());
        assertEquals(7, outcome.view().pullRequest().prNumber());
        verify(githubClient).closePullRequest(TOKEN, OWNER, REPO_NAME, 7);
        verify(gitService).deleteRemoteBranch(REMOTE, BRANCH, TOKEN);
        verifyNoInteractions(auditService);
    }

    @Test
    void createBodyIncludesRootCauseEvidenceLinksAndRedactsSecrets() {
        when(investigationMapper.findLatestConcludedReportJson(TICKET_ID)).thenReturn(REPORT_JSON);

        service.create(TICKET_ID, new PullRequestRequest("taylor"));

        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(githubClient).createPullRequest(eq(TOKEN), eq(OWNER), eq(REPO_NAME), eq(BRANCH), eq("main"),
                anyString(), bodyCaptor.capture());
        String body = bodyCaptor.getValue();
        assertTrue(body.contains("## RepoPilot 已批准补丁"));
        assertTrue(body.contains("BUG-20261224-0001"));
        assertTrue(body.contains("PASSED"));
        assertTrue(body.contains("carol"));
        assertTrue(body.contains("dave"));
        assertTrue(body.contains(DIFF_HASH));
        assertTrue(body.contains("main@" + SHA));
        assertTrue(body.contains("### 根因摘要"));
        assertTrue(body.contains("notifyId 幂等缺失"));
        assertTrue(body.contains("### 证据链接"));
        assertTrue(body.contains("[src/Main.java L10-12](https://github.com/" + OWNER + "/" + REPO_NAME + "/blob/"
                + SHA + "/src/Main.java#L10-L12)"), body);
        assertFalse(body.contains("../secret.env"));
        assertFalse(body.contains("a.pem"));
        assertFalse(body.contains(TOKEN));
        assertFalse(body.contains("abcdefgh1234567890"));
        assertFalse(body.contains("hunter2"));
        assertTrue(body.length() <= TicketPullRequestService.MAX_BODY_CHARS);
    }

    @Test
    void createBodyFallsBackWhenInvestigationReportMissing() {
        when(investigationMapper.findLatestConcludedReportJson(TICKET_ID)).thenReturn(null);

        service.create(TICKET_ID, new PullRequestRequest("taylor"));

        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(githubClient).createPullRequest(eq(TOKEN), eq(OWNER), eq(REPO_NAME), eq(BRANCH), eq("main"),
                anyString(), bodyCaptor.capture());
        assertTrue(bodyCaptor.getValue().contains("报告未提供根因摘要"));
        assertTrue(bodyCaptor.getValue().contains("调查报告中无可用证据行号"));
    }

    // ---------- refresh ----------

    @Test
    void refreshReturns404WhenNoPullRequest() {
        when(prMapper.findByTicketId(TICKET_ID)).thenReturn(null);

        BizException e = assertThrows(BizException.class,
                () -> service.refresh(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.PULL_REQUEST_NOT_FOUND, e.errorCode());
        verifyNoInteractions(githubClient);
    }

    @Test
    void refreshRejectsMissingTokenAndInvalidActor() {
        when(prMapper.findByTicketId(TICKET_ID)).thenReturn(existingPr());
        when(settings.token()).thenReturn(null);
        when(settings.isTokenConfigured()).thenReturn(false);

        assertEquals(ErrorCode.PULL_REQUEST_TOKEN_NOT_CONFIGURED,
                assertThrows(BizException.class,
                        () -> service.refresh(TICKET_ID, new PullRequestRequest("taylor"))).errorCode());
        assertEquals(ErrorCode.INVALID_PARAMETER,
                assertThrows(BizException.class,
                        () -> service.refresh(TICKET_ID, new PullRequestRequest(""))).errorCode());
        verifyNoInteractions(githubClient);
    }

    @Test
    void refreshUpdatesStatusAndAuditsWhenChanged() {
        TicketPullRequest pr = existingPr();
        when(prMapper.findByTicketId(TICKET_ID)).thenReturn(pr);
        when(prMapper.findById(1000L)).thenReturn(pr);
        when(githubClient.fetchPullRequest(TOKEN, OWNER, REPO_NAME, 7))
                .thenReturn(new PullRequestStatus("OPEN", HEAD_SHA));
        when(githubClient.fetchCiStatus(TOKEN, OWNER, REPO_NAME, HEAD_SHA))
                .thenReturn(new CiState("SUCCESS", "全部 1 项检查通过"));
        doAnswer(inv -> {
            pr.setPrState(inv.getArgument(1));
            pr.setCiStatus(inv.getArgument(2));
            pr.setCiSummary(inv.getArgument(3));
            pr.setCiCheckedAt(inv.getArgument(4));
            return 1;
        }).when(prMapper).updateStatus(eq(1000L), anyString(), anyString(), anyString(), any());

        TicketPullRequestView view = service.refresh(TICKET_ID, new PullRequestRequest("taylor"));

        assertEquals("SUCCESS", view.pullRequest().ciStatus());
        assertEquals("全部 1 项检查通过", view.pullRequest().ciSummary());
        assertNotNull(view.pullRequest().ciCheckedAt());
        ArgumentCaptor<Map<String, Object>> detail = mapCaptor();
        verify(auditService).record(eq(TICKET_ID), eq("PULL_REQUEST"), eq(1000L), eq("PULL_REQUEST_STATUS_CHANGED"),
                eq("RESOLVED"), eq("RESOLVED"), eq("HUMAN"), eq("taylor"), detail.capture());
        assertEquals("PENDING", detail.getValue().get("ciStatusFrom"));
        assertEquals("SUCCESS", detail.getValue().get("ciStatusTo"));
        assertEquals(HEAD_SHA, detail.getValue().get("headSha"));
    }

    @Test
    void refreshDoesNotAuditWhenStatusUnchanged() {
        TicketPullRequest pr = existingPr();
        pr.setCiStatus("SUCCESS");
        pr.setCiSummary("全部 1 项检查通过");
        when(prMapper.findByTicketId(TICKET_ID)).thenReturn(pr);
        when(prMapper.findById(1000L)).thenReturn(pr);
        when(githubClient.fetchPullRequest(TOKEN, OWNER, REPO_NAME, 7))
                .thenReturn(new PullRequestStatus("OPEN", HEAD_SHA));
        when(githubClient.fetchCiStatus(TOKEN, OWNER, REPO_NAME, HEAD_SHA))
                .thenReturn(new CiState("SUCCESS", "全部 1 项检查通过"));

        service.refresh(TICKET_ID, new PullRequestRequest("taylor"));

        verify(prMapper).updateStatus(eq(1000L), eq("OPEN"), eq("SUCCESS"), eq("全部 1 项检查通过"), any());
        verifyNoInteractions(auditService);
    }

    @Test
    void refreshKeepsPreviousStateWhenGitHubFails() {
        when(prMapper.findByTicketId(TICKET_ID)).thenReturn(existingPr());
        when(githubClient.fetchPullRequest(TOKEN, OWNER, REPO_NAME, 7))
                .thenThrow(new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 暂不可用（HTTP 502）"));

        BizException e = assertThrows(BizException.class,
                () -> service.refresh(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.GITHUB_API_ERROR, e.errorCode());
        verify(prMapper, never()).updateStatus(anyLong(), anyString(), anyString(), anyString(), any());
        verifyNoInteractions(auditService);
    }

    @Test
    void overviewExposesDeliveredValidationIdAndStatus() {
        TicketPullRequestView view = service.getOverview(TICKET_ID);

        assertEquals(VALIDATION_ID, view.patchValidationId());
        assertEquals("PASSED", view.validationStatus());
    }

    @Test
    void overviewDetectsNewerValidationSupersedingDeliveredOne() {
        when(validationMapper.findLatestByPatchId(PATCH_ID)).thenReturn(validation(502L, "PENDING"));

        TicketPullRequestView view = service.getOverview(TICKET_ID);

        assertFalse(view.canCreate());
        assertTrue(view.blockReasons().stream().anyMatch(r -> r.contains("最新沙箱验证")));
    }

    @Test
    void createRejectsWhenLatestValidationIsNotTheDeliveredPassedOne() {
        when(validationMapper.findLatestByPatchId(PATCH_ID)).thenReturn(validation(502L, "PASSED"));

        BizException e = assertThrows(BizException.class,
                () -> service.create(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.PULL_REQUEST_NOT_ELIGIBLE, e.errorCode());
        assertTrue(e.getMessage().contains("最新沙箱验证"));
        verifyNoInteractions(gitService, githubClient);
        verify(prMapper, never()).insert(any());
    }

    @Test
    void createRejectsMissingRepositoryWithForbidden() {
        when(repositoryMapper.findById(REPO_ID)).thenReturn(null);

        BizException e = assertThrows(BizException.class,
                () -> service.create(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.PULL_REQUEST_REPO_NOT_ALLOWED, e.errorCode());
        verifyNoInteractions(gitService, githubClient);
        verify(prMapper, never()).insert(any());
    }

    @Test
    void createDoesNotRollbackAfterCommitWhenViewRenderingFails() {
        // First lookup is the idempotency check inside create(); the second happens while building
        // the response view after the transaction has committed.
        when(prMapper.findByTicketId(TICKET_ID))
                .thenReturn(null)
                .thenThrow(new RuntimeException("view boom"));

        assertThrows(RuntimeException.class,
                () -> service.create(TICKET_ID, new PullRequestRequest("taylor")));

        verify(prMapper).insert(any(TicketPullRequest.class));
        verify(githubClient, never()).closePullRequest(anyString(), anyString(), anyString(), anyInt());
        verify(gitService, never()).deleteRemoteBranch(anyString(), anyString(), anyString());
    }

    @Test
    void refreshRejectsRepositoryNoLongerInWhitelist() {
        when(prMapper.findByTicketId(TICKET_ID)).thenReturn(existingPr());
        when(settings.isRepoAllowed(OWNER, REPO_NAME)).thenReturn(false);

        BizException e = assertThrows(BizException.class,
                () -> service.refresh(TICKET_ID, new PullRequestRequest("taylor")));

        assertEquals(ErrorCode.PULL_REQUEST_REPO_NOT_ALLOWED, e.errorCode());
        verifyNoInteractions(githubClient);
    }

    // ---------- helpers ----------

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ArgumentCaptor<Map<String, Object>> mapCaptor() {
        return (ArgumentCaptor) ArgumentCaptor.forClass(Map.class);
    }

    private static TicketInvestigation relation() {
        TicketInvestigation relation = new TicketInvestigation();
        relation.setId(1L);
        relation.setTicketId(TICKET_ID);
        relation.setInvestigationTaskId(TASK_ID);
        relation.setRelationType("INITIAL");
        return relation;
    }

    private static PatchSuggestion patch(long id, int version, String status, String diff) {
        PatchSuggestion patch = new PatchSuggestion();
        patch.setId(id);
        patch.setInvestigationTaskId(TASK_ID);
        patch.setVersion(version);
        patch.setStatus(status);
        patch.setModelName("glm-4-flash");
        patch.setDiffText(diff);
        return patch;
    }

    private static PatchValidation validation(long id, String status) {
        PatchValidation validation = new PatchValidation();
        validation.setId(id);
        validation.setPatchSuggestionId(PATCH_ID);
        validation.setStatus(status);
        return validation;
    }

    private static TicketPatchReview review() {
        TicketPatchReview review = new TicketPatchReview();
        review.setId(REVIEW_ID);
        review.setTicketId(TICKET_ID);
        review.setInvestigationTaskId(TASK_ID);
        review.setPatchSuggestionId(PATCH_ID);
        review.setPatchVersion(1);
        review.setPatchValidationId(VALIDATION_ID);
        review.setDiffHash(DIFF_HASH);
        review.setDecision("APPROVED");
        review.setReviewer("carol");
        review.setCreatedAt(LocalDateTime.of(2026, 12, 29, 10, 0));
        return review;
    }

    private static TicketPatchDelivery delivery() {
        TicketPatchDelivery delivery = new TicketPatchDelivery();
        delivery.setId(DELIVERY_ID);
        delivery.setTicketId(TICKET_ID);
        delivery.setReviewId(REVIEW_ID);
        delivery.setPatchSuggestionId(PATCH_ID);
        delivery.setPatchVersion(1);
        delivery.setPatchValidationId(VALIDATION_ID);
        delivery.setDiffHash(DIFF_HASH);
        delivery.setFilename(FILENAME);
        delivery.setDiffBytes((long) DIFF_BYTES);
        delivery.setDeliveredBy("dave");
        delivery.setDeliveredAt(LocalDateTime.of(2026, 12, 29, 11, 0));
        return delivery;
    }

    private static TicketPullRequest existingPr() {
        TicketPullRequest pr = new TicketPullRequest();
        pr.setId(1000L);
        pr.setTicketId(TICKET_ID);
        pr.setDeliveryId(DELIVERY_ID);
        pr.setReviewId(REVIEW_ID);
        pr.setPatchSuggestionId(PATCH_ID);
        pr.setPatchVersion(1);
        pr.setPatchValidationId(VALIDATION_ID);
        pr.setDiffHash(DIFF_HASH);
        pr.setRepositoryId(REPO_ID);
        pr.setBaseBranch("main");
        pr.setBaseCommitSha(SHA);
        pr.setBranchName(BRANCH);
        pr.setCommitSha(COMMIT);
        pr.setPrNumber(7);
        pr.setPrUrl(PR_URL);
        pr.setPrState("OPEN");
        pr.setCiStatus("PENDING");
        pr.setCiSummary("PR 已创建，尚未刷新 CI 状态");
        pr.setCreatedBy("taylor");
        pr.setCreatedAt(LocalDateTime.of(2026, 12, 29, 12, 0));
        return pr;
    }

    private static RepositoryEntity repository() {
        RepositoryEntity repo = new RepositoryEntity();
        repo.setId(REPO_ID);
        repo.setOwner(OWNER);
        repo.setName(REPO_NAME);
        repo.setFullName(OWNER + "/" + REPO_NAME);
        repo.setHtmlUrl("https://github.com/" + OWNER + "/" + REPO_NAME);
        repo.setDefaultBranch("main");
        return repo;
    }

    private static RepositorySnapshot snapshot() {
        RepositorySnapshot snapshot = new RepositorySnapshot();
        snapshot.setId(SNAPSHOT_ID);
        snapshot.setRepositoryId(REPO_ID);
        snapshot.setCommitSha(SHA);
        snapshot.setBranch("main");
        snapshot.setWorkspacePath("snapshots/abc");
        return snapshot;
    }

    private static BugTicket ticket(String status, int lockVersion) {
        BugTicket ticket = new BugTicket();
        ticket.setId(TICKET_ID);
        ticket.setTicketNo("BUG-20261224-0001");
        ticket.setStatus(status);
        ticket.setLockVersion(lockVersion);
        ticket.setRepositoryId(REPO_ID);
        ticket.setSnapshotId(SNAPSHOT_ID);
        return ticket;
    }
}
