package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.TreeEntry;
import com.lin.repopilot.model.entity.IndexJob;
import com.lin.repopilot.model.entity.IndexedFile;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class IndexWorker {

    private static final Logger log = LoggerFactory.getLogger(IndexWorker.class);
    private static final int MAX_ERROR_MESSAGE_LENGTH = 500;

    private final AppProperties properties;
    private final SnapshotMapper snapshotMapper;
    private final IndexJobMapper indexJobMapper;
    private final WorkspaceManager workspaceManager;
    private final GitTreeInspector gitTreeInspector;
    private final JavaCodeAnalyzer javaCodeAnalyzer;
    private final IndexPersistenceService persistenceService;
    private final SecretScanner secretScanner;

    public IndexWorker(AppProperties properties, SnapshotMapper snapshotMapper, IndexJobMapper indexJobMapper,
                       WorkspaceManager workspaceManager, GitTreeInspector gitTreeInspector,
                       JavaCodeAnalyzer javaCodeAnalyzer, IndexPersistenceService persistenceService,
                       SecretScanner secretScanner) {
        this.properties = properties;
        this.snapshotMapper = snapshotMapper;
        this.indexJobMapper = indexJobMapper;
        this.workspaceManager = workspaceManager;
        this.gitTreeInspector = gitTreeInspector;
        this.javaCodeAnalyzer = javaCodeAnalyzer;
        this.persistenceService = persistenceService;
        this.secretScanner = secretScanner;
    }

    public void runJob(Long jobId) {
        long startedNanos = System.nanoTime();
        IndexJob job = indexJobMapper.findById(jobId);
        if (job == null || !"PENDING".equals(job.getStatus())) {
            return;
        }
        try {
            RepositorySnapshot snapshot = snapshotMapper.findById(job.getSnapshotId());
            if (snapshot == null) {
                throw new BizException(ErrorCode.INDEX_FAILED, "快照不存在");
            }
            Path workspaceDir = workspaceManager.resolveWithinRoot(snapshot.getWorkspacePath());
            List<TreeEntry> entries = gitTreeInspector.listAllEntries(workspaceDir, snapshot.getCommitSha());
            if (indexJobMapper.markIndexing(jobId, LocalDateTime.now(), entries.size()) == 0) {
                return;
            }
            ensureDiskSpace();

            List<IndexedFile> files = new ArrayList<>(entries.size());
            List<JavaCodeAnalyzer.SourceInput> javaInputs = new ArrayList<>();
            List<SecretScanner.ScanFile> scanFiles = new ArrayList<>();
            int skippedSensitiveEntries = 0;
            int processed = 0;
            int progressEvery = Math.max(10, entries.size() / 20);
            for (TreeEntry entry : entries) {
                IndexedFile file = classifyAndRead(entry, workspaceDir, snapshot.getCommitSha(), javaInputs,
                        scanFiles);
                if (Boolean.TRUE.equals(entry.sensitive())) {
                    skippedSensitiveEntries++;
                }
                collectConfigForScan(entry, workspaceDir, snapshot.getCommitSha(), scanFiles);
                file.setIndexJobId(jobId);
                files.add(file);
                processed++;
                if (processed == entries.size() || processed % progressEvery == 0) {
                    indexJobMapper.updateProgress(jobId, processed);
                }
            }
            SecretScanner.ScanResult secretScan = secretScanner.scan(scanFiles, skippedSensitiveEntries,
                    properties.getSecret());

            JavaCodeAnalyzer.AnalysisResult analysis = javaCodeAnalyzer.analyze(javaInputs);
            int parsed = 0;
            int parseFailed = 0;
            int skipped = 0;
            int skippedSensitive = 0;
            for (IndexedFile file : files) {
                if ("PARSED".equals(file.getParseStatus())) {
                    JavaCodeAnalyzer.FileOutcome outcome = analysis.outcomes().get(file.getPath());
                    if (outcome == null || !outcome.parsed()) {
                        file.setParseStatus("PARSE_FAILED");
                        file.setParseError(outcome == null || outcome.parseError() == null
                                ? "解析失败（无详细信息）" : outcome.parseError());
                    }
                }
                switch (file.getParseStatus()) {
                    case "PARSED" -> parsed++;
                    case "PARSE_FAILED" -> parseFailed++;
                    case "SKIPPED_SENSITIVE" -> skippedSensitive++;
                    default -> skipped++;
                }
            }

            long durationMs = (System.nanoTime() - startedNanos) / 1_000_000L;
            persistenceService.switchIndex(jobId, snapshot.getId(), files, analysis.symbols(), analysis.calls(),
                    parsed, parseFailed, skipped, skippedSensitive, analysis.resolvedCount(),
                    analysis.unresolvedCount(), durationMs, LocalDateTime.now(), secretScan);
            log.info("Index job {} succeeded for snapshot {}: total={}, parsed={}, parseFailed={}, skipped={}, "
                            + "skippedSensitive={}, symbols={}, callEdges={}, resolved={}, unresolved={}, "
                            + "secretFindings={}, secretTruncated={}, durationMs={}",
                    jobId, snapshot.getId(), entries.size(), parsed, parseFailed, skipped, skippedSensitive,
                    analysis.symbols().size(), analysis.calls().size(), analysis.resolvedCount(),
                    analysis.unresolvedCount(), secretScan.findings().size(), secretScan.truncated(), durationMs);
        } catch (BizException e) {
            fail(jobId, e.getMessage(), startedNanos);
        } catch (Exception e) {
            String message = e.getClass().getSimpleName()
                    + (e.getMessage() == null || e.getMessage().isBlank() ? "" : ": " + e.getMessage());
            fail(jobId, "索引失败：" + message, startedNanos);
        }
    }

    private IndexedFile classifyAndRead(TreeEntry entry, Path workspaceDir, String commitSha,
                                        List<JavaCodeAnalyzer.SourceInput> javaInputs,
                                        List<SecretScanner.ScanFile> scanFiles) {
        IndexedFile file = new IndexedFile();
        file.setPath(entry.path());
        file.setSizeBytes(entry.size() == null ? 0L : entry.size());
        if ("SYMLINK".equals(entry.type()) || "SUBMODULE".equals(entry.type())) {
            file.setParseStatus("SKIPPED");
            return file;
        }
        if (entry.sensitive()) {
            // Sensitive files are never opened or decoded.
            file.setParseStatus("SKIPPED_SENSITIVE");
            return file;
        }
        String language = Languages.detect(entry.path());
        file.setLanguage(language);
        if (!Languages.JAVA.equals(language)) {
            // Metadata only: non-Java files are never read, so line_count stays null.
            file.setParseStatus("SKIPPED");
            return file;
        }
        try {
            byte[] bytes = gitTreeInspector.readBlob(workspaceDir, commitSha, entry.path());
            file.setSizeBytes((long) bytes.length);
            String content = TextLines.decodeUtf8(bytes);
            if (TextLines.containsNul(content)) {
                file.setParseStatus("PARSE_FAILED");
                file.setParseError("文件包含 NUL 字节，疑似二进制文件");
                return file;
            }
            file.setLineCount(TextLines.lineCount(content));
            // Provisional; JavaCodeAnalyzer's parse outcome decides PARSED vs PARSE_FAILED.
            file.setParseStatus("PARSED");
            javaInputs.add(new JavaCodeAnalyzer.SourceInput(entry.path(), content));
            scanFiles.add(new SecretScanner.ScanFile(entry.path(), content));
        } catch (CharacterCodingException e) {
            file.setParseStatus("PARSE_FAILED");
            file.setParseError("文件不是有效的 UTF-8 文本");
        } catch (BizException e) {
            file.setParseStatus("PARSE_FAILED");
            file.setParseError(sanitize(e.getMessage()));
        } catch (IOException e) {
            file.setParseStatus("PARSE_FAILED");
            file.setParseError("读取 Git blob 失败：" + e.getClass().getSimpleName());
        }
        return file;
    }

    /**
     * Reads non-sensitive configuration files only for content-level secret scanning. Non-Java
     * indexed_file rows keep their metadata-only semantics (status SKIPPED, line_count null).
     * Sensitive names and symlinks/submodules are never read.
     */
    private void collectConfigForScan(TreeEntry entry, Path workspaceDir, String commitSha,
                                      List<SecretScanner.ScanFile> scanFiles) {
        if (!"FILE".equals(entry.type()) || Boolean.TRUE.equals(entry.sensitive())) {
            return;
        }
        String language = Languages.detect(entry.path());
        if (Languages.JAVA.equals(language) || !SecretScanner.isSecretScanConfig(entry.path())) {
            return;
        }
        long maxBytes = properties.getSecret().getMaxFileBytes();
        if (entry.size() != null && entry.size() > maxBytes) {
            return;
        }
        try {
            byte[] bytes = gitTreeInspector.readBlob(workspaceDir, commitSha, entry.path());
            if (bytes.length > maxBytes) {
                return;
            }
            String content = TextLines.decodeUtf8(bytes);
            if (TextLines.containsNul(content)) {
                return;
            }
            scanFiles.add(new SecretScanner.ScanFile(entry.path(), content));
        } catch (IOException | BizException e) {
            // Config files that fail read/decode checks are simply not scanned.
        }
    }

    private void ensureDiskSpace() {
        long minFreeBytes = properties.getIndex().getMinFreeMb() * 1024L * 1024L;
        long usableBytes = workspaceManager.usableSpaceBytes();
        if (usableBytes < minFreeBytes) {
            throw new BizException(ErrorCode.INDEX_FAILED,
                    "磁盘剩余空间不足（可用 " + usableBytes + " 字节，阈值 "
                            + properties.getIndex().getMinFreeMb() + " MB），索引中止");
        }
    }

    private void fail(Long jobId, String message, long startedNanos) {
        long durationMs = (System.nanoTime() - startedNanos) / 1_000_000L;
        String safeMessage = sanitize(message);
        try {
            indexJobMapper.markFailed(jobId, ErrorCode.INDEX_FAILED.name(), safeMessage, durationMs,
                    LocalDateTime.now());
        } catch (Exception e) {
            log.warn("Failed to mark index job {} as FAILED: {}", jobId, e.getClass().getSimpleName());
        }
        log.warn("Index job {} failed: {} (durationMs={})", jobId, safeMessage, durationMs);
    }

    private static String sanitize(String message) {
        if (message == null) {
            return null;
        }
        String singleLine = message.replaceAll("[\\r\\n\\t]+", " ").trim();
        return singleLine.length() <= MAX_ERROR_MESSAGE_LENGTH
                ? singleLine
                : singleLine.substring(0, MAX_ERROR_MESSAGE_LENGTH);
    }
}
