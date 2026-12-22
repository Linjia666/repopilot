package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.CallEdgeMapper;
import com.lin.repopilot.mapper.CodeSymbolMapper;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.CallEdgeView;
import com.lin.repopilot.model.dto.IndexJobView;
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.model.dto.SearchView;
import com.lin.repopilot.model.dto.SymbolDefinitionView;
import com.lin.repopilot.model.entity.IndexJob;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

@Service
public class IndexJobService {

    private static final int MAX_NAME_QUERY_LENGTH = 200;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int SEARCH_LIMIT = 50;
    private static final List<String> SYMBOL_KIND_LIST = List.of(
            "CLASS", "INTERFACE", "ENUM", "RECORD", "ANNOTATION", "METHOD", "CONSTRUCTOR", "FIELD");
    private static final Set<String> SYMBOL_KINDS = Set.copyOf(SYMBOL_KIND_LIST);

    private final SnapshotMapper snapshotMapper;
    private final IndexJobMapper indexJobMapper;
    private final IndexedFileMapper indexedFileMapper;
    private final CodeSymbolMapper codeSymbolMapper;
    private final CallEdgeMapper callEdgeMapper;
    private final AppProperties properties;
    private final WorkspaceManager workspaceManager;
    private final ThreadPoolTaskExecutor indexJobExecutor;
    private final IndexWorker indexWorker;
    private final RepositoryMutationLock mutationLock;

    public IndexJobService(SnapshotMapper snapshotMapper, IndexJobMapper indexJobMapper,
                           IndexedFileMapper indexedFileMapper, CodeSymbolMapper codeSymbolMapper,
                           CallEdgeMapper callEdgeMapper, AppProperties properties,
                           WorkspaceManager workspaceManager,
                           @Qualifier("indexJobExecutor") ThreadPoolTaskExecutor indexJobExecutor,
                           IndexWorker indexWorker, RepositoryMutationLock mutationLock) {
        this.snapshotMapper = snapshotMapper;
        this.indexJobMapper = indexJobMapper;
        this.indexedFileMapper = indexedFileMapper;
        this.codeSymbolMapper = codeSymbolMapper;
        this.callEdgeMapper = callEdgeMapper;
        this.properties = properties;
        this.workspaceManager = workspaceManager;
        this.indexJobExecutor = indexJobExecutor;
        this.indexWorker = indexWorker;
        this.mutationLock = mutationLock;
    }

    public IndexJobView startIndex(Long snapshotId) {
        requireSnapshot(snapshotId);
        synchronized (mutationLock) {
            requireSnapshot(snapshotId);
            IndexJob active = indexJobMapper.findActiveBySnapshotId(snapshotId);
            if (active != null) {
                return toView(active);
            }
            IndexJob job = new IndexJob();
            job.setSnapshotId(snapshotId);
            job.setStatus("PENDING");
            try {
                indexJobMapper.insert(job);
            } catch (DataIntegrityViolationException e) {
                throw new BizException(ErrorCode.NOT_FOUND, "快照不存在");
            }

            long minFreeBytes = properties.getIndex().getMinFreeMb() * 1024L * 1024L;
            long usableBytes = workspaceManager.usableSpaceBytes();
            if (usableBytes < minFreeBytes) {
                String message = "磁盘剩余空间不足（可用 " + usableBytes + " 字节，阈值 "
                        + properties.getIndex().getMinFreeMb() + " MB），任务未执行";
                indexJobMapper.markFailed(job.getId(), ErrorCode.INDEX_FAILED.name(), message, 0L,
                        LocalDateTime.now());
                return getJob(job.getId());
            }
            try {
                Long jobId = job.getId();
                indexJobExecutor.execute(() -> indexWorker.runJob(jobId));
            } catch (RejectedExecutionException e) {
                String message = "索引任务队列已满（队列容量 " + properties.getIndex().getQueueCapacity()
                        + "），任务被拒绝执行";
                indexJobMapper.markFailed(job.getId(), ErrorCode.INDEX_FAILED.name(), message, 0L,
                        LocalDateTime.now());
            }
            return getJob(job.getId());
        }
    }

    @Transactional(readOnly = true)
    public IndexJobView getLatestIndex(Long snapshotId) {
        requireSnapshot(snapshotId);
        IndexJob latest = indexJobMapper.findLatestBySnapshotId(snapshotId);
        return latest == null ? null : toView(latest);
    }

    @Transactional(readOnly = true)
    public IndexJobView getJob(Long jobId) {
        IndexJob job = indexJobMapper.findById(jobId);
        if (job == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "索引任务不存在");
        }
        return toView(job);
    }

    @Transactional(readOnly = true)
    public PageView<SymbolDefinitionView> getDefinitions(Long snapshotId, String rawName, boolean exact,
                                                         String rawKind, int page, int size) {
        validatePage(page, size);
        String name = rawName == null ? "" : rawName.trim();
        if (name.length() > MAX_NAME_QUERY_LENGTH) {
            throw invalid("参数 name 长度不能超过 " + MAX_NAME_QUERY_LENGTH);
        }
        String kind = normalizeKind(rawKind);
        IndexJob job = requireLatestSuccessJob(snapshotId);
        String exactName = null;
        String fragmentLower = null;
        if (!name.isEmpty()) {
            if (exact) {
                exactName = name;
            } else {
                fragmentLower = name.toLowerCase(Locale.ROOT);
            }
        }
        long total = codeSymbolMapper.countDefinitions(job.getId(), exactName, fragmentLower, kind);
        long offset = (long) (page - 1) * size;
        List<SymbolDefinitionView> items = total == 0 ? List.of()
                : codeSymbolMapper.findDefinitions(job.getId(), exactName, fragmentLower, kind, size, offset);
        return PageView.of(items, total, page, size);
    }

    @Transactional(readOnly = true)
    public SymbolDefinitionView getSymbol(Long snapshotId, Long symbolId) {
        IndexJob job = requireLatestSuccessJob(snapshotId);
        if (symbolId == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "符号不存在或不属于当前可用索引");
        }
        SymbolDefinitionView view = codeSymbolMapper.findViewInJob(job.getId(), symbolId);
        if (view == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "符号不存在或不属于当前可用索引");
        }
        return view;
    }

    @Transactional(readOnly = true)
    public PageView<CallEdgeView> getCallers(Long snapshotId, Long symbolId, int page, int size) {
        validatePage(page, size);
        IndexJob job = requireLatestSuccessJob(snapshotId);
        requireSymbol(job.getId(), symbolId);
        long total = callEdgeMapper.countCallers(job.getId(), symbolId);
        long offset = (long) (page - 1) * size;
        List<CallEdgeView> items = total == 0 ? List.of()
                : callEdgeMapper.findCallers(job.getId(), symbolId, size, offset);
        return PageView.of(items, total, page, size);
    }

    @Transactional(readOnly = true)
    public PageView<CallEdgeView> getCallees(Long snapshotId, Long symbolId, int page, int size) {
        validatePage(page, size);
        IndexJob job = requireLatestSuccessJob(snapshotId);
        requireSymbol(job.getId(), symbolId);
        long total = callEdgeMapper.countCallees(job.getId(), symbolId);
        long offset = (long) (page - 1) * size;
        List<CallEdgeView> items = total == 0 ? List.of()
                : callEdgeMapper.findCallees(job.getId(), symbolId, size, offset);
        return PageView.of(items, total, page, size);
    }

    @Transactional(readOnly = true)
    public SearchView search(Long snapshotId, String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            throw invalid("参数 q 不能为空");
        }
        String query = rawQuery.trim();
        if (query.length() > MAX_NAME_QUERY_LENGTH) {
            throw invalid("参数 q 长度不能超过 " + MAX_NAME_QUERY_LENGTH);
        }
        IndexJob job = requireLatestSuccessJob(snapshotId);
        String qLower = query.toLowerCase(Locale.ROOT);
        List<com.lin.repopilot.model.dto.IndexedFileView> files =
                indexedFileMapper.searchByPath(job.getId(), qLower, SEARCH_LIMIT);
        long filesTotal = indexedFileMapper.countByPath(job.getId(), qLower);
        List<SymbolDefinitionView> symbols = codeSymbolMapper.search(job.getId(), qLower, SEARCH_LIMIT);
        long symbolsTotal = codeSymbolMapper.countSearch(job.getId(), qLower);
        return new SearchView(query, job.getId(), files, filesTotal, symbols, symbolsTotal);
    }

    public IndexJob requireLatestSuccessJob(Long snapshotId) {
        requireSnapshot(snapshotId);
        IndexJob job = indexJobMapper.findLatestSuccessBySnapshotId(snapshotId);
        if (job == null) {
            throw new BizException(ErrorCode.INDEX_NOT_READY, "快照尚未建立可用索引，请先建立索引");
        }
        return job;
    }

    private void requireSymbol(Long jobId, Long symbolId) {
        if (symbolId == null || codeSymbolMapper.findViewInJob(jobId, symbolId) == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "符号不存在或不属于当前可用索引");
        }
    }

    private RepositorySnapshot requireSnapshot(Long snapshotId) {
        RepositorySnapshot snapshot = snapshotMapper.findById(snapshotId);
        if (snapshot == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "快照不存在");
        }
        return snapshot;
    }

    private static void validatePage(int page, int size) {
        if (page < 1) {
            throw invalid("参数 page 必须 >= 1");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw invalid("参数 size 必须在 1-" + MAX_PAGE_SIZE + " 之间");
        }
    }

    private static String normalizeKind(String rawKind) {
        if (rawKind == null || rawKind.isBlank()) {
            return null;
        }
        String kind = rawKind.trim().toUpperCase(Locale.ROOT);
        if (!SYMBOL_KINDS.contains(kind)) {
            throw invalid("参数 kind 非法，可选值：" + String.join("/", SYMBOL_KIND_LIST));
        }
        return kind;
    }

    private IndexJobView toView(IndexJob job) {
        int totalFiles = nvl(job.getTotalFiles());
        int processedFiles = nvl(job.getProcessedFiles());
        int parsed = nvl(job.getParsed());
        int parseFailed = nvl(job.getParseFailed());
        int skipped = nvl(job.getSkipped());
        int skippedSensitive = nvl(job.getSkippedSensitive());
        int symbolCount = nvl(job.getSymbolCount());
        int callEdgeCount = nvl(job.getCallEdgeCount());
        int resolved = nvl(job.getResolved());
        int unresolved = nvl(job.getUnresolved());
        int parsedAttempted = parsed + parseFailed;
        Double parseSuccessRate = parsedAttempted > 0 ? round4(parsed / (double) parsedAttempted) : null;
        Double callResolutionRate = callEdgeCount > 0 ? round4(resolved / (double) callEdgeCount) : null;
        IndexJob latestSuccess = indexJobMapper.findLatestSuccessBySnapshotId(job.getSnapshotId());
        return new IndexJobView(job.getId(), job.getSnapshotId(),
                latestSuccess == null ? null : latestSuccess.getId(), job.getStatus(),
                totalFiles, processedFiles, parsed, parseFailed, skipped, skippedSensitive,
                symbolCount, callEdgeCount, resolved, unresolved, parseSuccessRate, callResolutionRate,
                job.getDurationMs(), job.getErrorCode(), job.getErrorMessage(),
                job.getCreatedAt(), job.getStartedAt(), job.getFinishedAt());
    }

    private static int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    private static double round4(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_PARAMETER, message);
    }
}
