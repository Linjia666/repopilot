package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.transport.RefSpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PullRequestGitServiceTest {

    private static final String BRANCH = "repopilot/ticket-1-patch-v1";
    private static final String DIFF = "--- a/demo.txt\n+++ b/demo.txt\n@@ -1,3 +1,3 @@\n line1\n-line2\n+line2-fixed\n line3\n";
    private static final String TOKEN = "ghp_testtoken_1234567890";

    @TempDir
    Path tempDir;

    private AppProperties props;
    private WorkspaceManager workspaceManager;
    private PullRequestGitService service;
    private Path bareRepo;
    private Path snapshotDir;
    private String baseSha;
    private String defaultBranch;
    private String remoteUrl;

    @BeforeEach
    void setUp() throws Exception {
        props = new AppProperties();
        props.getWorkspace().setRoot(tempDir.resolve("workspace").toString());
        props.getClone().setTimeoutSeconds(30);
        workspaceManager = new WorkspaceManager(props);
        workspaceManager.init();
        service = new PullRequestGitService(workspaceManager, props);

        bareRepo = tempDir.resolve("remote.git");
        try (Git ignored = Git.init().setBare(true).setDirectory(bareRepo.toFile()).call()) {
            // bare remote created
        }
        remoteUrl = bareRepo.toUri().toString();

        Path source = tempDir.resolve("source");
        try (Git git = Git.init().setDirectory(source.toFile()).call()) {
            defaultBranch = git.getRepository().getBranch();
            Files.writeString(source.resolve("demo.txt"), "line1\nline2\nline3\n", StandardCharsets.UTF_8);
            Files.writeString(source.resolve("other.txt"), "keep\n", StandardCharsets.UTF_8);
            git.add().addFilepattern(".").call();
            RevCommit init = git.commit().setMessage("init").setAuthor("Test", "test@example.com")
                    .setCommitter("Test", "test@example.com").call();
            baseSha = init.getName();
            git.push().setRemote(remoteUrl)
                    .setRefSpecs(new RefSpec("refs/heads/" + defaultBranch + ":refs/heads/" + defaultBranch))
                    .call();
        }
        snapshotDir = tempDir.resolve("snapshot");
        try (Git ignored = Git.cloneRepository().setURI(source.toUri().toString())
                .setDirectory(snapshotDir.toFile()).call()) {
            // snapshot clone created
        }
    }

    @Test
    void remoteBranchExistsIsFalseBeforeAndTrueAfterCreation() {
        assertFalse(service.remoteBranchExists(remoteUrl, BRANCH, TOKEN));

        String commit = service.createBranchWithPatch(snapshotDir, baseSha, BRANCH, DIFF, "fix: demo", remoteUrl,
                TOKEN);

        assertTrue(commit.matches("[0-9a-f]{40}"));
        assertTrue(service.remoteBranchExists(remoteUrl, BRANCH, TOKEN));
    }

    @Test
    void createBranchWithPatchAppliesDiffCommitsAndPushesNewBranch() throws Exception {
        String commit = service.createBranchWithPatch(snapshotDir, baseSha, BRANCH, DIFF,
                "fix: apply RepoPilot approved patch v1 for BUG-1", remoteUrl, TOKEN);

        Path verify = tempDir.resolve("verify");
        try (Git git = Git.cloneRepository().setURI(remoteUrl).setDirectory(verify.toFile()).call()) {
            org.junit.jupiter.api.Assertions.assertNotNull(
                    git.getRepository().resolve("refs/remotes/origin/" + BRANCH));
            git.checkout().setCreateBranch(true).setName("verify-branch")
                    .setStartPoint("refs/remotes/origin/" + BRANCH).call();
            String content = Files.readString(verify.resolve("demo.txt"), StandardCharsets.UTF_8)
                    .replace("\r\n", "\n");
            assertEquals("line1\nline2-fixed\nline3\n", content);
            RevCommit head = git.log().setMaxCount(1).call().iterator().next();
            assertEquals(commit, head.getName());
            assertEquals("fix: apply RepoPilot approved patch v1 for BUG-1", head.getFullMessage().trim());
            assertEquals("RepoPilot", head.getAuthorIdent().getName());
            assertEquals(1, head.getParentCount());
            assertEquals(baseSha, head.getParent(0).getName());
            assertTrue(Files.exists(verify.resolve("other.txt")));
        }
    }

    @Test
    void createBranchWithPatchRejectsConflictingPatch() {
        String badDiff = "--- a/demo.txt\n+++ b/demo.txt\n@@ -1,3 +1,3 @@\n line1\n-NOT-THERE\n+replaced\n line3\n";

        BizException e = assertThrows(BizException.class,
                () -> service.createBranchWithPatch(snapshotDir, baseSha, BRANCH, badDiff, "fix: bad", remoteUrl,
                        TOKEN));

        assertEquals(ErrorCode.PULL_REQUEST_PATCH_CONFLICT, e.errorCode());
        assertFalse(service.remoteBranchExists(remoteUrl, BRANCH, TOKEN));
    }

    @Test
    void createBranchWithPatchRejectsPatchWithoutChanges() {
        String noopDiff = "--- a/demo.txt\n+++ b/demo.txt\n@@ -1,3 +1,3 @@\n line1\n line2\n line3\n";

        BizException e = assertThrows(BizException.class,
                () -> service.createBranchWithPatch(snapshotDir, baseSha, BRANCH, noopDiff, "fix: noop", remoteUrl,
                        TOKEN));

        assertEquals(ErrorCode.PULL_REQUEST_PATCH_CONFLICT, e.errorCode());
        assertFalse(service.remoteBranchExists(remoteUrl, BRANCH, TOKEN));
    }

    @Test
    void createBranchWithPatchRejectsUnknownBaseCommit() {
        BizException e = assertThrows(BizException.class,
                () -> service.createBranchWithPatch(snapshotDir, "0".repeat(40), BRANCH, DIFF, "fix: demo",
                        remoteUrl, TOKEN));

        assertEquals(ErrorCode.PULL_REQUEST_NOT_ELIGIBLE, e.errorCode());
        assertTrue(e.getMessage().contains("基线 commit"), e.getMessage());
    }

    @Test
    void createBranchWithPatchMapsPushFailureAndLeavesNoRemoteBranch() {
        String missingRemote = tempDir.resolve("no-such-remote.git").toUri().toString();

        BizException e = assertThrows(BizException.class,
                () -> service.createBranchWithPatch(snapshotDir, baseSha, BRANCH, DIFF, "fix: demo", missingRemote,
                        TOKEN));

        assertEquals(ErrorCode.PULL_REQUEST_PUSH_FAILED, e.errorCode());
        assertFalse(service.remoteBranchExists(remoteUrl, BRANCH, TOKEN));
    }

    @Test
    void throwawayWorkspacesAreCleanedUpAfterSuccessAndFailure() throws IOException {
        service.createBranchWithPatch(snapshotDir, baseSha, BRANCH, DIFF, "fix: demo", remoteUrl, TOKEN);
        assertThrows(BizException.class, () -> service.createBranchWithPatch(snapshotDir, baseSha, "other-branch",
                "--- a/demo.txt\n+++ b/demo.txt\n@@ -1,3 +1,3 @@\n x\n-y\n+z\n w\n", "fix: bad", remoteUrl, TOKEN));

        Path snapshots = workspaceManager.root().resolve("snapshots");
        try (Stream<Path> children = Files.list(snapshots)) {
            assertEquals(0, children.count());
        }
    }

    @Test
    void snapshotWorkspaceIsNotModifiedByCreation() throws Exception {
        String headBefore;
        try (Git git = Git.open(snapshotDir.toFile())) {
            headBefore = git.getRepository().resolve(Constants.HEAD).getName();
        }
        service.createBranchWithPatch(snapshotDir, baseSha, BRANCH, DIFF, "fix: demo", remoteUrl, TOKEN);

        try (Git git = Git.open(snapshotDir.toFile())) {
            assertEquals(headBefore, git.getRepository().resolve(Constants.HEAD).getName());
            assertTrue(git.status().call().isClean());
            assertEquals("line1\nline2\nline3\n",
                    Files.readString(snapshotDir.resolve("demo.txt"), StandardCharsets.UTF_8)
                            .replace("\r\n", "\n"));
        }
    }

    @Test
    void deleteRemoteBranchRemovesCreatedBranch() {
        service.createBranchWithPatch(snapshotDir, baseSha, BRANCH, DIFF, "fix: demo", remoteUrl, TOKEN);
        assertTrue(service.remoteBranchExists(remoteUrl, BRANCH, TOKEN));

        service.deleteRemoteBranch(remoteUrl, BRANCH, TOKEN);

        assertFalse(service.remoteBranchExists(remoteUrl, BRANCH, TOKEN));
    }

    @Test
    void deleteRemoteBranchMapsFailureToPushFailed() {
        BizException e = assertThrows(BizException.class,
                () -> service.deleteRemoteBranch(tempDir.resolve("missing.git").toUri().toString(), BRANCH, TOKEN));

        assertEquals(ErrorCode.PULL_REQUEST_PUSH_FAILED, e.errorCode());
    }
}
