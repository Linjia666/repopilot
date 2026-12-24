package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.BugTicketMapper;
import com.lin.repopilot.mapper.CloneJobMapper;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.RepositoryMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.CloneJobView;
import com.lin.repopilot.model.dto.CreateRepositoryResponse;
import com.lin.repopilot.model.dto.GitHubRepoInfo;
import com.lin.repopilot.model.dto.ParsedRepo;
import com.lin.repopilot.model.dto.RepositoryView;
import com.lin.repopilot.model.dto.SnapshotView;
import com.lin.repopilot.model.entity.CloneJob;
import com.lin.repopilot.model.entity.IndexJob;
import com.lin.repopilot.model.entity.InvestigationTask;
import com.lin.repopilot.model.entity.RepositoryEntity;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

@Service
public class RepositoryService {

    private final RepositoryMapper repositoryMapper;
    private final SnapshotMapper snapshotMapper;
    private final CloneJobMapper cloneJobMapper;
    private final IndexJobMapper indexJobMapper;
    private final InvestigationTaskMapper investigationTaskMapper;
    private final BugTicketMapper bugTicketMapper;
    private final UrlValidator urlValidator;
    private final GitHubApiClient githubApiClient;
    private final AppProperties properties;
    private final ThreadPoolTaskExecutor cloneJobExecutor;
    private final CloneWorker cloneWorker;
    private final WorkspaceManager workspaceManager;
    private final RepositoryMutationLock repoLock;

    public RepositoryService(RepositoryMapper repositoryMapper, SnapshotMapper snapshotMapper,
                             CloneJobMapper cloneJobMapper, IndexJobMapper indexJobMapper,
                             InvestigationTaskMapper investigationTaskMapper,
                             BugTicketMapper bugTicketMapper,
                             UrlValidator urlValidator,
                             GitHubApiClient githubApiClient, AppProperties properties,
                             @Qualifier("cloneJobExecutor") ThreadPoolTaskExecutor cloneJobExecutor,
                             CloneWorker cloneWorker, WorkspaceManager workspaceManager,
                             RepositoryMutationLock repoLock) {
        this.repositoryMapper = repositoryMapper;
        this.snapshotMapper = snapshotMapper;
        this.cloneJobMapper = cloneJobMapper;
        this.indexJobMapper = indexJobMapper;
        this.investigationTaskMapper = investigationTaskMapper;
        this.bugTicketMapper = bugTicketMapper;
        this.urlValidator = urlValidator;
        this.githubApiClient = githubApiClient;
        this.properties = properties;
        this.cloneJobExecutor = cloneJobExecutor;
        this.cloneWorker = cloneWorker;
        this.workspaceManager = workspaceManager;
        this.repoLock = repoLock;
    }

    public CreateRepositoryResponse createRepository(String rawUrl) {
        ParsedRepo parsed = urlValidator.parse(rawUrl);
        GitHubRepoInfo info = githubApiClient.fetchRepo(parsed.owner(), parsed.name());
        validateSize(info.sizeKb());
        String sha = githubApiClient.fetchLatestCommitSha(parsed.owner(), parsed.name(), info.defaultBranch());
        synchronized (repoLock) {
            RepositoryEntity repo = repositoryMapper.findByOwnerAndName(parsed.owner(), parsed.name());
            if (repo == null) {
                RepositoryEntity created = new RepositoryEntity();
                created.setOwner(parsed.owner());
                created.setName(parsed.name());
                created.setFullName(info.fullName());
                created.setHtmlUrl(info.htmlUrl());
                created.setDefaultBranch(info.defaultBranch());
                created.setSizeKb(info.sizeKb());
                try {
                    repositoryMapper.insert(created);
                    repo = created;
                } catch (DuplicateKeyException e) {
                    repo = repositoryMapper.findByOwnerAndName(parsed.owner(), parsed.name());
                }
            }
            if (repo == null) {
                throw new BizException(ErrorCode.INTERNAL_ERROR, "保存仓库记录失败");
            }
            return refreshMetadataAndStartJob(repo, info, sha);
        }
    }

    public List<RepositoryView> listRepositories() {
        return repositoryMapper.findAll().stream().map(this::toRepositoryView).toList();
    }

    public RepositoryView getRepository(Long id) {
        return toRepositoryView(requireRepository(id));
    }

    public CreateRepositoryResponse syncRepository(Long id) {
        RepositoryEntity current = requireRepository(id);
        ParsedRepo parsed = new ParsedRepo(current.getOwner(), current.getName(),
                "https://github.com/" + current.getOwner() + "/" + current.getName() + ".git");
        GitHubRepoInfo info = githubApiClient.fetchRepo(parsed.owner(), parsed.name());
        validateSize(info.sizeKb());
        String sha = githubApiClient.fetchLatestCommitSha(parsed.owner(), parsed.name(), info.defaultBranch());
        synchronized (repoLock) {
            RepositoryEntity repo = requireRepository(id);
            return refreshMetadataAndStartJob(repo, info, sha);
        }
    }

    private CreateRepositoryResponse refreshMetadataAndStartJob(RepositoryEntity repo, GitHubRepoInfo info, String sha) {
        repo.setFullName(info.fullName());
        repo.setHtmlUrl(info.htmlUrl());
        repo.setDefaultBranch(info.defaultBranch());
        repo.setSizeKb(info.sizeKb());
        repositoryMapper.updateMetadata(repo);
        return startOrReuseJob(repo, sha);
    }

    public List<SnapshotView> listSnapshots(Long repositoryId) {
        requireRepository(repositoryId);
        return snapshotMapper.findByRepositoryId(repositoryId).stream().map(this::toSnapshotView).toList();
    }

    public CloneJobView getCloneJob(Long id) {
        CloneJob job = cloneJobMapper.findById(id);
        if (job == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "克隆任务不存在");
        }
        return toCloneJobView(job);
    }

    public void deleteRepository(Long id) {
        synchronized (repoLock) {
            requireRepository(id);
            // FK bug_ticket.repository_id is ON DELETE RESTRICT and soft-deleted tickets keep their
            // reference for audit/history, so any ticket row (active or soft-deleted) blocks deletion.
            int allTickets = bugTicketMapper.countByRepositoryId(id);
            if (allTickets > 0) {
                int activeTickets = bugTicketMapper.countByRepositoryIdAndNotDeleted(id);
                int deletedTickets = allTickets - activeTickets;
                String suffix = deletedTickets > 0 ? "（其中已逻辑删除 " + deletedTickets + " 个）" : "";
                throw new BizException(ErrorCode.TICKET_EXISTS,
                        "仓库存在 " + allTickets + " 个缺陷工单" + suffix + "，拒绝删除仓库");
            }
            CloneJob active = cloneJobMapper.findActiveByRepositoryId(id);
            if (active != null) {
                throw new BizException(ErrorCode.CLONE_IN_PROGRESS,
                        "仓库存在进行中的克隆任务（job " + active.getId() + "，状态 " + active.getStatus() + "），拒绝删除");
            }
            IndexJob activeIndex = indexJobMapper.findActiveByRepositoryId(id);
            if (activeIndex != null) {
                throw new BizException(ErrorCode.INDEX_IN_PROGRESS,
                        "仓库存在进行中的索引任务（job " + activeIndex.getId() + "，状态 " + activeIndex.getStatus()
                                + "），拒绝删除");
            }
            InvestigationTask activeInvestigation = investigationTaskMapper.findActiveByRepositoryId(id);
            if (activeInvestigation != null) {
                throw new BizException(ErrorCode.INVESTIGATION_IN_PROGRESS,
                        "仓库存在进行中的调查任务（task " + activeInvestigation.getId() + "，状态 "
                                + activeInvestigation.getStatus() + "），拒绝删除");
            }
            List<RepositorySnapshot> snapshots = snapshotMapper.findByRepositoryId(id);
            for (RepositorySnapshot snapshot : snapshots) {
                try {
                    workspaceManager.resolveWithinRoot(snapshot.getWorkspacePath());
                } catch (BizException e) {
                    throw new BizException(ErrorCode.PATH_FORBIDDEN,
                            "快照 " + snapshot.getId() + " 的工作区路径越界，拒绝删除仓库：" + e.getMessage());
                }
            }
            repositoryMapper.deleteById(id);
            for (RepositorySnapshot snapshot : snapshots) {
                workspaceManager.deleteWorkspaceQuietly(snapshot.getWorkspacePath());
            }
        }
    }

    private CreateRepositoryResponse startOrReuseJob(RepositoryEntity repo, String sha) {
        CloneJob active = cloneJobMapper.findActiveByRepositoryId(repo.getId());
        if (active != null) {
            return new CreateRepositoryResponse(repo.getId(), active.getId(), active.getSnapshotId(), active.getStatus());
        }
        RepositorySnapshot existing = snapshotMapper.findByRepoAndSha(repo.getId(), sha);
        if (existing != null) {
            CloneJob job = new CloneJob();
            job.setRepositoryId(repo.getId());
            job.setStatus("SUCCESS");
            cloneJobMapper.insert(job);
            cloneJobMapper.markSuccess(job.getId(), existing.getId(), LocalDateTime.now());
            return new CreateRepositoryResponse(repo.getId(), job.getId(), existing.getId(), "SUCCESS");
        }
        CloneJob job = new CloneJob();
        job.setRepositoryId(repo.getId());
        job.setStatus("PENDING");
        cloneJobMapper.insert(job);
        try {
            Long jobId = job.getId();
            cloneJobExecutor.execute(() -> cloneWorker.runJob(jobId));
            return new CreateRepositoryResponse(repo.getId(), job.getId(), null, "PENDING");
        } catch (RejectedExecutionException e) {
            String message = "克隆任务队列已满（队列容量 " + properties.getClone().getQueueCapacity() + "），任务被拒绝执行";
            cloneJobMapper.markFailed(job.getId(), ErrorCode.CLONE_FAILED.name(), message, LocalDateTime.now());
            return new CreateRepositoryResponse(repo.getId(), job.getId(), null, "FAILED");
        }
    }

    private RepositoryEntity requireRepository(Long id) {
        RepositoryEntity repo = repositoryMapper.findById(id);
        if (repo == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "仓库不存在");
        }
        return repo;
    }

    private void validateSize(long sizeKb) {
        long maxSizeKb = properties.getRepo().getMaxSizeMb() * 1024L;
        if (sizeKb > maxSizeKb) {
            throw new BizException(ErrorCode.REPO_TOO_LARGE,
                    "仓库体积 " + sizeKb + " KB 超过上限 " + properties.getRepo().getMaxSizeMb() + " MB");
        }
    }

    private RepositoryView toRepositoryView(RepositoryEntity repo) {
        CloneJob latestJob = cloneJobMapper.findLatestByRepositoryId(repo.getId());
        int snapshotCount = snapshotMapper.countByRepositoryId(repo.getId());
        return new RepositoryView(repo.getId(), repo.getOwner(), repo.getName(), repo.getFullName(),
                repo.getHtmlUrl(), repo.getDefaultBranch(), repo.getSizeKb(),
                latestJob == null ? null : latestJob.getStatus(),
                latestJob == null ? null : latestJob.getId(),
                snapshotCount, repo.getCreatedAt(), repo.getUpdatedAt());
    }

    private SnapshotView toSnapshotView(RepositorySnapshot snapshot) {
        return new SnapshotView(snapshot.getId(), snapshot.getRepositoryId(), snapshot.getCommitSha(),
                snapshot.getBranch(), snapshot.getFileCount(), snapshot.getTotalBytes(), snapshot.getCreatedAt());
    }

    private CloneJobView toCloneJobView(CloneJob job) {
        return new CloneJobView(job.getId(), job.getRepositoryId(), job.getSnapshotId(), job.getStatus(),
                job.getErrorCode(), job.getErrorMessage(), job.getCreatedAt(), job.getStartedAt(), job.getFinishedAt());
    }
}
