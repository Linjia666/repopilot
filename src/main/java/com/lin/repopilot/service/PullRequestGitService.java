package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import org.eclipse.jgit.api.AddCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.PushCommand;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.springframework.stereotype.Component;

/**
 * JGit operations for G4. A throwaway workspace is cloned from the immutable snapshot workspace
 * (the snapshot directory itself is never modified), checked out at the snapshot's base commit,
 * a new branch is created, the approved patch diff is applied, committed and pushed without force.
 * The throwaway workspace is always removed afterwards. The token is only used in memory for the
 * transport credentials and never appears in URLs, logs or error messages.
 */
@Component
public class PullRequestGitService {

    public static final String AUTHOR_NAME = "RepoPilot";
    public static final String AUTHOR_EMAIL = "repopilot@users.noreply.github.com";
    private static final String TOKEN_USERNAME = "x-access-token";

    private final WorkspaceManager workspaceManager;
    private final AppProperties properties;

    public PullRequestGitService(WorkspaceManager workspaceManager, AppProperties properties) {
        this.workspaceManager = workspaceManager;
        this.properties = properties;
    }

    public boolean remoteBranchExists(String remoteUrl, String branchName, String token) {
        try {
            Collection<Ref> refs = Git.lsRemoteRepository()
                    .setRemote(remoteUrl)
                    .setHeads(true)
                    .setCredentialsProvider(credentials(token))
                    .setTimeout(timeoutSeconds())
                    .call();
            String target = "refs/heads/" + branchName;
            for (Ref ref : refs) {
                if (ref != null && target.equals(ref.getName())) {
                    return true;
                }
            }
            return false;
        } catch (GitAPIException e) {
            throw new BizException(ErrorCode.PULL_REQUEST_PUSH_FAILED,
                    "无法访问远端仓库以检查分支是否存在：" + e.getClass().getSimpleName());
        }
    }

    /**
     * Clones the snapshot workspace into a throwaway workspace, creates {@code branchName} at
     * {@code baseCommitSha}, applies the diff, commits and pushes to {@code remoteUrl}. Returns the
     * new commit SHA. The throwaway workspace is deleted in all cases.
     */
    public String createBranchWithPatch(Path snapshotDir, String baseCommitSha, String branchName, String diffText,
                                        String commitMessage, String remoteUrl, String token) {
        String workspaceRel = workspaceManager.newSnapshotRelativePath();
        Path tempDir = workspaceManager.resolveWithinRoot(workspaceRel);
        workspaceManager.markActiveWriting(workspaceRel);
        try {
            try (Git git = Git.cloneRepository()
                    .setURI(snapshotDir.toUri().toString())
                    .setDirectory(tempDir.toFile())
                    .setNoTags()
                    .call()) {
                Repository repository = git.getRepository();
                ObjectId baseId;
                try {
                    baseId = repository.resolve(baseCommitSha + "^{commit}");
                } catch (IOException | IllegalArgumentException e) {
                    baseId = null;
                }
                if (baseId == null) {
                    throw new BizException(ErrorCode.PULL_REQUEST_NOT_ELIGIBLE,
                            "快照工作区缺少基线 commit " + baseCommitSha + "，无法创建分支");
                }
                git.checkout()
                        .setCreateBranch(true)
                        .setName(branchName)
                        .setStartPoint(baseId.getName())
                        .call();
                try (InputStream patch = new ByteArrayInputStream(diffText.getBytes(StandardCharsets.UTF_8))) {
                    git.apply().setPatch(patch).call();
                } catch (GitAPIException | RuntimeException e) {
                    throw new BizException(ErrorCode.PULL_REQUEST_PATCH_CONFLICT,
                            "补丁无法应用到基线 commit（可能存在冲突）：" + e.getClass().getSimpleName());
                }
                Status status = git.status().call();
                if (status.isClean()) {
                    throw new BizException(ErrorCode.PULL_REQUEST_PATCH_CONFLICT,
                            "补丁应用后没有任何变更，拒绝创建 PR");
                }
                AddCommand add = git.add().addFilepattern(".");
                add.call();
                git.add().setUpdate(true).addFilepattern(".").call();
                RevCommit commit = git.commit()
                        .setMessage(commitMessage)
                        .setAuthor(AUTHOR_NAME, AUTHOR_EMAIL)
                        .setCommitter(AUTHOR_NAME, AUTHOR_EMAIL)
                        .call();
                String commitSha = commit.getName();
                pushNewBranch(git, remoteUrl, branchName, token);
                return commitSha;
            }
        } catch (BizException e) {
            throw e;
        } catch (IOException | GitAPIException e) {
            throw new BizException(ErrorCode.PULL_REQUEST_NOT_ELIGIBLE,
                    "本地快照工作区不可用，无法应用补丁：" + e.getClass().getSimpleName());
        } finally {
            workspaceManager.unmarkActiveWriting(workspaceRel);
            workspaceManager.deleteWorkspaceQuietly(workspaceRel);
        }
    }

    /**
     * Best-effort rollback: deletes the remote branch created for a PR that could not be recorded.
     * Never force-pushes; only the exact branch ref is deleted.
     */
    public void deleteRemoteBranch(String remoteUrl, String branchName, String token) {
        String workspaceRel = workspaceManager.newSnapshotRelativePath();
        Path tempDir = workspaceManager.resolveWithinRoot(workspaceRel);
        workspaceManager.markActiveWriting(workspaceRel);
        try {
            Files.createDirectories(tempDir);
            try (Git git = Git.init().setDirectory(tempDir.toFile()).call()) {
                PushCommand push = git.push()
                        .setRemote(remoteUrl)
                        .setRefSpecs(new RefSpec(":refs/heads/" + branchName))
                        .setCredentialsProvider(credentials(token))
                        .setTimeout(timeoutSeconds());
                Iterable<PushResult> results = push.call();
                for (PushResult result : results) {
                    for (RemoteRefUpdate update : result.getRemoteUpdates()) {
                        if (update.getStatus() != RemoteRefUpdate.Status.OK
                                && update.getStatus() != RemoteRefUpdate.Status.UP_TO_DATE) {
                            throw new BizException(ErrorCode.PULL_REQUEST_PUSH_FAILED,
                                    "回滚删除远端分支失败：" + update.getStatus().name());
                        }
                    }
                }
            }
        } catch (BizException e) {
            throw e;
        } catch (IOException | GitAPIException e) {
            throw new BizException(ErrorCode.PULL_REQUEST_PUSH_FAILED,
                    "回滚删除远端分支失败：" + e.getClass().getSimpleName());
        } finally {
            workspaceManager.unmarkActiveWriting(workspaceRel);
            workspaceManager.deleteWorkspaceQuietly(workspaceRel);
        }
    }

    private void pushNewBranch(Git git, String remoteUrl, String branchName, String token) {
        try {
            Iterable<PushResult> results = git.push()
                    .setRemote(remoteUrl)
                    .setRefSpecs(new RefSpec("refs/heads/" + branchName + ":refs/heads/" + branchName))
                    .setCredentialsProvider(credentials(token))
                    .setTimeout(timeoutSeconds())
                    .call();
            boolean anyUpdate = false;
            String failure = null;
            for (PushResult result : results) {
                for (RemoteRefUpdate update : result.getRemoteUpdates()) {
                    anyUpdate = true;
                    if (update.getStatus() != RemoteRefUpdate.Status.OK
                            && update.getStatus() != RemoteRefUpdate.Status.UP_TO_DATE) {
                        failure = update.getStatus().name();
                    }
                }
            }
            if (!anyUpdate || failure != null) {
                throw new BizException(ErrorCode.PULL_REQUEST_PUSH_FAILED,
                        "推送新分支失败：" + (failure == null ? "无远端更新结果" : failure));
            }
        } catch (BizException e) {
            throw e;
        } catch (GitAPIException e) {
            throw new BizException(ErrorCode.PULL_REQUEST_PUSH_FAILED,
                    "推送新分支失败：" + e.getClass().getSimpleName());
        }
    }

    private int timeoutSeconds() {
        int timeout = properties.getClone().getTimeoutSeconds();
        return timeout > 0 ? timeout : 120;
    }

    private UsernamePasswordCredentialsProvider credentials(String token) {
        return new UsernamePasswordCredentialsProvider(TOKEN_USERNAME, token == null ? "" : token);
    }
}
