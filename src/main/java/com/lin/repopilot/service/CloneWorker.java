package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.CloneJobMapper;
import com.lin.repopilot.mapper.RepositoryMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.entity.CloneJob;
import com.lin.repopilot.model.entity.RepositoryEntity;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.jgit.api.CloneCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.transport.Transport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

@Component
public class CloneWorker {

    private static final Logger log = LoggerFactory.getLogger(CloneWorker.class);
    private static final int MAX_ERROR_MESSAGE_LENGTH = 500;
    private static final long DISK_RESERVE_BYTES = 16L * 1024 * 1024;
    private static final long WORKER_JOIN_GRACE_SECONDS = 5L;

    private final AppProperties properties;
    private final CloneJobMapper cloneJobMapper;
    private final RepositoryMapper repositoryMapper;
    private final SnapshotMapper snapshotMapper;
    private final WorkspaceManager workspaceManager;
    private final GitTreeInspector gitTreeInspector;

    public CloneWorker(AppProperties properties, CloneJobMapper cloneJobMapper, RepositoryMapper repositoryMapper,
                       SnapshotMapper snapshotMapper, WorkspaceManager workspaceManager,
                       GitTreeInspector gitTreeInspector) {
        this.properties = properties;
        this.cloneJobMapper = cloneJobMapper;
        this.repositoryMapper = repositoryMapper;
        this.snapshotMapper = snapshotMapper;
        this.workspaceManager = workspaceManager;
        this.gitTreeInspector = gitTreeInspector;
    }

    public void runJob(Long jobId) {
        CloneJob job = cloneJobMapper.findById(jobId);
        if (job == null || !"PENDING".equals(job.getStatus())) {
            return;
        }
        if (cloneJobMapper.markCloning(jobId, LocalDateTime.now()) == 0) {
            return;
        }
        String workspaceRel = null;
        boolean activeMarked = false;
        boolean cleanupByWorker = false;
        try {
            RepositoryEntity repo = repositoryMapper.findById(job.getRepositoryId());
            if (repo == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "仓库记录不存在");
            }

            long estimatedBytes = Math.max(1L, repo.getSizeKb() == null ? 1L : repo.getSizeKb()) * 1024L;
            long quotaBytes = workspaceManager.quotaBytes();
            long usedBytes = workspaceManager.usedBytes();
            if (usedBytes + estimatedBytes > quotaBytes) {
                throw new BizException(ErrorCode.CLONE_FAILED,
                        "工作区配额不足，未开始克隆：已用 " + usedBytes + " 字节，预计需要 " + estimatedBytes
                                + " 字节，配额 " + quotaBytes + " 字节");
            }
            long usableBytes = workspaceManager.usableSpaceBytes();
            if (usableBytes < estimatedBytes + DISK_RESERVE_BYTES) {
                throw new BizException(ErrorCode.CLONE_FAILED,
                        "磁盘剩余空间不足，未开始克隆：可用 " + usableBytes + " 字节，预计需要 " + estimatedBytes
                                + " 字节（另留 " + DISK_RESERVE_BYTES + " 字节余量）");
            }

            workspaceRel = workspaceManager.newSnapshotRelativePath();
            final String currentWorkspaceRel = workspaceRel;
            Path workspaceDir = workspaceManager.resolveWithinRoot(workspaceRel);
            Files.createDirectories(workspaceDir);
            workspaceManager.markActiveWriting(workspaceRel);
            activeMarked = true;

            String cloneUrl = "https://github.com/" + repo.getOwner() + "/" + repo.getName() + ".git";
            int timeoutSeconds = properties.getClone().getTimeoutSeconds();
            CloneResult result = cloneWithTimeout(cloneUrl, workspaceDir, repo.getDefaultBranch(),
                    timeoutSeconds, currentWorkspaceRel);
            if (!result.workerEnded()) {
                // The clone worker thread is still running and owns workspace cleanup when it finally exits.
                cleanupByWorker = true;
            } else if (activeMarked) {
                workspaceManager.unmarkActiveWriting(workspaceRel);
                activeMarked = false;
            }
            if (result.timedOut()) {
                throw new BizException(ErrorCode.CLONE_TIMEOUT, result.workerEnded()
                        ? "克隆超时（" + timeoutSeconds + " 秒），已中止克隆"
                        : "克隆超时（" + timeoutSeconds + " 秒），已中止克隆；克隆线程退出后将自动清理工作区");
            }
            if (result.errorMessage() != null || result.headSha() == null) {
                throw new BizException(ErrorCode.CLONE_FAILED, "克隆失败：" + result.errorMessage());
            }

            String actualSha = result.headSha();
            GitTreeInspector.TreeStats stats;
            try {
                stats = gitTreeInspector.stats(workspaceDir, actualSha);
            } catch (IOException e) {
                throw new BizException(ErrorCode.CLONE_FAILED, "克隆完成但读取 Git 对象失败");
            }
            int maxFiles = properties.getRepo().getMaxFiles();
            if (stats.fileCount() > maxFiles) {
                throw new BizException(ErrorCode.REPO_TOO_LARGE,
                        "仓库文件数 " + stats.fileCount() + " 超过上限 " + maxFiles);
            }

            RepositorySnapshot existing = snapshotMapper.findByRepoAndSha(repo.getId(), actualSha);
            if (existing != null) {
                workspaceManager.deleteWorkspaceQuietly(workspaceRel);
                cloneJobMapper.markSuccess(jobId, existing.getId(), LocalDateTime.now());
                return;
            }

            RepositorySnapshot snapshot = new RepositorySnapshot();
            snapshot.setRepositoryId(repo.getId());
            snapshot.setCommitSha(actualSha);
            snapshot.setBranch(repo.getDefaultBranch());
            snapshot.setWorkspacePath(workspaceRel);
            snapshot.setFileCount(stats.fileCount());
            snapshot.setTotalBytes(stats.totalBytes());
            try {
                snapshotMapper.insert(snapshot);
            } catch (DuplicateKeyException e) {
                RepositorySnapshot raced = snapshotMapper.findByRepoAndSha(repo.getId(), actualSha);
                workspaceManager.deleteWorkspaceQuietly(workspaceRel);
                if (raced != null) {
                    cloneJobMapper.markSuccess(jobId, raced.getId(), LocalDateTime.now());
                    return;
                }
                throw new BizException(ErrorCode.CLONE_FAILED, "保存快照失败");
            }
            cloneJobMapper.markSuccess(jobId, snapshot.getId(), LocalDateTime.now());
        } catch (BizException e) {
            if (activeMarked && !cleanupByWorker) {
                workspaceManager.unmarkActiveWriting(workspaceRel);
            }
            ErrorCode code = e.errorCode() == ErrorCode.NOT_FOUND ? ErrorCode.CLONE_FAILED : e.errorCode();
            fail(jobId, code, e.getMessage(), workspaceRel, !cleanupByWorker);
        } catch (Exception e) {
            if (activeMarked && !cleanupByWorker) {
                workspaceManager.unmarkActiveWriting(workspaceRel);
            }
            fail(jobId, ErrorCode.CLONE_FAILED,
                    "克隆失败：" + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " - " + e.getMessage()),
                    workspaceRel, !cleanupByWorker);
        }
    }

    private CloneResult cloneWithTimeout(String url, Path dir, String branch, int timeoutSeconds,
                                         String workspaceRel) {
        AtomicReference<Transport> transportRef = new AtomicReference<>();
        AtomicBoolean aborted = new AtomicBoolean(false);
        Callable<String> task = () -> {
            try {
                CloneCommand command = Git.cloneRepository()
                        .setURI(url)
                        .setDirectory(dir.toFile())
                        .setCloneAllBranches(false)
                        .setBranchesToClone(Set.of("refs/heads/" + branch))
                        .setBranch(branch)
                        .setNoTags()
                        .setCloneSubmodules(false)
                        .setTimeout(timeoutSeconds)
                        .setTransportConfigCallback(transportRef::set);
                try (Git git = command.call()) {
                    if (aborted.get()) {
                        throw new IOException("clone aborted after timeout");
                    }
                    ObjectId head = git.getRepository().resolve(Constants.HEAD);
                    if (head == null) {
                        throw new IOException("克隆完成但无法解析 HEAD");
                    }
                    return head.getName();
                }
            } finally {
                if (aborted.get()) {
                    // Runs on the clone worker thread after the clone attempt has really ended.
                    workspaceManager.unmarkActiveWriting(workspaceRel);
                    workspaceManager.deleteWorkspaceQuietly(workspaceRel);
                }
            }
        };

        FutureTask<String> future = new FutureTask<>(task);
        Thread worker = new Thread(future, "clone-worker-" + System.nanoTime());
        worker.setDaemon(true);
        worker.start();
        try {
            String sha = future.get(timeoutSeconds, TimeUnit.SECONDS);
            return CloneResult.success(sha, true);
        } catch (TimeoutException e) {
            aborted.set(true);
            worker.interrupt();
            closeTransport(transportRef.get());
            boolean ended = awaitWorkerEnd(worker);
            return CloneResult.timeout(ended);
        } catch (ExecutionException e) {
            return CloneResult.failure(describe(e.getCause()), true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            aborted.set(true);
            worker.interrupt();
            closeTransport(transportRef.get());
            boolean ended = awaitWorkerEnd(worker);
            return CloneResult.failure("克隆线程被中断", ended);
        } catch (RuntimeException e) {
            aborted.set(true);
            worker.interrupt();
            closeTransport(transportRef.get());
            boolean ended = awaitWorkerEnd(worker);
            return CloneResult.failure("克隆执行异常：" + e.getClass().getSimpleName(), ended);
        }
    }

    private boolean awaitWorkerEnd(Thread worker) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WORKER_JOIN_GRACE_SECONDS);
        while (worker.isAlive() && System.nanoTime() < deadline) {
            try {
                worker.join(200L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return !worker.isAlive();
    }

    private void closeTransport(Transport transport) {
        if (transport == null) {
            return;
        }
        try {
            transport.close();
        } catch (Exception ignored) {
            // transport already closed
        }
    }

    private String describe(Throwable cause) {
        if (cause == null) {
            return "未知错误";
        }
        String message = cause.getMessage();
        return cause.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message);
    }

    private void fail(Long jobId, ErrorCode code, String message, String workspaceRel, boolean safeToClean) {
        boolean cleaned = true;
        if (safeToClean && workspaceRel != null) {
            cleaned = workspaceManager.deleteWorkspaceQuietly(workspaceRel);
        }
        String safeMessage = sanitize(message);
        if (safeToClean && workspaceRel != null) {
            safeMessage = sanitize(safeMessage + (cleaned ? "，已清理工作区" : "；工作区清理失败"));
        }
        cloneJobMapper.markFailed(jobId, code.name(), safeMessage, LocalDateTime.now());
        log.warn("Clone job {} failed: {} - {}", jobId, code.name(), safeMessage);
    }

    private String sanitize(String message) {
        if (message == null) {
            return null;
        }
        String singleLine = message.replaceAll("[\\r\\n\\t]+", " ").trim();
        return singleLine.length() <= MAX_ERROR_MESSAGE_LENGTH
                ? singleLine
                : singleLine.substring(0, MAX_ERROR_MESSAGE_LENGTH);
    }

    private record CloneResult(String headSha, String errorMessage, boolean timedOut, boolean workerEnded) {
        static CloneResult success(String headSha, boolean workerEnded) {
            return new CloneResult(headSha, null, false, workerEnded);
        }

        static CloneResult timeout(boolean workerEnded) {
            return new CloneResult(null, "克隆超时", true, workerEnded);
        }

        static CloneResult failure(String errorMessage, boolean workerEnded) {
            return new CloneResult(null, errorMessage == null ? "未知错误" : errorMessage, false, workerEnded);
        }
    }
}
