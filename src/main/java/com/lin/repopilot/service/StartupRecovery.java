package com.lin.repopilot.service;

import com.lin.repopilot.mapper.CloneJobMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import java.time.LocalDateTime;
import java.util.HashSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * On startup, marks jobs left in PENDING/CLONING by a previous process as FAILED and removes
 * snapshot workspaces that no committed snapshot row references.
 */
@Component
public class StartupRecovery implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StartupRecovery.class);

    private final CloneJobMapper cloneJobMapper;
    private final SnapshotMapper snapshotMapper;
    private final WorkspaceManager workspaceManager;

    public StartupRecovery(CloneJobMapper cloneJobMapper, SnapshotMapper snapshotMapper,
                           WorkspaceManager workspaceManager) {
        this.cloneJobMapper = cloneJobMapper;
        this.snapshotMapper = snapshotMapper;
        this.workspaceManager = workspaceManager;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            int failed = cloneJobMapper.failStaleJobs("服务重启导致任务中断，未完成的克隆已作废", LocalDateTime.now());
            if (failed > 0) {
                log.warn("Marked {} stale clone jobs as FAILED on startup", failed);
            }
            workspaceManager.cleanOrphanWorkspaces(new HashSet<>(snapshotMapper.findAllWorkspacePaths()));
        } catch (Exception e) {
            log.warn("Startup recovery failed: {}", e.getClass().getSimpleName());
        }
    }
}
