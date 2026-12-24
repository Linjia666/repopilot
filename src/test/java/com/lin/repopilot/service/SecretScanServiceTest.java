package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.SecretFindingMapper;
import com.lin.repopilot.mapper.SecretScanMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.SecretFindingsView;
import com.lin.repopilot.model.entity.IndexJob;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import com.lin.repopilot.model.entity.SecretFinding;
import com.lin.repopilot.model.entity.SecretScan;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SecretScanServiceTest {

    private SnapshotMapper snapshotMapper;
    private IndexJobMapper indexJobMapper;
    private SecretScanMapper secretScanMapper;
    private SecretFindingMapper secretFindingMapper;
    private SecretScanService service;

    @BeforeEach
    void setUp() {
        snapshotMapper = mock(SnapshotMapper.class);
        indexJobMapper = mock(IndexJobMapper.class);
        secretScanMapper = mock(SecretScanMapper.class);
        secretFindingMapper = mock(SecretFindingMapper.class);
        service = new SecretScanService(snapshotMapper, indexJobMapper, secretScanMapper, secretFindingMapper);
    }

    @Test
    void rejectsMissingSnapshotAndMissingIndex() {
        when(snapshotMapper.findById(9L)).thenReturn(null);
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BizException.class, () -> service.getFindings(9L)).errorCode());

        when(snapshotMapper.findById(8L)).thenReturn(new RepositorySnapshot());
        when(indexJobMapper.findLatestSuccessBySnapshotId(8L)).thenReturn(null);
        assertEquals(ErrorCode.INDEX_NOT_READY,
                assertThrows(BizException.class, () -> service.getFindings(8L)).errorCode());
    }

    @Test
    void returnsScannedFalseForLegacyIndexWithoutSummary() {
        when(snapshotMapper.findById(6L)).thenReturn(new RepositorySnapshot());
        IndexJob job = new IndexJob();
        job.setId(3L);
        when(indexJobMapper.findLatestSuccessBySnapshotId(6L)).thenReturn(job);
        when(secretScanMapper.findByIndexJobId(3L)).thenReturn(null);

        SecretFindingsView view = service.getFindings(6L);

        assertEquals(6L, view.snapshotId());
        assertEquals(3L, view.indexJobId());
        assertFalse(view.scanned());
        assertTrue(view.findings().isEmpty());
        assertEquals(0, view.findingCount());
    }

    @Test
    void returnsSummaryAndMaskedFindingsForLatestJob() {
        when(snapshotMapper.findById(6L)).thenReturn(new RepositorySnapshot());
        IndexJob job = new IndexJob();
        job.setId(7L);
        when(indexJobMapper.findLatestSuccessBySnapshotId(6L)).thenReturn(job);
        SecretScan scan = new SecretScan();
        scan.setIndexJobId(7L);
        scan.setFilesScanned(12);
        scan.setFilesSkippedSensitive(3);
        scan.setFindingCount(1);
        scan.setTruncated(false);
        when(secretScanMapper.findByIndexJobId(7L)).thenReturn(scan);
        SecretFinding finding = new SecretFinding();
        finding.setIndexJobId(7L);
        finding.setPath("src/A.java");
        finding.setLineNo(8);
        finding.setFindingType("PASSWORD");
        finding.setMaskedSnippet("Fa***23");
        when(secretFindingMapper.findByIndexJobId(7L)).thenReturn(List.of(finding));

        SecretFindingsView view = service.getFindings(6L);

        assertTrue(view.scanned());
        assertEquals(7L, view.indexJobId());
        assertEquals(12, view.filesScanned());
        assertEquals(3, view.filesSkippedSensitive());
        assertEquals(1, view.findingCount());
        assertFalse(view.truncated());
        assertEquals(1, view.findings().size());
        assertEquals("src/A.java", view.findings().get(0).path());
        assertEquals(8, view.findings().get(0).line());
        assertEquals("PASSWORD", view.findings().get(0).type());
        assertEquals("Fa***23", view.findings().get(0).maskedSnippet());
    }
}
