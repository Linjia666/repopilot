package com.lin.repopilot.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.InvestigationStepMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.CreateInvestigationRequest;
import com.lin.repopilot.model.dto.EvidenceRef;
import com.lin.repopilot.model.dto.InvestigationReport;
import com.lin.repopilot.model.dto.InvestigationStepView;
import com.lin.repopilot.model.dto.InvestigationSummaryView;
import com.lin.repopilot.model.dto.InvestigationTaskView;
import com.lin.repopilot.model.entity.IndexJob;
import com.lin.repopilot.model.entity.InvestigationStep;
import com.lin.repopilot.model.entity.InvestigationTask;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InvestigationService {

    private static final Logger log = LoggerFactory.getLogger(InvestigationService.class);
    private static final int LIST_LIMIT = 50;
    private static final TypeReference<List<EvidenceRef>> EVIDENCE_REF_LIST = new TypeReference<>() {
    };

    private final SnapshotMapper snapshotMapper;
    private final IndexJobMapper indexJobMapper;
    private final InvestigationTaskMapper taskMapper;
    private final InvestigationStepMapper stepMapper;
    private final AppProperties properties;
    private final InvestigationLlmClient llmClient;
    private final ThreadPoolTaskExecutor investigationExecutor;
    private final InvestigationWorker investigationWorker;
    private final RepositoryMutationLock mutationLock;
    private final ObjectMapper objectMapper;

    public InvestigationService(SnapshotMapper snapshotMapper, IndexJobMapper indexJobMapper,
                                InvestigationTaskMapper taskMapper, InvestigationStepMapper stepMapper,
                                AppProperties properties, InvestigationLlmClient llmClient,
                                @Qualifier("investigationExecutor") ThreadPoolTaskExecutor investigationExecutor,
                                InvestigationWorker investigationWorker, RepositoryMutationLock mutationLock,
                                ObjectMapper objectMapper) {
        this.snapshotMapper = snapshotMapper;
        this.indexJobMapper = indexJobMapper;
        this.taskMapper = taskMapper;
        this.stepMapper = stepMapper;
        this.properties = properties;
        this.llmClient = llmClient;
        this.investigationExecutor = investigationExecutor;
        this.investigationWorker = investigationWorker;
        this.mutationLock = mutationLock;
        this.objectMapper = objectMapper.copy().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    public InvestigationTaskView startInvestigation(CreateInvestigationRequest request) {
        if (request == null || request.snapshotId() == null) {
            throw invalid("参数 snapshotId 不能为空");
        }
        String question = request.question() == null ? "" : request.question().trim();
        int maxQuestionChars = properties.getInvestigation().getMaxQuestionChars();
        if (question.isEmpty()) {
            throw invalid("参数 question 不能为空");
        }
        if (question.length() > maxQuestionChars) {
            throw invalid("问题描述长度不能超过 " + maxQuestionChars + " 字符");
        }
        Long snapshotId = request.snapshotId();
        AppProperties.Investigation cfg = properties.getInvestigation();
        Long taskId;
        // Each mapper call auto-commits (this method is intentionally not @Transactional): the worker
        // thread must see the committed PENDING row as soon as it is submitted, inside the lock that
        // excludes concurrent snapshot/repository deletion.
        synchronized (mutationLock) {
            RepositorySnapshot snapshot = snapshotMapper.findById(snapshotId);
            if (snapshot == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "快照不存在");
            }
            IndexJob indexJob = indexJobMapper.findLatestSuccessBySnapshotId(snapshotId);
            if (indexJob == null) {
                throw new BizException(ErrorCode.INDEX_NOT_READY, "快照尚未建立可用索引，请先建立索引");
            }
            InvestigationTask task = new InvestigationTask();
            task.setSnapshotId(snapshotId);
            task.setIndexJobId(indexJob.getId());
            task.setQuestion(question);
            task.setStatus("PENDING");
            task.setModelName(llmClient.modelName() == null ? cfg.getModel().trim() : llmClient.modelName());
            task.setMaxSteps(cfg.getMaxSteps());
            task.setMaxDurationSeconds(cfg.getMaxDurationSeconds());
            try {
                taskMapper.insert(task);
            } catch (DataIntegrityViolationException e) {
                throw new BizException(ErrorCode.NOT_FOUND, "快照不存在");
            }
            taskId = task.getId();
            if (!llmClient.isConfigured()) {
                taskMapper.markTerminated(taskId, "FAILED", ErrorCode.LLM_NOT_CONFIGURED.name(),
                        "未配置 BIGMODEL_API_KEY 环境变量，调查任务无法调用模型", 0L, LocalDateTime.now());
            } else {
                try {
                    investigationExecutor.execute(() -> investigationWorker.runJob(taskId));
                } catch (RejectedExecutionException e) {
                    taskMapper.markTerminated(taskId, "FAILED", ErrorCode.INVESTIGATION_FAILED.name(),
                            "调查任务队列已满（队列容量 " + cfg.getQueueCapacity() + "），任务被拒绝执行",
                            0L, LocalDateTime.now());
                }
            }
        }
        return getTask(taskId);
    }

    @Transactional(readOnly = true)
    public InvestigationTaskView getTask(Long taskId) {
        InvestigationTask task = requireTask(taskId);
        InvestigationReport report = parseReport(task);
        return toTaskView(task, report);
    }

    @Transactional(readOnly = true)
    public List<InvestigationSummaryView> listTasks(Long snapshotId) {
        if (snapshotId != null && snapshotMapper.findById(snapshotId) == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "快照不存在");
        }
        return taskMapper.findSummaries(snapshotId, LIST_LIMIT).stream()
                .map(s -> new InvestigationSummaryView(s.id(), s.snapshotId(), s.indexJobId(), s.question(),
                        s.status(), s.modelName(), s.stepCount(), s.llmRounds(), s.toolCallCount(),
                        s.duplicateCallCount(), s.durationMs(), s.errorCode(), s.errorMessage(),
                        s.createdAt(), s.startedAt(), s.finishedAt()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<InvestigationStepView> getSteps(Long taskId, int afterSeq) {
        if (afterSeq < 0) {
            throw invalid("参数 afterSeq 必须 >= 0");
        }
        requireTask(taskId);
        List<InvestigationStepView> views = new ArrayList<>();
        for (InvestigationStep step : stepMapper.findByTaskIdAfter(taskId, afterSeq)) {
            views.add(new InvestigationStepView(step.getId(), step.getTaskId(), nvl(step.getSeq()),
                    step.getStepType(), step.getToolName(), step.getToolArgs(), step.getResultSummary(),
                    step.getResultStatus(), parseEvidenceRefs(step.getEvidenceRefs()),
                    step.getDurationMs(), step.getCreatedAt()));
        }
        return views;
    }

    private InvestigationTask requireTask(Long taskId) {
        InvestigationTask task = taskMapper.findById(taskId);
        if (task == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "调查任务不存在");
        }
        return task;
    }

    private InvestigationReport parseReport(InvestigationTask task) {
        if (!"CONCLUDED".equals(task.getStatus()) || task.getReportJson() == null
                || task.getReportJson().isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(task.getReportJson(), InvestigationReport.class);
        } catch (Exception e) {
            log.warn("Failed to parse report JSON for investigation task {}: {}", task.getId(),
                    e.getClass().getSimpleName());
            return null;
        }
    }

    private List<EvidenceRef> parseEvidenceRefs(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<EvidenceRef> refs = objectMapper.readValue(json, EVIDENCE_REF_LIST);
            return refs == null ? List.of() : refs;
        } catch (Exception e) {
            log.warn("Failed to parse step evidence refs: {}", e.getClass().getSimpleName());
            return List.of();
        }
    }

    private InvestigationTaskView toTaskView(InvestigationTask task, InvestigationReport report) {
        return new InvestigationTaskView(task.getId(), task.getSnapshotId(), task.getIndexJobId(),
                task.getQuestion(), task.getStatus(), task.getModelName(), nvl(task.getMaxSteps()),
                nvl(task.getMaxDurationSeconds()), nvl(task.getStepCount()), nvl(task.getLlmRounds()),
                nvl(task.getToolCallCount()), nvl(task.getDuplicateCallCount()), task.getDurationMs(),
                task.getErrorCode(), task.getErrorMessage(), task.getCreatedAt(), task.getStartedAt(),
                task.getFinishedAt(), report);
    }

    private static int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_PARAMETER, message);
    }
}
