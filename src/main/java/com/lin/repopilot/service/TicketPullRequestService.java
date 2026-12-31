package com.lin.repopilot.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.PullRequestSettings;
import com.lin.repopilot.mapper.PatchValidationMapper;
import com.lin.repopilot.mapper.RepositoryMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.mapper.TicketPatchDeliveryMapper;
import com.lin.repopilot.mapper.TicketPatchReviewMapper;
import com.lin.repopilot.mapper.TicketPullRequestMapper;
import com.lin.repopilot.model.dto.InvestigationReport;
import com.lin.repopilot.model.dto.PullRequestCreateOutcome;
import com.lin.repopilot.model.dto.PullRequestRequest;
import com.lin.repopilot.model.dto.PullRequestView;
import com.lin.repopilot.model.dto.ReportEvidenceItem;
import com.lin.repopilot.model.dto.RootCauseHypothesis;
import com.lin.repopilot.model.dto.TicketPullRequestView;
import com.lin.repopilot.model.entity.BugTicket;
import com.lin.repopilot.model.entity.PatchSuggestion;
import com.lin.repopilot.model.entity.PatchValidation;
import com.lin.repopilot.model.entity.RepositoryEntity;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import com.lin.repopilot.model.entity.TicketPatchDelivery;
import com.lin.repopilot.model.entity.TicketPatchReview;
import com.lin.repopilot.model.entity.TicketPullRequest;
import com.lin.repopilot.service.GitHubPullRequestClient.CiState;
import com.lin.repopilot.service.GitHubPullRequestClient.CreatedPullRequest;
import com.lin.repopilot.service.GitHubPullRequestClient.PullRequestStatus;
import com.lin.repopilot.service.PatchReviewSupport.ResolvedCandidate;
import com.lin.repopilot.service.TicketStateMachine.Status;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * G4 pull request creation and CI status refresh. G4 is a separate human-triggered action after
 * G3 delivery: it never changes the ticket status (stays RESOLVED) or lock_version, never alters
 * G1/G2/G3 rules and never force-pushes or merges. Creation is bound to the exact delivered
 * patch/validation/diff hash; the PR row is inserted only after the remote branch and the GitHub
 * PR both exist. If any later step fails the branch (and PR, if created) is rolled back on a best
 * effort basis and no half-created DB row remains. The token comes only from the process
 * environment and is never logged, persisted or included in PR text.
 */
@Service
public class TicketPullRequestService {

    private static final Logger log = LoggerFactory.getLogger(TicketPullRequestService.class);

    public static final String PR_STATE_OPEN = "OPEN";
    public static final int MAX_BODY_CHARS = 8000;
    public static final int MAX_ROOT_CAUSE_CHARS = 300;
    public static final int MAX_EVIDENCE_ITEMS = 5;
    private static final int MAX_SUMMARY_CHARS = 1000;

    private final TicketService ticketService;
    private final TicketPatchReviewMapper reviewMapper;
    private final TicketPatchDeliveryMapper deliveryMapper;
    private final PatchValidationMapper validationMapper;
    private final PatchReviewSupport support;
    private final SnapshotMapper snapshotMapper;
    private final RepositoryMapper repositoryMapper;
    private final TicketInvestigationMapper investigationMapper;
    private final TicketPullRequestMapper prMapper;
    private final TicketAuditService auditService;
    private final TicketTextProcessor textProcessor;
    private final TicketMutationLock ticketLock;
    private final PullRequestSettings settings;
    private final PullRequestGitService gitService;
    private final GitHubPullRequestClient githubClient;
    private final WorkspaceManager workspaceManager;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public TicketPullRequestService(TicketService ticketService, TicketPatchReviewMapper reviewMapper,
                                    TicketPatchDeliveryMapper deliveryMapper, PatchValidationMapper validationMapper,
                                    PatchReviewSupport support, SnapshotMapper snapshotMapper,
                                    RepositoryMapper repositoryMapper, TicketInvestigationMapper investigationMapper,
                                    TicketPullRequestMapper prMapper, TicketAuditService auditService,
                                    TicketTextProcessor textProcessor, TicketMutationLock ticketLock,
                                    PullRequestSettings settings, PullRequestGitService gitService,
                                    GitHubPullRequestClient githubClient, WorkspaceManager workspaceManager,
                                    ObjectMapper objectMapper, PlatformTransactionManager transactionManager) {
        this.ticketService = ticketService;
        this.reviewMapper = reviewMapper;
        this.deliveryMapper = deliveryMapper;
        this.validationMapper = validationMapper;
        this.support = support;
        this.snapshotMapper = snapshotMapper;
        this.repositoryMapper = repositoryMapper;
        this.investigationMapper = investigationMapper;
        this.prMapper = prMapper;
        this.auditService = auditService;
        this.textProcessor = textProcessor;
        this.ticketLock = ticketLock;
        this.settings = settings;
        this.gitService = gitService;
        this.githubClient = githubClient;
        this.workspaceManager = workspaceManager;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public TicketPullRequestView getOverview(Long ticketId) {
        BugTicket ticket = ticketService.requireActive(ticketId);
        return buildView(ticket);
    }

    public PullRequestCreateOutcome create(Long ticketId, PullRequestRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String requestedBy = textProcessor.requireActor(request.requestedBy(), "触发人 requestedBy");
        synchronized (ticketLock) {
            BugTicket ticket = ticketService.requireActive(ticketId);
            TicketPullRequest existing = prMapper.findByTicketId(ticketId);
            if (existing != null) {
                // Idempotent: return the existing record without touching GitHub/JGit or auditing.
                return new PullRequestCreateOutcome(buildView(ticket), false);
            }
            if (!Status.RESOLVED.name().equals(ticket.getStatus())) {
                throw new BizException(ErrorCode.PULL_REQUEST_NOT_ELIGIBLE,
                        "工单尚未 RESOLVED（当前：" + ticket.getStatus() + "），须先完成 G2 批准与 G3 交付");
            }
            TicketPatchDelivery delivery = deliveryMapper.findLatestByTicketId(ticketId);
            if (delivery == null) {
                throw new BizException(ErrorCode.PULL_REQUEST_NOT_ELIGIBLE, "该工单尚未确认 G3 交付，不能创建 PR");
            }
            TicketPatchReview review = reviewMapper.findById(delivery.getReviewId());
            ResolvedCandidate candidate = support.resolve(ticketId);
            String problem = artifactProblem(delivery, review, candidate);
            if (problem != null) {
                throw new BizException(ErrorCode.PULL_REQUEST_NOT_ELIGIBLE, problem + "，不能创建 PR");
            }
            PatchSuggestion patch = candidate.patch();
            String token = settings.token();
            if (token == null) {
                throw new BizException(ErrorCode.PULL_REQUEST_TOKEN_NOT_CONFIGURED,
                        "未配置 REPOPILOT_GITHUB_TOKEN，拒绝创建 PR（不降级、不伪造成功）");
            }
            RepositoryEntity repo = ticket.getRepositoryId() == null ? null
                    : repositoryMapper.findById(ticket.getRepositoryId());
            if (repo == null) {
                throw new BizException(ErrorCode.PULL_REQUEST_REPO_NOT_ALLOWED,
                        "工单关联的仓库不存在，不在白名单中，拒绝创建 PR");
            }
            if (!isGitHubRepository(repo) || !settings.isRepoAllowed(repo.getOwner(), repo.getName())) {
                throw new BizException(ErrorCode.PULL_REQUEST_REPO_NOT_ALLOWED,
                        "目标仓库 " + repo.getFullName()
                                + " 不在白名单 REPOPILOT_PR_ALLOWED_REPOS 中或不是 GitHub 仓库，拒绝写操作");
            }
            RepositorySnapshot snapshot = ticket.getSnapshotId() == null ? null
                    : snapshotMapper.findById(ticket.getSnapshotId());
            if (snapshot == null || snapshot.getCommitSha() == null
                    || !snapshot.getCommitSha().matches("[0-9a-f]{40}")
                    || snapshot.getBranch() == null || snapshot.getBranch().isBlank()
                    || !snapshotWorkspaceAvailable(snapshot)) {
                throw new BizException(ErrorCode.PULL_REQUEST_NOT_ELIGIBLE, "仓库快照或基线 commit 不可用，不能创建 PR");
            }
            String branchName = branchName(ticketId, delivery.getPatchVersion());
            String remoteUrl = "https://github.com/" + repo.getOwner() + "/" + repo.getName() + ".git";
            if (gitService.remoteBranchExists(remoteUrl, branchName, token)) {
                throw new BizException(ErrorCode.PULL_REQUEST_BRANCH_EXISTS,
                        "远端分支已存在：" + branchName + "，拒绝覆盖（不会强制推送）");
            }
            Path snapshotDir = workspaceManager.resolveWithinRoot(snapshot.getWorkspacePath());
            String commitSha = gitService.createBranchWithPatch(snapshotDir, snapshot.getCommitSha(), branchName,
                    patch.getDiffText(), commitMessage(ticket, delivery), remoteUrl, token);
            String title = buildTitle(ticket, delivery);
            String body = buildBody(ticket, repo, snapshot, review, delivery, candidate);
            CreatedPullRequest created;
            try {
                created = githubClient.createPullRequest(token, repo.getOwner(), repo.getName(), branchName,
                        snapshot.getBranch(), title, body);
            } catch (RuntimeException e) {
                boolean rolledBack = rollbackBranchQuietly(remoteUrl, branchName, token);
                throw new BizException(ErrorCode.GITHUB_API_ERROR,
                        "创建 GitHub PR 失败：" + safeMessage(e) + "；" + rollbackNote(rolledBack, branchName));
            }
            try {
                transactionTemplate.executeWithoutResult(status -> persistCreated(ticket, repo, snapshot, review,
                        delivery, patch, branchName, commitSha, created, requestedBy));
            } catch (DuplicateKeyException e) {
                boolean rolledBack = rollbackCreatedPullRequestQuietly(token, repo, created.number(), remoteUrl,
                        branchName);
                TicketPullRequest raced = prMapper.findByTicketId(ticketId);
                if (raced != null) {
                    return new PullRequestCreateOutcome(buildView(ticket), false);
                }
                throw new BizException(ErrorCode.PULL_REQUEST_CONFLICT,
                        "该工单的 PR 记录并发冲突" + rollbackNote(rolledBack, branchName));
            } catch (RuntimeException e) {
                boolean rolledBack = rollbackCreatedPullRequestQuietly(token, repo, created.number(), remoteUrl,
                        branchName);
                if (e instanceof BizException biz) {
                    throw new BizException(biz.errorCode(), biz.getMessage() + rollbackNote(rolledBack, branchName));
                }
                throw new BizException(ErrorCode.INTERNAL_ERROR,
                        "PR 记录写入失败" + rollbackNote(rolledBack, branchName));
            }
            // Built outside the compensation scope: once the transaction has committed, a view
            // rendering error must not close the PR or delete the branch that is now recorded.
            return new PullRequestCreateOutcome(buildView(ticket), true);
        }
    }

    private void persistCreated(BugTicket ticket, RepositoryEntity repo, RepositorySnapshot snapshot,
                                TicketPatchReview review, TicketPatchDelivery delivery, PatchSuggestion patch,
                                String branchName, String commitSha, CreatedPullRequest created, String requestedBy) {
        LocalDateTime now = LocalDateTime.now();
        TicketPullRequest pr = new TicketPullRequest();
        pr.setTicketId(ticket.getId());
        pr.setDeliveryId(delivery.getId());
        pr.setReviewId(review.getId());
        pr.setPatchSuggestionId(patch.getId());
        pr.setPatchVersion(patch.getVersion());
        pr.setPatchValidationId(delivery.getPatchValidationId());
        pr.setDiffHash(delivery.getDiffHash());
        pr.setRepositoryId(repo.getId());
        pr.setBaseBranch(snapshot.getBranch());
        pr.setBaseCommitSha(snapshot.getCommitSha());
        pr.setBranchName(branchName);
        pr.setCommitSha(commitSha);
        pr.setPrNumber(created.number());
        pr.setPrUrl(created.url());
        pr.setPrState(PR_STATE_OPEN);
        pr.setCiStatus(GitHubPullRequestClient.CI_PENDING);
        pr.setCiSummary("PR 已创建，尚未刷新 CI 状态");
        pr.setCiCheckedAt(null);
        pr.setCreatedBy(requestedBy);
        pr.setCreatedAt(now);
        pr.setUpdatedAt(now);
        prMapper.insert(pr);
        if (pr.getId() == null) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "PR 记录写入失败");
        }
        Map<String, Object> detail = TicketService.detail(
                "deliveryId", delivery.getId(),
                "reviewId", review.getId(),
                "patchSuggestionId", patch.getId(),
                "patchVersion", patch.getVersion(),
                "patchValidationId", delivery.getPatchValidationId(),
                "diffHash", delivery.getDiffHash(),
                "repositoryId", repo.getId(),
                "branchName", branchName,
                "baseBranch", snapshot.getBranch(),
                "baseCommitSha", snapshot.getCommitSha(),
                "commitSha", commitSha,
                "prNumber", created.number(),
                "prUrl", created.url(),
                "prState", PR_STATE_OPEN,
                "ciStatus", GitHubPullRequestClient.CI_PENDING);
        auditService.record(ticket.getId(), "PULL_REQUEST", pr.getId(), "PULL_REQUEST_CREATED",
                ticket.getStatus(), ticket.getStatus(), "HUMAN", requestedBy, detail);
    }

    public TicketPullRequestView refresh(Long ticketId, PullRequestRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String requestedBy = textProcessor.requireActor(request.requestedBy(), "刷新人 requestedBy");
        synchronized (ticketLock) {
            BugTicket ticket = ticketService.requireActive(ticketId);
            TicketPullRequest existing = prMapper.findByTicketId(ticketId);
            if (existing == null) {
                throw new BizException(ErrorCode.PULL_REQUEST_NOT_FOUND, "该工单尚未创建 PR，无法刷新 CI 状态");
            }
            String token = settings.token();
            if (token == null) {
                throw new BizException(ErrorCode.PULL_REQUEST_TOKEN_NOT_CONFIGURED,
                        "未配置 REPOPILOT_GITHUB_TOKEN，无法刷新 PR / CI 状态");
            }
            RepositoryEntity repo = existing.getRepositoryId() == null ? null
                    : repositoryMapper.findById(existing.getRepositoryId());
            if (repo == null || !isGitHubRepository(repo)
                    || !settings.isRepoAllowed(repo.getOwner(), repo.getName())) {
                throw new BizException(ErrorCode.PULL_REQUEST_REPO_NOT_ALLOWED,
                        "PR 关联的仓库不在白名单 REPOPILOT_PR_ALLOWED_REPOS 中或不是 GitHub 仓库，拒绝访问 GitHub");
            }
            PullRequestStatus status = githubClient.fetchPullRequest(token, repo.getOwner(), repo.getName(),
                    existing.getPrNumber());
            CiState ci = githubClient.fetchCiStatus(token, repo.getOwner(), repo.getName(), status.headSha());
            String newState = status.state();
            String newCi = ci.status();
            String newSummary = textProcessor.truncate(ci.summary(), MAX_SUMMARY_CHARS);
            transactionTemplate.executeWithoutResult(tx -> {
                TicketPullRequest latest = prMapper.findById(existing.getId());
                if (latest == null) {
                    throw new BizException(ErrorCode.PULL_REQUEST_NOT_FOUND, "PR 记录不存在");
                }
                LocalDateTime now = LocalDateTime.now();
                // Capture the previous status before the UPDATE so the audit detail always reflects
                // the transition even if a mapper implementation mutates the passed entity.
                String previousState = latest.getPrState();
                String previousCi = latest.getCiStatus();
                String previousSummary = latest.getCiSummary();
                boolean changed = !newState.equals(previousState)
                        || !newCi.equals(previousCi)
                        || !Objects.equals(newSummary, previousSummary);
                prMapper.updateStatus(latest.getId(), newState, newCi, newSummary, now);
                if (changed) {
                    Map<String, Object> detail = TicketService.detail(
                            "prNumber", latest.getPrNumber(),
                            "prUrl", latest.getPrUrl(),
                            "prStateFrom", previousState,
                            "prStateTo", newState,
                            "ciStatusFrom", previousCi,
                            "ciStatusTo", newCi,
                            "ciSummary", newSummary,
                            "headSha", status.headSha());
                    auditService.record(ticketId, "PULL_REQUEST", latest.getId(), "PULL_REQUEST_STATUS_CHANGED",
                            ticket.getStatus(), ticket.getStatus(), "HUMAN", requestedBy, detail);
                }
            });
            return buildView(ticket);
        }
    }

    private TicketPullRequestView buildView(BugTicket ticket) {
        Long ticketId = ticket.getId();
        TicketPullRequest existing = prMapper.findByTicketId(ticketId);
        RepositoryEntity repo = ticket.getRepositoryId() == null ? null
                : repositoryMapper.findById(ticket.getRepositoryId());
        RepositorySnapshot snapshot = ticket.getSnapshotId() == null ? null
                : snapshotMapper.findById(ticket.getSnapshotId());
        TicketPatchDelivery delivery = deliveryMapper.findLatestByTicketId(ticketId);
        TicketPatchReview review = delivery == null || delivery.getReviewId() == null
                ? null
                : reviewMapper.findById(delivery.getReviewId());
        ResolvedCandidate candidate = support.resolve(ticketId);
        List<String> reasons = new ArrayList<>();
        checkEligibility(ticket, repo, snapshot, review, delivery, candidate, reasons);
        boolean tokenConfigured = settings.isTokenConfigured();
        boolean repositoryAllowed = repo != null && isGitHubRepository(repo)
                && settings.isRepoAllowed(repo.getOwner(), repo.getName());
        Integer patchVersion = delivery != null ? delivery.getPatchVersion()
                : (candidate.patch() != null ? candidate.patch().getVersion() : null);
        String branchCandidate = patchVersion == null ? null : branchName(ticketId, patchVersion);
        PullRequestView prView = existing == null ? null : toView(existing, repo);
        PatchValidation deliveredValidation = delivery == null || delivery.getPatchValidationId() == null
                ? null
                : validationMapper.findById(delivery.getPatchValidationId());
        boolean eligible = reasons.isEmpty();
        boolean canCreate = existing == null && eligible;
        String createBlockReason;
        if (existing != null) {
            createBlockReason = "该工单已创建 PR #" + existing.getPrNumber()
                    + "，重复触发将幂等返回现有记录（不会重复创建分支 / PR）";
        } else if (reasons.isEmpty()) {
            createBlockReason = null;
        } else {
            createBlockReason = String.join("；", reasons);
        }
        return new TicketPullRequestView(
                ticketId,
                ticket.getStatus(),
                ticket.getLockVersion(),
                tokenConfigured,
                repositoryAllowed,
                repo == null ? null : repo.getFullName(),
                snapshot == null ? null : snapshot.getBranch(),
                snapshot == null ? null : snapshot.getCommitSha(),
                delivery == null ? null : delivery.getId(),
                review == null ? null : review.getId(),
                delivery == null ? null : delivery.getPatchSuggestionId(),
                patchVersion,
                delivery == null ? null : delivery.getPatchValidationId(),
                deliveredValidation == null ? null : deliveredValidation.getStatus(),
                delivery == null ? null : delivery.getDiffHash(),
                branchCandidate,
                prView,
                eligible,
                List.copyOf(reasons),
                canCreate,
                createBlockReason);
    }

    private void checkEligibility(BugTicket ticket, RepositoryEntity repo, RepositorySnapshot snapshot,
                                  TicketPatchReview review, TicketPatchDelivery delivery,
                                  ResolvedCandidate candidate, List<String> reasons) {
        if (!Status.RESOLVED.name().equals(ticket.getStatus())) {
            reasons.add("工单尚未 RESOLVED（当前：" + ticket.getStatus() + "），须先完成 G2 批准与 G3 交付");
        }
        if (delivery == null) {
            reasons.add("该工单尚未确认 G3 交付");
        } else {
            String problem = artifactProblem(delivery, review, candidate);
            if (problem != null) {
                reasons.add(problem);
            }
        }
        if (!settings.isTokenConfigured()) {
            reasons.add("未配置 REPOPILOT_GITHUB_TOKEN，拒绝创建 PR（不降级、不伪造成功）");
        }
        if (repo == null) {
            reasons.add("工单关联的仓库不存在");
        } else if (!isGitHubRepository(repo) || !settings.isRepoAllowed(repo.getOwner(), repo.getName())) {
            reasons.add("目标仓库 " + repo.getFullName()
                    + " 不在白名单 REPOPILOT_PR_ALLOWED_REPOS 中或不是 GitHub 仓库");
        }
        if (snapshot == null) {
            reasons.add("工单未关联仓库快照，无法确定基线 commit");
        } else {
            if (snapshot.getCommitSha() == null || !snapshot.getCommitSha().matches("[0-9a-f]{40}")) {
                reasons.add("快照基线 commit 不可用");
            }
            if (snapshot.getBranch() == null || snapshot.getBranch().isBlank()) {
                reasons.add("快照基线分支不可用");
            }
            if (snapshot.getWorkspacePath() == null || snapshot.getWorkspacePath().isBlank()
                    || !snapshotWorkspaceAvailable(snapshot)) {
                reasons.add("仓库快照工作区不可用");
            }
        }
    }

    /**
     * Re-verifies the delivered artifact against its review and the current latest patch/validation.
     * Returns null when consistent, otherwise a human-readable refusal reason.
     */
    private String artifactProblem(TicketPatchDelivery delivery, TicketPatchReview review,
                                   ResolvedCandidate candidate) {
        if (review == null || !PatchReviewService.DECISION_APPROVED.equals(review.getDecision())) {
            return "交付关联的审核结论不是 APPROVED";
        }
        if (!delivery.getReviewId().equals(review.getId())
                || !delivery.getPatchSuggestionId().equals(review.getPatchSuggestionId())
                || !delivery.getPatchVersion().equals(review.getPatchVersion())
                || !delivery.getPatchValidationId().equals(review.getPatchValidationId())
                || !delivery.getDiffHash().equals(review.getDiffHash())) {
            return "交付记录与审核记录不一致";
        }
        PatchSuggestion patch = candidate.patch();
        if (patch == null || !"READY".equals(patch.getStatus())
                || patch.getDiffText() == null || patch.getDiffText().isBlank()
                || candidate.diffHash() == null) {
            return "最新补丁不存在、不是 READY 或 diff 为空";
        }
        if (!patch.getId().equals(delivery.getPatchSuggestionId())
                || !patch.getVersion().equals(delivery.getPatchVersion())) {
            return "存在更新的补丁版本或补丁内容变化，已交付的批准补丁不能直接创建 PR";
        }
        PatchValidation validation = validationMapper.findById(delivery.getPatchValidationId());
        if (validation == null || !"PASSED".equals(validation.getStatus())) {
            return "交付关联的沙箱验证记录不存在或未通过";
        }
        // A newer validation run for the same patch supersedes the delivered PASSED record: the
        // approval/delivery is bound to the exact validation id and must not ride on a stale one.
        PatchValidation latestValidation = candidate.validation();
        if (latestValidation == null || !"PASSED".equals(latestValidation.getStatus())
                || latestValidation.getId() == null
                || !latestValidation.getId().equals(delivery.getPatchValidationId())) {
            return "最新沙箱验证不是交付关联的 PASSED 验证（可能存在更新的验证记录）";
        }
        if (!candidate.diffHash().equals(delivery.getDiffHash())) {
            return "diff 哈希与交付记录不一致";
        }
        byte[] bytes = patch.getDiffText().getBytes(StandardCharsets.UTF_8);
        if (delivery.getDiffBytes() == null || delivery.getDiffBytes() != bytes.length) {
            return "diff 字节数与交付记录不一致";
        }
        if (!PatchReviewSupport.deliveryFilename(delivery.getTicketId(), delivery.getPatchVersion())
                .equals(delivery.getFilename())) {
            return "交付文件名与补丁版本不一致";
        }
        return null;
    }

    private String buildTitle(BugTicket ticket, TicketPatchDelivery delivery) {
        String ticketNo = safeTicketNo(ticket);
        return "fix: apply RepoPilot approved patch v" + delivery.getPatchVersion() + " (" + ticketNo + ")";
    }

    private String commitMessage(BugTicket ticket, TicketPatchDelivery delivery) {
        String ticketNo = safeTicketNo(ticket);
        return "fix: apply RepoPilot approved patch v" + delivery.getPatchVersion() + " for " + ticketNo;
    }

    private String safeTicketNo(BugTicket ticket) {
        String ticketNo = textProcessor.sanitizeSingleLine(ticket.getTicketNo(), 64);
        if (ticketNo == null || ticketNo.isBlank()) {
            return "ticket-" + ticket.getId();
        }
        return ticketNo.replaceAll("[^A-Za-z0-9._-]", "-");
    }

    public static String branchName(Long ticketId, int patchVersion) {
        return "repopilot/ticket-" + ticketId + "-patch-v" + patchVersion;
    }

    private String buildBody(BugTicket ticket, RepositoryEntity repo, RepositorySnapshot snapshot,
                             TicketPatchReview review, TicketPatchDelivery delivery, ResolvedCandidate candidate) {
        PatchSuggestion patch = candidate.patch();
        PatchValidation validation = candidate.validation();
        StringBuilder sb = new StringBuilder();
        sb.append("## RepoPilot 已批准补丁\n\n");
        sb.append("- 工单: ").append(safeTicketNo(ticket)).append(" (#").append(ticket.getId()).append(")\n");
        sb.append("- 补丁建议: #").append(patch.getId()).append(" v").append(patch.getVersion()).append("\n");
        sb.append("- 沙箱验证: ").append(validation == null ? "未知" : validation.getStatus())
                .append("（验证 #").append(delivery.getPatchValidationId()).append("）\n");
        sb.append("- G2 审核: ").append(textProcessor.sanitizeSingleLine(review.getReviewer(), 64))
                .append(" 于 ").append(review.getCreatedAt()).append(" 批准（审核 #").append(review.getId())
                .append("）\n");
        sb.append("- G3 交付: ").append(textProcessor.sanitizeSingleLine(delivery.getDeliveredBy(), 64))
                .append(" 于 ").append(delivery.getDeliveredAt()).append(" 交付 ")
                .append(safeInline(delivery.getFilename(), 120))
                .append("（交付 #").append(delivery.getId()).append("）\n");
        sb.append("- Diff SHA-256: ").append(delivery.getDiffHash()).append("\n");
        sb.append("- 基线: ").append(safeInline(snapshot.getBranch(), 255)).append("@")
                .append(snapshot.getCommitSha()).append("\n");
        String publicBaseUrl = settings.publicBaseUrl();
        if (publicBaseUrl != null) {
            sb.append("- 工单页: ").append(publicBaseUrl).append("/tickets/").append(ticket.getId()).append("\n");
        }
        sb.append("\n### 根因摘要\n");
        InvestigationReport report = parseReport(ticket.getId());
        sb.append(rootCauseSummary(report)).append("\n");
        sb.append("\n### 证据链接\n");
        List<String> links = evidenceLinks(report, repo, snapshot.getCommitSha());
        if (links.isEmpty()) {
            sb.append("- （调查报告中无可用证据行号）\n");
        } else {
            for (String link : links) {
                sb.append("- ").append(link).append("\n");
            }
        }
        sb.append("\n### 说明\n");
        sb.append("本 PR 由人工在 G2 批准、G3 交付后显式触发创建（触发人为本地受信标识，非登录认证）；")
                .append("补丁已通过 Docker 沙箱验证，RepoPilot 不会自动合并、不会自动应用补丁。\n");
        return textProcessor.truncate(sb.toString(), MAX_BODY_CHARS);
    }

    private InvestigationReport parseReport(Long ticketId) {
        String reportJson = investigationMapper.findLatestConcludedReportJson(ticketId);
        if (reportJson == null || reportJson.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(reportJson, InvestigationReport.class);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private String rootCauseSummary(InvestigationReport report) {
        if (report == null) {
            return "报告未提供根因摘要";
        }
        String candidate = null;
        if (report.rootCauseHypotheses() != null && !report.rootCauseHypotheses().isEmpty()) {
            RootCauseHypothesis first = report.rootCauseHypotheses().get(0);
            if (first != null) {
                candidate = first.hypothesis();
            }
        }
        if (candidate == null || candidate.isBlank()) {
            candidate = report.problemRestatement();
        }
        if (candidate == null || candidate.isBlank()) {
            return "报告未提供根因摘要";
        }
        String cleaned = textProcessor.sanitizeMultiLine(candidate, MAX_ROOT_CAUSE_CHARS);
        if (cleaned == null || cleaned.isBlank()) {
            return "报告未提供根因摘要";
        }
        return cleaned.trim();
    }

    private List<String> evidenceLinks(InvestigationReport report, RepositoryEntity repo, String baseCommitSha) {
        if (report == null || report.evidence() == null) {
            return List.of();
        }
        String base = repo.getHtmlUrl() == null ? "" : repo.getHtmlUrl().trim().replaceAll("/+$", "");
        if (!base.toLowerCase().startsWith("https://github.com/")) {
            return List.of();
        }
        List<String> links = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ReportEvidenceItem item : report.evidence()) {
            if (links.size() >= MAX_EVIDENCE_ITEMS) {
                break;
            }
            if (item == null || item.file() == null || item.file().isBlank()) {
                continue;
            }
            String file = item.file().replace("\\", "/").trim();
            if (file.startsWith("/") || file.contains("..") || file.contains("://")
                    || file.chars().anyMatch(c -> c < 0x20 || c == 0x7f)
                    || SensitiveRules.isSensitive(file)) {
                continue;
            }
            Integer start = item.startLine();
            if (start == null || start <= 0) {
                continue;
            }
            Integer end = item.endLine();
            String key = file + "#" + start + "-" + end;
            if (!seen.add(key)) {
                continue;
            }
            String display = safeInline(file, 200);
            if (display.isEmpty()) {
                continue;
            }
            StringBuilder url = new StringBuilder(base).append("/blob/").append(baseCommitSha).append('/')
                    .append(encodePath(file));
            url.append("#L").append(start);
            if (end != null && end > start) {
                url.append("-L").append(end);
            }
            String lineRange = "L" + start + (end != null && end > start ? "-" + end : "");
            String note = textProcessor.sanitizeSingleLine(item.note(), 120);
            StringBuilder link = new StringBuilder("[")
                    .append(display).append(" ").append(lineRange).append("](").append(url).append(")");
            if (note != null && !note.isBlank()) {
                link.append(" — ").append(note);
            }
            links.add(link.toString());
        }
        return links;
    }

    /** Single-line, redacted, Markdown-link-safe text for fixed-size template fields. */
    private String safeInline(String raw, int maxChars) {
        String cleaned = textProcessor.sanitizeSingleLine(raw, maxChars);
        if (cleaned == null || cleaned.isBlank()) {
            return "";
        }
        return cleaned.trim().replace("\\", "/").replace("[", "\\[").replace("]", "\\]");
    }

    private static String encodePath(String path) {
        StringBuilder encoded = new StringBuilder();
        String[] segments = path.split("/", -1);
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                encoded.append('/');
            }
            encoded.append(URLEncoder.encode(segments[i], StandardCharsets.UTF_8).replace("+", "%20"));
        }
        return encoded.toString();
    }

    private PullRequestView toView(TicketPullRequest pr, RepositoryEntity repo) {
        return new PullRequestView(
                pr.getId(),
                pr.getTicketId(),
                pr.getDeliveryId(),
                pr.getReviewId(),
                pr.getPatchSuggestionId(),
                pr.getPatchVersion(),
                pr.getPatchValidationId(),
                pr.getDiffHash(),
                pr.getRepositoryId(),
                repo == null ? null : repo.getFullName(),
                pr.getBaseBranch(),
                pr.getBaseCommitSha(),
                pr.getBranchName(),
                pr.getCommitSha(),
                pr.getPrNumber(),
                pr.getPrUrl(),
                pr.getPrState(),
                pr.getCiStatus(),
                pr.getCiSummary(),
                pr.getCiCheckedAt(),
                pr.getCreatedBy(),
                pr.getCreatedAt(),
                pr.getUpdatedAt());
    }

    private boolean isGitHubRepository(RepositoryEntity repo) {
        if (repo == null || repo.getOwner() == null || repo.getOwner().isBlank()
                || repo.getName() == null || repo.getName().isBlank() || repo.getHtmlUrl() == null) {
            return false;
        }
        return repo.getHtmlUrl().trim().toLowerCase().startsWith("https://github.com/");
    }

    private boolean snapshotWorkspaceAvailable(RepositorySnapshot snapshot) {
        try {
            Path dir = workspaceManager.resolveWithinRoot(snapshot.getWorkspacePath());
            return Files.isDirectory(dir);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean rollbackBranchQuietly(String remoteUrl, String branchName, String token) {
        try {
            gitService.deleteRemoteBranch(remoteUrl, branchName, token);
            return true;
        } catch (RuntimeException e) {
            log.warn("Failed to roll back remote branch {}: {}", branchName, e.getClass().getSimpleName());
            return false;
        }
    }

    private boolean rollbackCreatedPullRequestQuietly(String token, RepositoryEntity repo, int prNumber,
                                                     String remoteUrl, String branchName) {
        boolean ok = true;
        try {
            githubClient.closePullRequest(token, repo.getOwner(), repo.getName(), prNumber);
        } catch (RuntimeException e) {
            log.warn("Failed to close PR #{} during rollback: {}", prNumber, e.getClass().getSimpleName());
            ok = false;
        }
        if (!rollbackBranchQuietly(remoteUrl, branchName, token)) {
            ok = false;
        }
        return ok;
    }

    private String rollbackNote(boolean rolledBack, String branchName) {
        return rolledBack
                ? "已尝试回滚（关闭 PR 并删除远端分支 " + branchName + "）"
                : "回滚失败，远端分支 " + branchName + " 或 PR 可能残留，请手工清理";
    }

    private static String safeMessage(RuntimeException e) {
        if (e instanceof BizException biz && biz.getMessage() != null && !biz.getMessage().isBlank()) {
            return biz.getMessage();
        }
        return e.getClass().getSimpleName();
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_PARAMETER, message);
    }
}
