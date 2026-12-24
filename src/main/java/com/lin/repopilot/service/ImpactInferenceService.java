package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.ImpactAnalysisMapper;
import com.lin.repopilot.model.dto.ImpactAnalysisView;
import com.lin.repopilot.model.dto.ImpactOperatorRequest;
import com.lin.repopilot.model.entity.ImpactAnalysis;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

/**
 * Optional LLM inference orchestration. Unconfigured model keys never call the model and never
 * fabricate inference items (status SKIPPED_NO_LLM, static facts kept). When configured, the
 * request transitions NOT_REQUESTED/SKIPPED_NO_LLM/FAILED to PENDING and queues the worker once;
 * PENDING/GENERATING/READY requests are idempotent and never enqueue again.
 */
@Service
public class ImpactInferenceService {

    private final ImpactAnalysisService analysisService;
    private final ImpactAnalysisMapper analysisMapper;
    private final ImpactInferenceWorker worker;
    private final InvestigationLlmClient llmClient;
    private final Executor impactExecutor;
    private final BusinessContextSupport support;

    public ImpactInferenceService(ImpactAnalysisService analysisService, ImpactAnalysisMapper analysisMapper,
                                  ImpactInferenceWorker worker, InvestigationLlmClient llmClient,
                                  @Qualifier("impactExecutor") Executor impactExecutor,
                                  BusinessContextSupport support) {
        this.analysisService = analysisService;
        this.analysisMapper = analysisMapper;
        this.worker = worker;
        this.llmClient = llmClient;
        this.impactExecutor = impactExecutor;
        this.support = support;
    }

    public InferenceResult requestInference(Long analysisId, ImpactOperatorRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_PARAMETER, "请求体不能为空");
        }
        support.requireActor(request.operator(), "操作者 operator");
        ImpactAnalysis analysis = analysisService.requireActiveAnalysis(analysisId);
        String modelName = llmClient.modelName();
        if (!llmClient.isConfigured()) {
            if (!isActiveOrReady(analysis.getInferenceStatus())) {
                analysisMapper.markInferenceSkipped(analysisId, modelName,
                        "未配置 BIGMODEL_API_KEY，未调用模型，未生成任何推断项；静态事实保持不变");
            }
            return new InferenceResult(false, analysisService.getAnalysisView(analysisId));
        }
        if (isActiveOrReady(analysis.getInferenceStatus())) {
            return new InferenceResult(true, analysisService.getAnalysisView(analysisId));
        }
        int rows = analysisMapper.markInferencePending(analysisId, modelName);
        if (rows == 1) {
            try {
                impactExecutor.execute(() -> worker.runJob(analysisId));
            } catch (RejectedExecutionException e) {
                analysisMapper.markInferenceFailed(analysisId, "INFERENCE_FAILED",
                        "模型推断队列已满（队列容量 2），任务被拒绝执行", null);
            }
        }
        return new InferenceResult(true, analysisService.getAnalysisView(analysisId));
    }

    private static boolean isActiveOrReady(String status) {
        return "PENDING".equals(status) || "GENERATING".equals(status) || "READY".equals(status);
    }

    /** configured=true means the model is configured (HTTP 202); false means SKIPPED_NO_LLM (HTTP 200). */
    public record InferenceResult(boolean configured, ImpactAnalysisView analysis) {
    }
}
