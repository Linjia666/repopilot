package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.PatchSuggestionMapper;
import com.lin.repopilot.mapper.PatchValidationMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.SandboxValidationView;
import com.lin.repopilot.model.entity.InvestigationTask;
import com.lin.repopilot.model.entity.PatchSuggestion;
import com.lin.repopilot.model.entity.PatchValidation;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.concurrent.RejectedExecutionException;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

/**
 * Runs asynchronous sandbox validation for READY patch suggestions. Nothing is ever executed on
 * the host: every apply/compile/test step happens inside a disposable Docker container created by
 * {@link SandboxRunner}. If Docker or the image is unavailable the request fails with 503 and no
 * row is created; there is no fallback to host execution. Logs are truncated and sanitized (secret
 * values masked, host paths replaced) before being stored.
 */
@Service
public class PatchValidationService {

    private static final Logger log = LoggerFactory.getLogger(PatchValidationService.class);

    private static final int MAX_ERROR_CHARS = 500;
    private static final int MAX_CODE_CHARS = 40;
    private static final Pattern ANSI = Pattern.compile("\\u001B\\[[0-9;?]*[ -/]*[@-~]");
    private static final Pattern OSC = Pattern.compile("\\u001B\\][^\\u0007]*(?:\\u0007|\\u001B\\\\)");
    private static final Pattern IMAGE_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/:@-]*");

    private final PatchValidationMapper validationMapper;
    private final PatchSuggestionMapper patchMapper;
    private final InvestigationTaskMapper taskMapper;
    private final SnapshotMapper snapshotMapper;
    private final WorkspaceManager workspaceManager;
    private final SandboxRunner sandboxRunner;
    private final AppProperties properties;
    private final ThreadPoolTaskExecutor sandboxExecutor;
    private final RepositoryMutationLock mutationLock;
    private final SecretScanner secretScanner;

    /** Optional collaborator injected via setter to keep the original 11-arg constructor compatible. */
    private TestQualityService testQualityService;

    @Autowired
    public void setTestQualityService(TestQualityService testQualityService) {
        this.testQualityService = testQualityService;
    }

    @Autowired
    public PatchValidationService(PatchValidationMapper validationMapper, PatchSuggestionMapper patchMapper,
                                  InvestigationTaskMapper taskMapper, SnapshotMapper snapshotMapper,
                                  WorkspaceManager workspaceManager, SandboxRunner sandboxRunner,
                                  AppProperties properties,
                                  @Qualifier("sandboxExecutor") ThreadPoolTaskExecutor sandboxExecutor,
                                  RepositoryMutationLock mutationLock, SecretScanner secretScanner) {
        this.validationMapper = validationMapper;
        this.patchMapper = patchMapper;
        this.taskMapper = taskMapper;
        this.snapshotMapper = snapshotMapper;
        this.workspaceManager = workspaceManager;
        this.sandboxRunner = sandboxRunner;
        this.properties = properties;
        this.sandboxExecutor = sandboxExecutor;
        this.mutationLock = mutationLock;
        this.secretScanner = secretScanner;
        validateConfig(properties.getSandbox());
    }

    static void validateConfig(AppProperties.Sandbox cfg) {
        if (cfg == null) {
            throw new IllegalStateException("repopilot.sandbox 配置缺失");
        }
        if (cfg.getImage() == null || !IMAGE_PATTERN.matcher(cfg.getImage()).matches()) {
            throw new IllegalStateException("repopilot.sandbox.image 非法");
        }
        if (cfg.getDockerCommand() == null || cfg.getDockerCommand().isBlank()) {
            throw new IllegalStateException("repopilot.sandbox.docker-command 不能为空");
        }
        if (cfg.getMemoryMb() < 256 || cfg.getMemoryMb() > 4096) {
            throw new IllegalStateException("repopilot.sandbox.memory-mb 必须在 256-4096 之间");
        }
        if (cfg.getCpus() < 1 || cfg.getCpus() > 4) {
            throw new IllegalStateException("repopilot.sandbox.cpus 必须在 1-4 之间");
        }
        if (cfg.getPidsLimit() < 32 || cfg.getPidsLimit() > 512) {
            throw new IllegalStateException("repopilot.sandbox.pids-limit 必须在 32-512 之间");
        }
        if (cfg.getWorkTmpfsMb() < 32 || cfg.getWorkTmpfsMb() > 1024
                || cfg.getTmpTmpfsMb() < 16 || cfg.getTmpTmpfsMb() > 512) {
            throw new IllegalStateException("repopilot.sandbox tmpfs 大小配置非法");
        }
        if (cfg.getApplyTimeoutSeconds() < 5 || cfg.getApplyTimeoutSeconds() > 120) {
            throw new IllegalStateException("repopilot.sandbox.apply-timeout-seconds 必须在 5-120 之间");
        }
        if (cfg.getCompileTimeoutSeconds() < 10 || cfg.getCompileTimeoutSeconds() > 900) {
            throw new IllegalStateException("repopilot.sandbox.compile-timeout-seconds 必须在 10-900 之间");
        }
        if (cfg.getTestTimeoutSeconds() < 10 || cfg.getTestTimeoutSeconds() > 1800) {
            throw new IllegalStateException("repopilot.sandbox.test-timeout-seconds 必须在 10-1800 之间");
        }
        int phases = cfg.getApplyTimeoutSeconds() + cfg.getCompileTimeoutSeconds() + cfg.getTestTimeoutSeconds();
        if (cfg.getHardTimeoutSeconds() < phases || cfg.getHardTimeoutSeconds() > 7200) {
            throw new IllegalStateException("repopilot.sandbox.hard-timeout-seconds 必须不小于各阶段超时之和且不超过 7200");
        }
        if (cfg.getMaxLogChars() < 1000 || cfg.getMaxLogChars() > 100_000) {
            throw new IllegalStateException("repopilot.sandbox.max-log-chars 必须在 1000-100000 之间");
        }
        if (cfg.getCorePoolSize() < 1 || cfg.getMaxPoolSize() < cfg.getCorePoolSize()
                || cfg.getQueueCapacity() < 0) {
            throw new IllegalStateException("repopilot.sandbox 线程池配置非法");
        }
    }

    public SandboxValidationView startValidation(Long taskId, Integer version) {
        final PatchSuggestion patch;
        synchronized (mutationLock) {
            InvestigationTask task = taskMapper.findById(taskId);
            if (task == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "调查任务不存在");
            }
            if (version != null && version < 1) {
                throw new BizException(ErrorCode.INVALID_PARAMETER, "参数 version 必须 >= 1");
            }
            patch = version == null
                    ? patchMapper.findLatestByTaskId(taskId)
                    : patchMapper.findByTaskIdAndVersion(taskId, version);
            if (patch == null) {
                throw new BizException(ErrorCode.PATCH_NOT_FOUND, version == null
                        ? "该调查任务尚未生成修复建议" : "修复建议版本 v" + version + " 不存在");
            }
            if (!"READY".equals(patch.getStatus())) {
                throw new BizException(ErrorCode.PATCH_NOT_READY,
                        "仅 READY 状态的修复建议可进行沙箱验证（当前状态：" + patch.getStatus() + "）");
            }
            if (patch.getDiffText() == null || patch.getDiffText().isBlank()) {
                throw new BizException(ErrorCode.PATCH_NOT_READY, "修复建议版本缺少 diff 内容，无法验证");
            }
            PatchValidation active = validationMapper.findActiveByPatchId(patch.getId());
            if (active != null) {
                return toView(active, patch.getVersion());
            }
            RepositorySnapshot snapshot = snapshotMapper.findById(task.getSnapshotId());
            if (snapshot == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "快照不存在");
            }
            try {
                workspaceManager.resolveWithinRoot(snapshot.getWorkspacePath());
            } catch (BizException e) {
                throw new BizException(ErrorCode.INTERNAL_ERROR, "快照工作区路径无效");
            }
        }
        // Preflight spawns docker CLI processes, so it runs outside the mutation lock; no row exists yet.
        AppProperties.Sandbox cfg = properties.getSandbox();
        String preflightError = sandboxRunner.preflight(cfg);
        if (preflightError != null) {
            throw new BizException(ErrorCode.SANDBOX_UNAVAILABLE,
                    "沙箱不可用，已拒绝执行（不会在宿主机执行构建/测试）：" + clip(preflightError, 300));
        }
        synchronized (mutationLock) {
            // Another request may have created an active validation while preflight was running.
            PatchValidation active = validationMapper.findActiveByPatchId(patch.getId());
            if (active != null) {
                return toView(active, patch.getVersion());
            }
            PatchValidation row = new PatchValidation();
            row.setPatchSuggestionId(patch.getId());
            row.setStatus("PENDING");
            row.setImage(cfg.getImage());
            validationMapper.insert(row);
            Long validationId = row.getId();
            try {
                sandboxExecutor.execute(() -> runJob(validationId));
            } catch (RejectedExecutionException e) {
                validationMapper.markFinished(validationId, "FAILED", SandboxResultClassifier.ERR_ERROR,
                        "沙箱验证队列已满（队列容量 " + cfg.getQueueCapacity() + "），任务被拒绝执行",
                        null, null, 0L, LocalDateTime.now());
            }
            PatchValidation saved = validationMapper.findById(validationId);
            return toView(saved == null ? row : saved, patch.getVersion());
        }
    }

    public SandboxValidationView getLatest(Long taskId, Integer version) {
        InvestigationTask task = taskMapper.findById(taskId);
        if (task == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "调查任务不存在");
        }
        if (version != null && version < 1) {
            throw new BizException(ErrorCode.INVALID_PARAMETER, "参数 version 必须 >= 1");
        }
        PatchSuggestion patch = version == null
                ? patchMapper.findLatestByTaskId(taskId)
                : patchMapper.findByTaskIdAndVersion(taskId, version);
        if (patch == null) {
            throw new BizException(ErrorCode.PATCH_NOT_FOUND, version == null
                    ? "该调查任务尚未生成修复建议" : "修复建议版本 v" + version + " 不存在");
        }
        PatchValidation row = validationMapper.findLatestByPatchId(patch.getId());
        if (row == null) {
            throw new BizException(ErrorCode.PATCH_VALIDATION_NOT_FOUND, "该修复建议版本尚未进行沙箱验证");
        }
        return toView(row, patch.getVersion());
    }

    /**
     * Phase 15: creates and executes one sandbox validation synchronously for an automatic repair
     * round. Preflight runs before any row is created; if Docker/image is unavailable a 503
     * BizException is thrown and nothing is persisted or executed on the host. The actual build and
     * tests still run only inside the disposable Docker container via {@link #runJob(Long)}.
     */
    public SandboxValidationView validateForRepair(Long patchId) {
        PatchSuggestion patch = patchMapper.findById(patchId);
        if (patch == null) {
            throw new BizException(ErrorCode.PATCH_NOT_FOUND, "修复建议不存在");
        }
        if (!"READY".equals(patch.getStatus()) || patch.getDiffText() == null
                || patch.getDiffText().isBlank()) {
            throw new BizException(ErrorCode.PATCH_NOT_READY,
                    "仅 READY 且 diff 非空的修复建议可进行沙箱验证（当前状态：" + patch.getStatus() + "）");
        }
        AppProperties.Sandbox cfg = properties.getSandbox();
        String preflightError = sandboxRunner.preflight(cfg);
        if (preflightError != null) {
            throw new BizException(ErrorCode.SANDBOX_UNAVAILABLE,
                    "沙箱不可用，已拒绝执行（不会在宿主机执行构建/测试）：" + clip(preflightError, 300));
        }
        Long validationId;
        synchronized (mutationLock) {
            PatchValidation active = validationMapper.findActiveByPatchId(patchId);
            if (active != null) {
                return toView(active, patch.getVersion());
            }
            PatchValidation row = new PatchValidation();
            row.setPatchSuggestionId(patchId);
            row.setStatus("PENDING");
            row.setImage(cfg.getImage());
            validationMapper.insert(row);
            validationId = row.getId();
        }
        runJob(validationId);
        PatchValidation saved = validationMapper.findById(validationId);
        return toView(saved, patch.getVersion());
    }

    /** Executes one PENDING validation. Kept public for the executor lambda and unit tests. */
    public void runJob(Long validationId) {
        long startedNanos = System.nanoTime();
        PatchValidation row = validationMapper.findById(validationId);
        if (row == null) {
            log.warn("Patch validation {} not found", validationId);
            return;
        }
        int updated = validationMapper.markRunning(validationId, LocalDateTime.now());
        if (updated != 1) {
            log.info("Patch validation {} was no longer PENDING; skipped", validationId);
            return;
        }
        try {
            executeValidation(row, startedNanos);
        } catch (RuntimeException e) {
            log.error("Patch validation {} crashed with {}", validationId, e.getClass().getName());
            finish(validationId, SandboxResultClassifier.FAILED, SandboxResultClassifier.ERR_ERROR,
                    "沙箱验证异常：" + sanitizeMessage(e.getMessage(), 300, null), null, null, startedNanos);
        }
    }

    private void executeValidation(PatchValidation row, long startedNanos) {
        Long validationId = row.getId();
        PatchSuggestion patch = patchMapper.findById(row.getPatchSuggestionId());
        if (patch == null || !"READY".equals(patch.getStatus())
                || patch.getDiffText() == null || patch.getDiffText().isBlank()) {
            finish(validationId, SandboxResultClassifier.FAILED, SandboxResultClassifier.ERR_ERROR,
                    "修复建议已不是 READY 状态或 diff 为空，无法验证", null, null, startedNanos);
            return;
        }
        InvestigationTask task = taskMapper.findById(patch.getInvestigationTaskId());
        if (task == null) {
            finish(validationId, SandboxResultClassifier.FAILED, SandboxResultClassifier.ERR_ERROR,
                    "调查任务不存在", null, null, startedNanos);
            return;
        }
        RepositorySnapshot snapshot = snapshotMapper.findById(task.getSnapshotId());
        if (snapshot == null) {
            finish(validationId, SandboxResultClassifier.FAILED, SandboxResultClassifier.ERR_ERROR,
                    "快照不存在", null, null, startedNanos);
            return;
        }
        Path snapshotDir;
        try {
            snapshotDir = workspaceManager.resolveWithinRoot(snapshot.getWorkspacePath());
        } catch (BizException e) {
            finish(validationId, SandboxResultClassifier.FAILED, SandboxResultClassifier.ERR_ERROR,
                    "快照工作区路径无效", null, null, startedNanos);
            return;
        }
        AppProperties.Sandbox cfg = properties.getSandbox();
        Path mavenRepo = SandboxRunRequest.resolveMavenRepo(cfg);
        if (!Files.isDirectory(mavenRepo)) {
            finish(validationId, SandboxResultClassifier.FAILED, SandboxResultClassifier.ERR_UNAVAILABLE,
                    "Maven 本地仓库不可用，无法离线构建", null, null, startedNanos);
            return;
        }
        SandboxRunRequest request = SandboxRunRequest.of(validationId, snapshotDir, patch.getDiffText(), cfg);
        SandboxRunResult raw;
        try {
            raw = sandboxRunner.run(request);
        } catch (RuntimeException e) {
            finish(validationId, SandboxResultClassifier.FAILED, SandboxResultClassifier.ERR_ERROR,
                    "沙箱执行异常：" + sanitizeMessage(e.getMessage(), 300, mavenRepo), null, null, startedNanos);
            return;
        }
        SandboxResultClassifier.Classified classified = SandboxResultClassifier.classify(raw);
        String logText = sanitizeLog(raw.rawOutput(), cfg.getMaxLogChars(), mavenRepo);
        boolean stored = finish(validationId, classified.status(), classified.errorCode(),
                classified.errorMessage() == null ? null : clip(classified.errorMessage(), MAX_ERROR_CHARS),
                logText, raw.exitCode(), startedNanos);
        if (stored && testQualityService != null) {
            try {
                testQualityService.persistAfterValidation(validationId, classified.status(), raw.exitCode(),
                        raw.surefireFrame());
            } catch (RuntimeException e) {
                log.error("Test quality hook failed for validation {}: {}", validationId, e.getClass().getName());
            }
        }
    }

    private boolean finish(Long validationId, String status, String errorCode, String errorMessage,
                           String logText, Integer exitCode, long startedNanos) {
        long durationMs = durationMs(startedNanos);
        try {
            int updated = validationMapper.markFinished(validationId, status, clip(errorCode, MAX_CODE_CHARS),
                    clip(errorMessage, MAX_ERROR_CHARS), logText, exitCode, durationMs, LocalDateTime.now());
            if (updated != 1) {
                log.warn("Patch validation {} was no longer active; result not persisted", validationId);
            }
            log.info("Patch validation {} finished: status={}, exitCode={}, durationMs={}",
                    validationId, status, exitCode, durationMs);
            return updated == 1;
        } catch (RuntimeException e) {
            log.error("Failed to persist result for patch validation {}: {}", validationId, e.getClass().getName());
            return false;
        }
    }

    private String sanitizeLog(String raw, int maxChars, Path mavenRepo) {
        String clean = normalize(raw, false, mavenRepo);
        if (clean.isBlank()) {
            return null;
        }
        if (clean.length() > maxChars) {
            String suffix = "\n…（日志已截断，原长度 " + clean.length() + " 字符）";
            int keep = Math.max(0, maxChars - suffix.length());
            clean = clean.substring(0, Math.min(keep, clean.length())) + suffix;
        }
        return clean;
    }

    private String sanitizeMessage(String raw, int maxChars, Path mavenRepo) {
        String clean = normalize(raw, true, mavenRepo);
        return clip(clean, maxChars);
    }

    private String normalize(String raw, boolean singleLine, Path mavenRepo) {
        if (raw == null) {
            return "";
        }
        String clean = raw.replace("\u0000", "");
        clean = OSC.matcher(clean).replaceAll("");
        clean = ANSI.matcher(clean).replaceAll("");
        clean = clean.replaceAll("[\\u0007\\u0008\\u001B]", "");
        clean = clean.replace("\r\n", "\n").replace('\r', '\n');
        clean = secretScanner.redactText(clean, properties.getSecret().getMaxSnippetChars());
        String root = workspaceManager.root().toString();
        clean = clean.replace(root, "<workspace>");
        clean = clean.replace(root.replace('\\', '/'), "<workspace>");
        if (mavenRepo != null) {
            String repo = mavenRepo.toString();
            clean = clean.replace(repo, "<maven-repo>");
            clean = clean.replace(repo.replace('\\', '/'), "<maven-repo>");
        }
        if (singleLine) {
            clean = clean.replaceAll("\\s+", " ").trim();
        } else {
            clean = clean.stripTrailing();
        }
        return clean;
    }

    private SandboxValidationView toView(PatchValidation row, Integer patchVersion) {
        return new SandboxValidationView(row.getId(), row.getPatchSuggestionId(),
                patchVersion == null ? 0 : patchVersion, row.getStatus(), row.getErrorCode(),
                row.getErrorMessage(), row.getLogText(), row.getExitCode(), row.getImage(),
                row.getDurationMs(), row.getCreatedAt(), row.getStartedAt(), row.getFinishedAt());
    }

    private static long durationMs(long startedNanos) {
        return Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }
}
