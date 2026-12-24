package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.SecretFindingMapper;
import com.lin.repopilot.mapper.SecretScanMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.SecretFindingView;
import com.lin.repopilot.model.dto.SecretFindingsView;
import com.lin.repopilot.model.entity.IndexJob;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import com.lin.repopilot.model.entity.SecretFinding;
import com.lin.repopilot.model.entity.SecretScan;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * Read service for content-level secret scan results. Results belong to the latest successful
 * index version; sensitive files are never read and never appear here. Only masked snippets are
 * exposed.
 */
@Service
public class SecretScanService {

    private final SnapshotMapper snapshotMapper;
    private final IndexJobMapper indexJobMapper;
    private final SecretScanMapper secretScanMapper;
    private final SecretFindingMapper secretFindingMapper;

    public SecretScanService(SnapshotMapper snapshotMapper, IndexJobMapper indexJobMapper,
                             SecretScanMapper secretScanMapper, SecretFindingMapper secretFindingMapper) {
        this.snapshotMapper = snapshotMapper;
        this.indexJobMapper = indexJobMapper;
        this.secretScanMapper = secretScanMapper;
        this.secretFindingMapper = secretFindingMapper;
    }

    public SecretFindingsView getFindings(Long snapshotId) {
        RepositorySnapshot snapshot = snapshotMapper.findById(snapshotId);
        if (snapshot == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "快照不存在");
        }
        IndexJob job = indexJobMapper.findLatestSuccessBySnapshotId(snapshotId);
        if (job == null) {
            throw new BizException(ErrorCode.INDEX_NOT_READY, "快照尚未建立可用索引，请先建立索引");
        }
        SecretScan scan = secretScanMapper.findByIndexJobId(job.getId());
        if (scan == null) {
            return new SecretFindingsView(snapshotId, job.getId(), false, 0, 0, 0, false, List.of());
        }
        List<SecretFinding> rows = secretFindingMapper.findByIndexJobId(job.getId());
        List<SecretFindingView> findings = rows.stream()
                .map(row -> new SecretFindingView(row.getPath(), nvl(row.getLineNo()),
                        row.getFindingType(), row.getMaskedSnippet()))
                .toList();
        return new SecretFindingsView(snapshotId, job.getId(), true, nvl(scan.getFilesScanned()),
                nvl(scan.getFilesSkippedSensitive()), nvl(scan.getFindingCount()),
                Boolean.TRUE.equals(scan.getTruncated()), findings);
    }

    private static int nvl(Integer value) {
        return value == null ? 0 : value;
    }
}
