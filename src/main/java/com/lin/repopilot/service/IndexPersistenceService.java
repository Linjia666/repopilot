package com.lin.repopilot.service;

import com.lin.repopilot.mapper.CallEdgeMapper;
import com.lin.repopilot.mapper.CodeSymbolMapper;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.mapper.SecretFindingMapper;
import com.lin.repopilot.mapper.SecretScanMapper;
import com.lin.repopilot.model.entity.CallEdge;
import com.lin.repopilot.model.entity.CodeSymbol;
import com.lin.repopilot.model.entity.IndexedFile;
import com.lin.repopilot.model.entity.SecretFinding;
import com.lin.repopilot.model.entity.SecretScan;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Commits a finished index in one transaction: all child rows are written for the new job id,
 * the job becomes SUCCESS, and every previous SUCCESS version for the same snapshot is removed
 * (its rows cascade). Readers therefore only ever observe the newest committed SUCCESS version.
 */
@Service
public class IndexPersistenceService {

    private static final int BATCH_SIZE = 500;

    private final IndexJobMapper indexJobMapper;
    private final IndexedFileMapper indexedFileMapper;
    private final CodeSymbolMapper codeSymbolMapper;
    private final CallEdgeMapper callEdgeMapper;
    private final SecretScanMapper secretScanMapper;
    private final SecretFindingMapper secretFindingMapper;

    public IndexPersistenceService(IndexJobMapper indexJobMapper, IndexedFileMapper indexedFileMapper,
                                   CodeSymbolMapper codeSymbolMapper, CallEdgeMapper callEdgeMapper,
                                   SecretScanMapper secretScanMapper, SecretFindingMapper secretFindingMapper) {
        this.indexJobMapper = indexJobMapper;
        this.indexedFileMapper = indexedFileMapper;
        this.codeSymbolMapper = codeSymbolMapper;
        this.callEdgeMapper = callEdgeMapper;
        this.secretScanMapper = secretScanMapper;
        this.secretFindingMapper = secretFindingMapper;
    }

    @Transactional
    public void switchIndex(Long jobId, Long snapshotId, List<IndexedFile> files,
                            List<JavaCodeAnalyzer.SymbolDraft> symbolDrafts,
                            List<JavaCodeAnalyzer.CallDraft> callDrafts,
                            int parsed, int parseFailed, int skipped, int skippedSensitive,
                            int resolved, int unresolved, long durationMs, LocalDateTime finishedAt,
                            SecretScanner.ScanResult scanResult) {
        insertFilesInBatches(files);
        Map<String, Long> fileIdByPath = new HashMap<>();
        for (IndexedFile persisted : indexedFileMapper.findByIndexJobId(jobId)) {
            fileIdByPath.put(persisted.getPath(), persisted.getId());
        }

        long[] symbolDbIds = new long[symbolDrafts.size()];
        for (int i = 0; i < symbolDrafts.size(); i++) {
            JavaCodeAnalyzer.SymbolDraft draft = symbolDrafts.get(i);
            Long fileId = fileIdByPath.get(draft.filePath());
            if (fileId == null) {
                throw new IllegalStateException("索引文件记录缺失：" + draft.filePath());
            }
            CodeSymbol entity = new CodeSymbol();
            entity.setIndexJobId(jobId);
            entity.setFileId(fileId);
            entity.setParentSymbolId(draft.parentIndex() >= 0 ? symbolDbIds[draft.parentIndex()] : null);
            entity.setKind(draft.kind());
            entity.setName(draft.name());
            entity.setQualifiedName(draft.qualifiedName());
            entity.setSignature(draft.signature());
            entity.setQualifiedSignature(draft.qualifiedSignature());
            entity.setVisibility(draft.visibility());
            entity.setStartLine(draft.startLine());
            entity.setEndLine(draft.endLine());
            codeSymbolMapper.insert(entity);
            if (entity.getId() == null) {
                throw new IllegalStateException("保存代码符号失败");
            }
            symbolDbIds[i] = entity.getId();
        }

        List<CallEdge> batch = new ArrayList<>(BATCH_SIZE);
        for (JavaCodeAnalyzer.CallDraft draft : callDrafts) {
            Long callFileId = fileIdByPath.get(draft.filePath());
            if (callFileId == null) {
                throw new IllegalStateException("调用点文件记录缺失：" + draft.filePath());
            }
            CallEdge edge = new CallEdge();
            edge.setIndexJobId(jobId);
            edge.setCallerSymbolId(symbolDbIds[draft.callerSymbolIndex()]);
            edge.setCallFileId(callFileId);
            edge.setCallLine(draft.callLine());
            Integer targetIndex = draft.targetSymbolIndex();
            if (targetIndex != null) {
                JavaCodeAnalyzer.SymbolDraft target = symbolDrafts.get(targetIndex);
                edge.setCalleeSymbolId(symbolDbIds[targetIndex]);
                edge.setCalleeName(target.name());
                edge.setCalleeSignature(target.signature());
                edge.setCalleeQualifiedName(target.qualifiedName());
                edge.setResolutionStatus("RESOLVED");
            } else {
                edge.setCalleeSymbolId(null);
                edge.setCalleeName(draft.calleeName());
                edge.setCalleeSignature(null);
                edge.setCalleeQualifiedName(null);
                edge.setResolutionStatus("UNRESOLVED");
            }
            batch.add(edge);
            if (batch.size() == BATCH_SIZE) {
                callEdgeMapper.batchInsert(batch);
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            callEdgeMapper.batchInsert(batch);
        }

        persistSecretScan(jobId, scanResult);

        int updated = indexJobMapper.markSuccess(jobId, parsed, parseFailed, skipped, skippedSensitive,
                symbolDrafts.size(), callDrafts.size(), resolved, unresolved, durationMs, finishedAt);
        if (updated != 1) {
            throw new IllegalStateException("索引任务状态已变化，无法提交索引");
        }
        indexJobMapper.deleteOtherSuccess(snapshotId, jobId);
    }

    private void persistSecretScan(Long jobId, SecretScanner.ScanResult scanResult) {
        if (scanResult == null) {
            return;
        }
        SecretScan scan = new SecretScan();
        scan.setIndexJobId(jobId);
        scan.setFilesScanned(scanResult.filesScanned());
        scan.setFilesSkippedSensitive(scanResult.filesSkippedSensitive());
        scan.setFindingCount(scanResult.findings().size());
        scan.setTruncated(scanResult.truncated());
        secretScanMapper.insert(scan);
        List<SecretFinding> batch = new ArrayList<>(BATCH_SIZE);
        for (SecretScanner.Finding finding : scanResult.findings()) {
            SecretFinding entity = new SecretFinding();
            entity.setIndexJobId(jobId);
            entity.setPath(finding.path());
            entity.setLineNo(finding.line());
            entity.setFindingType(finding.type());
            entity.setMaskedSnippet(finding.maskedSnippet());
            batch.add(entity);
            if (batch.size() == BATCH_SIZE) {
                secretFindingMapper.batchInsert(batch);
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            secretFindingMapper.batchInsert(batch);
        }
    }

    private void insertFilesInBatches(List<IndexedFile> files) {
        List<IndexedFile> batch = new ArrayList<>(BATCH_SIZE);
        for (IndexedFile file : files) {
            batch.add(file);
            if (batch.size() == BATCH_SIZE) {
                indexedFileMapper.batchInsert(batch);
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            indexedFileMapper.batchInsert(batch);
        }
    }
}
