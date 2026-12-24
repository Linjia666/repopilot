package com.lin.repopilot.service;

import com.lin.repopilot.config.AppProperties;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Immutable description of one sandbox run. All values come from server configuration, the
 * database patch row and the validated snapshot workspace path; the diff is sent over stdin and
 * never passed as a process argument.
 */
public record SandboxRunRequest(
        Long validationId,
        Path snapshotDir,
        String diffText,
        String dockerCommand,
        String image,
        Path mavenRepoPath,
        int memoryMb,
        int cpus,
        int pidsLimit,
        int tmpTmpfsMb,
        int workTmpfsMb,
        int applyTimeoutSeconds,
        int compileTimeoutSeconds,
        int testTimeoutSeconds,
        int hardTimeoutSeconds,
        int maxLogChars) {

    public static SandboxRunRequest of(Long validationId, Path snapshotDir, String diffText,
                                       AppProperties.Sandbox cfg) {
        return new SandboxRunRequest(validationId, snapshotDir, diffText, cfg.getDockerCommand(),
                cfg.getImage(), resolveMavenRepo(cfg), cfg.getMemoryMb(), cfg.getCpus(), cfg.getPidsLimit(),
                cfg.getTmpTmpfsMb(), cfg.getWorkTmpfsMb(), cfg.getApplyTimeoutSeconds(),
                cfg.getCompileTimeoutSeconds(), cfg.getTestTimeoutSeconds(), cfg.getHardTimeoutSeconds(),
                cfg.getMaxLogChars());
    }

    public static Path resolveMavenRepo(AppProperties.Sandbox cfg) {
        String configured = cfg.getMavenRepoPath();
        if (configured == null || configured.isBlank()) {
            return Paths.get(System.getProperty("user.home"), ".m2", "repository").toAbsolutePath().normalize();
        }
        return Paths.get(configured).toAbsolutePath().normalize();
    }
}
