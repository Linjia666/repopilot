package com.lin.repopilot.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.mapper.InvestigationTaskMapper;
import com.lin.repopilot.mapper.PatchSuggestionMapper;
import com.lin.repopilot.model.dto.InvestigationReport;
import com.lin.repopilot.model.dto.PatchDownload;
import com.lin.repopilot.model.dto.PatchEditItem;
import com.lin.repopilot.model.dto.PatchSuggestionSummaryView;
import com.lin.repopilot.model.dto.PatchSuggestionView;
import com.lin.repopilot.model.dto.PatchValidationItem;
import com.lin.repopilot.model.dto.PatchValidationView;
import com.lin.repopilot.model.dto.ReportEvidenceItem;
import com.lin.repopilot.model.dto.RuntimeEvidenceBundleView;
import com.lin.repopilot.model.entity.IndexedFile;
import com.lin.repopilot.model.entity.InvestigationTask;
import com.lin.repopilot.model.entity.PatchSuggestion;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

/**
 * Generates and serves validated patch suggestions for CONCLUDED investigation tasks. The LLM only
 * proposes structured edits from the report summary plus bounded excerpts of eligible evidence
 * Java files; every edit is validated deterministically by {@link PatchEditValidator} and only
 * accepted edits are rendered into a unified diff. Nothing is applied to the snapshot workspace,
 * no build/test/command is run, and no git operation is performed. Generation runs asynchronously
 * on its own small executor; each request creates a new version while history is kept.
 */
@Service
public class PatchGenerationService {

    private static final Logger log = LoggerFactory.getLogger(PatchGenerationService.class);

    private static final int MAX_ERROR_CHARS = 500;
    private static final int MAX_CODE_CHARS = 40;
    private static final int MAX_RAW_RESPONSE_CHARS = 200_000;
    private static final int MAX_PARSED_EDITS = 200;
    private static final String STATUS_PENDING = "PENDING";
    private static final String STATUS_GENERATING = "GENERATING";
    private static final String STATUS_READY = "READY";
    private static final String STATUS_FAILED = "FAILED";
    private static final String NO_VALID_EDITS = "NO_VALID_EDITS";
    private static final String PATCH_INVALID = "PATCH_INVALID";
    private static final String PATCH_FAILED = "PATCH_FAILED";

    private static final TypeReference<List<PatchEditItem>> EDIT_LIST = new TypeReference<>() {
    };

    private final PatchSuggestionMapper patchMapper;
    private final InvestigationTaskMapper taskMapper;
    private final IndexedFileMapper indexedFileMapper;
    private final SourceService sourceService;
    private final PatchEditValidator validator;
    private final UnifiedDiffGenerator diffGenerator;
    private final PatchPromptBuilder promptBuilder;
    private final InvestigationLlmClient llmClient;
    private final AppProperties properties;
    private final ThreadPoolTaskExecutor patchExecutor;
    private final RepositoryMutationLock mutationLock;
    private final ObjectMapper objectMapper;
    private final JavaParserSettings parserSettings;

    /** Optional Phase 15 collaborators injected via setters to keep the original constructor compatible. */
    private RuntimeEvidenceService runtimeEvidenceService;
    private PatchSymbolValidator symbolValidator;

    @Autowired(required = false)
    public void setRuntimeEvidenceService(RuntimeEvidenceService runtimeEvidenceService) {
        this.runtimeEvidenceService = runtimeEvidenceService;
    }

    @Autowired(required = false)
    public void setSymbolValidator(PatchSymbolValidator symbolValidator) {
        this.symbolValidator = symbolValidator;
    }

    /** Result of one synchronous repair-round generation (includes every chat() call attempted). */
    public record GenerationOutcome(PatchSuggestion patch, int llmCalls) {
    }

    @Autowired
    public PatchGenerationService(PatchSuggestionMapper patchMapper, InvestigationTaskMapper taskMapper,
                                  IndexedFileMapper indexedFileMapper, SourceService sourceService,
                                  PatchEditValidator validator, UnifiedDiffGenerator diffGenerator,
                                  PatchPromptBuilder promptBuilder, InvestigationLlmClient llmClient,
                                  AppProperties properties,
                                  @Qualifier("patchExecutor") ThreadPoolTaskExecutor patchExecutor,
                                  RepositoryMutationLock mutationLock, ObjectMapper objectMapper,
                                  JavaParserSettings parserSettings) {
        this.patchMapper = patchMapper;
        this.taskMapper = taskMapper;
        this.indexedFileMapper = indexedFileMapper;
        this.sourceService = sourceService;
        this.validator = validator;
        this.diffGenerator = diffGenerator;
        this.promptBuilder = promptBuilder;
        this.llmClient = llmClient;
        this.properties = properties;
        this.patchExecutor = patchExecutor;
        this.mutationLock = mutationLock;
        this.objectMapper = objectMapper.copy()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        this.parserSettings = parserSettings;
        validateConfig(properties.getPatch());
    }

    static void validateConfig(AppProperties.Patch cfg) {
        if (cfg == null) {
            throw new IllegalStateException("repopilot.patch 配置缺失");
        }
        if (cfg.getMaxFiles() < 1 || cfg.getMaxFiles() > 10) {
            throw new IllegalStateException("repopilot.patch.max-files 必须在 1-10 之间");
        }
        if (cfg.getMaxEditsPerFile() < 1 || cfg.getMaxEditsPerFile() > 10) {
            throw new IllegalStateException("repopilot.patch.max-edits-per-file 必须在 1-10 之间");
        }
        if (cfg.getMaxSubmittedEdits() < 1 || cfg.getMaxSubmittedEdits() > 100) {
            throw new IllegalStateException("repopilot.patch.max-submitted-edits 必须在 1-100 之间");
        }
        if (cfg.getMaxSnippetChars() < 100 || cfg.getMaxSnippetChars() > 50_000) {
            throw new IllegalStateException("repopilot.patch.max-snippet-chars 必须在 100-50000 之间");
        }
        if (cfg.getMaxRationaleChars() < 1 || cfg.getMaxRationaleChars() > 4000) {
            throw new IllegalStateException("repopilot.patch.max-rationale-chars 必须在 1-4000 之间");
        }
        if (cfg.getContextLines() < 0 || cfg.getContextLines() > 50) {
            throw new IllegalStateException("repopilot.patch.context-lines 必须在 0-50 之间");
        }
        if (cfg.getFileContextRadius() < 0 || cfg.getFileContextRadius() > 200) {
            throw new IllegalStateException("repopilot.patch.file-context-radius 必须在 0-200 之间");
        }
        if (cfg.getMaxFileContextLines() < 1 || cfg.getMaxFileContextLines() > 1000) {
            throw new IllegalStateException("repopilot.patch.max-file-context-lines 必须在 1-1000 之间");
        }
        if (cfg.getMaxFileContextChars() < 200 || cfg.getMaxFileContextChars() > 100_000) {
            throw new IllegalStateException("repopilot.patch.max-file-context-chars 必须在 200-100000 之间");
        }
        if (cfg.getMaxInputChars() < 1000 || cfg.getMaxInputChars() > 200_000) {
            throw new IllegalStateException("repopilot.patch.max-input-chars 必须在 1000-200000 之间");
        }
        if (cfg.getMaxRepairRounds() < 0 || cfg.getMaxRepairRounds() > 3) {
            throw new IllegalStateException("repopilot.patch.max-repair-rounds 必须在 0-3 之间");
        }
        if (cfg.getMaxAutoRepairRounds() < 0 || cfg.getMaxAutoRepairRounds() > 3) {
            throw new IllegalStateException("repopilot.patch.max-auto-repair-rounds 必须在 0-3 之间");
        }
        if (cfg.getCorePoolSize() < 1 || cfg.getMaxPoolSize() < cfg.getCorePoolSize()
                || cfg.getQueueCapacity() < 0) {
            throw new IllegalStateException("repopilot.patch 线程池配置非法");
        }
    }

    public PatchSuggestionView startGeneration(Long taskId) {
        synchronized (mutationLock) {
            InvestigationTask task = taskMapper.findById(taskId);
            if (task == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "调查任务不存在");
            }
            if (!"CONCLUDED".equals(task.getStatus())) {
                throw new BizException(ErrorCode.PATCH_NOT_ALLOWED,
                        "仅 CONCLUDED 调查任务可生成修复建议（当前状态：" + task.getStatus() + "）");
            }
            InvestigationReport report = parseReport(task);
            if (report == null) {
                throw new BizException(ErrorCode.PATCH_NOT_ALLOWED, "调查任务缺少可解析的结论报告，无法生成修复建议");
            }
            Selection selection = selectEligibleFiles(task, report);
            if (selection.files().isEmpty()) {
                throw new BizException(ErrorCode.PATCH_NO_ELIGIBLE_FILES,
                        "报告中有效证据未涉及可修改的 Java 文件（需为非敏感、在快照索引中的 .java 文件）");
            }
            PatchSuggestion active = patchMapper.findActiveByTaskId(taskId);
            if (active != null) {
                return toView(active);
            }
            AppProperties.Patch cfg = properties.getPatch();
            int version = patchMapper.nextVersion(taskId);
            if (version < 1) {
                version = 1;
            }
            PatchSuggestion row = new PatchSuggestion();
            row.setInvestigationTaskId(taskId);
            row.setVersion(version);
            row.setStatus(STATUS_PENDING);
            String model = llmClient.modelName();
            row.setModelName(model == null || model.isBlank() ? properties.getInvestigation().getModel() : model);
            patchMapper.insert(row);
            Long patchId = row.getId();
            if (!llmClient.isConfigured()) {
                patchMapper.markFailed(patchId, ErrorCode.LLM_NOT_CONFIGURED.name(),
                        "未配置 BIGMODEL_API_KEY 环境变量，无法调用模型生成修复建议",
                        null, null, 0L, LocalDateTime.now());
            } else {
                try {
                    patchExecutor.execute(() -> runJob(patchId));
                } catch (RejectedExecutionException e) {
                    patchMapper.markFailed(patchId, PATCH_FAILED,
                            "修复建议生成队列已满（队列容量 " + cfg.getQueueCapacity() + "），任务被拒绝执行",
                            null, null, 0L, LocalDateTime.now());
                }
            }
            PatchSuggestion saved = patchMapper.findById(patchId);
            return toView(saved == null ? row : saved);
        }
    }

    /**
     * Phase 15: creates the next patch version and runs generation synchronously for one automatic
     * repair round. The caller (PatchRepairService) already owns serialization of the loop; this
     * method only serializes version allocation/insert with normal generation. At most two chat()
     * calls are made (one initial generation plus one JSON-format repair) regardless of the global
     * max-repair-rounds setting, so three rounds can never exceed six calls.
     */
    public GenerationOutcome generateRepairVersion(Long taskId, PatchPromptBuilder.RepairContext repairContext) {
        PatchSuggestion row = new PatchSuggestion();
        synchronized (mutationLock) {
            InvestigationTask task = taskMapper.findById(taskId);
            if (task == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "调查任务不存在");
            }
            if (!"CONCLUDED".equals(task.getStatus())) {
                throw new BizException(ErrorCode.PATCH_NOT_ALLOWED,
                        "仅 CONCLUDED 调查任务可生成修复建议（当前状态：" + task.getStatus() + "）");
            }
            int version = patchMapper.nextVersion(taskId);
            if (version < 1) {
                version = 1;
            }
            row.setInvestigationTaskId(taskId);
            row.setVersion(version);
            row.setStatus(STATUS_PENDING);
            String model = llmClient.modelName();
            row.setModelName(model == null || model.isBlank() ? properties.getInvestigation().getModel() : model);
            patchMapper.insert(row);
        }
        Long patchId = row.getId();
        if (!llmClient.isConfigured()) {
            patchMapper.markFailed(patchId, ErrorCode.LLM_NOT_CONFIGURED.name(),
                    "未配置 BIGMODEL_API_KEY 环境变量，无法调用模型生成修复建议",
                    null, null, 0L, LocalDateTime.now());
            return new GenerationOutcome(patchMapper.findById(patchId), 0);
        }
        int[] llmCalls = new int[1];
        long startedNanos = System.nanoTime();
        try {
            int updated = patchMapper.markGenerating(patchId, LocalDateTime.now());
            if (updated == 1) {
                PatchSuggestion fresh = patchMapper.findById(patchId);
                executeGeneration(fresh == null ? row : fresh, startedNanos, repairContext, 1, llmCalls);
            }
        } catch (RuntimeException e) {
            log.error("Patch generation {} crashed with {}", patchId, e.getClass().getName());
            fail(patchId, PATCH_FAILED, "修复建议生成异常：" + failureReason(e), null, null, startedNanos);
        }
        return new GenerationOutcome(patchMapper.findById(patchId), llmCalls[0]);
    }

    public PatchSuggestionView getLatest(Long taskId, Integer version) {
        requireTask(taskId);
        if (version != null && version < 1) {
            throw new BizException(ErrorCode.INVALID_PARAMETER, "参数 version 必须 >= 1");
        }
        PatchSuggestion row = version == null
                ? patchMapper.findLatestByTaskId(taskId)
                : patchMapper.findByTaskIdAndVersion(taskId, version);
        if (row == null) {
            throw new BizException(ErrorCode.PATCH_NOT_FOUND, version == null
                    ? "该调查任务尚未生成修复建议" : "修复建议版本 v" + version + " 不存在");
        }
        return toView(row);
    }

    public List<PatchSuggestionSummaryView> listVersions(Long taskId) {
        requireTask(taskId);
        return patchMapper.findByTaskId(taskId).stream()
                .map(row -> new PatchSuggestionSummaryView(row.getId(), row.getInvestigationTaskId(),
                        nvl(row.getVersion()), row.getStatus(), row.getModelName(), row.getDurationMs(),
                        row.getErrorCode(), row.getErrorMessage(), row.getCreatedAt(), row.getStartedAt(),
                        row.getFinishedAt()))
                .toList();
    }

    public PatchDownload download(Long taskId, Integer version) {
        requireTask(taskId);
        if (version != null && version < 1) {
            throw new BizException(ErrorCode.INVALID_PARAMETER, "参数 version 必须 >= 1");
        }
        PatchSuggestion row = version == null
                ? patchMapper.findLatestByTaskId(taskId)
                : patchMapper.findByTaskIdAndVersion(taskId, version);
        if (row == null) {
            throw new BizException(ErrorCode.PATCH_NOT_FOUND, version == null
                    ? "该调查任务尚未生成修复建议" : "修复建议版本 v" + version + " 不存在");
        }
        if (!STATUS_READY.equals(row.getStatus())) {
            throw new BizException(ErrorCode.PATCH_NOT_READY,
                    "修复建议尚未就绪，当前状态：" + row.getStatus());
        }
        if (row.getDiffText() == null || row.getDiffText().isBlank()) {
            throw new BizException(ErrorCode.PATCH_NOT_READY, "修复建议版本缺少 diff 内容，无法下载");
        }
        String filename = "repopilot-investigation-" + taskId + "-patch-v" + row.getVersion() + ".patch";
        return new PatchDownload(filename, row.getDiffText());
    }

    /**
     * Executes one PENDING patch generation. Kept public for the executor lambda and unit tests.
     */
    public void runJob(Long patchId) {
        long startedNanos = System.nanoTime();
        PatchSuggestion patch = patchMapper.findById(patchId);
        if (patch == null) {
            log.warn("Patch suggestion {} not found", patchId);
            return;
        }
        int updated = patchMapper.markGenerating(patchId, LocalDateTime.now());
        if (updated != 1) {
            log.info("Patch suggestion {} was no longer PENDING; skipped generation", patchId);
            return;
        }
        try {
            executeGeneration(patch, startedNanos, null, -1, new int[1]);
        } catch (RuntimeException e) {
            log.error("Patch generation {} crashed with {}", patchId, e.getClass().getName());
            fail(patchId, PATCH_FAILED, "修复建议生成异常：" + failureReason(e), null, null, startedNanos);
        }
    }

    private void executeGeneration(PatchSuggestion patch, long startedNanos,
                                   PatchPromptBuilder.RepairContext repairContext, int maxFormatRepairs,
                                   int[] llmCalls) {
        Long patchId = patch.getId();
        InvestigationTask task = taskMapper.findById(patch.getInvestigationTaskId());
        if (task == null) {
            fail(patchId, PATCH_FAILED, "调查任务不存在", null, null, startedNanos);
            return;
        }
        if (!"CONCLUDED".equals(task.getStatus())) {
            fail(patchId, PATCH_FAILED, "调查任务状态不是 CONCLUDED（" + task.getStatus() + "），无法生成修复建议",
                    null, null, startedNanos);
            return;
        }
        InvestigationReport report = parseReport(task);
        if (report == null) {
            fail(patchId, PATCH_FAILED, "调查任务结论报告不可解析", null, null, startedNanos);
            return;
        }
        Selection selection = selectEligibleFiles(task, report);
        if (selection.files().isEmpty()) {
            fail(patchId, PATCH_FAILED, "报告中有效证据未涉及可修改的 Java 文件", null, null, startedNanos);
            return;
        }
        AppProperties.Patch cfg = properties.getPatch();
        List<PatchPromptBuilder.FileInput> inputs = new ArrayList<>();
        Map<String, String> contents = new LinkedHashMap<>();
        for (EligibleFile file : selection.files()) {
            inputs.add(new PatchPromptBuilder.FileInput(file.path(), file.content(), file.ranges()));
            contents.put(file.path(), file.content());
        }
        // Runtime evidence is injected only for Phase 15 automatic repair rounds; the ordinary
        // first-version generation path keeps its pre-Phase-15 prompt (no runtime evidence).
        PatchPromptBuilder.RuntimeEvidenceInput runtimeInput = repairContext == null
                ? null : loadRuntimeEvidence(task.getId());
        PatchPromptBuilder.PromptText prompt = promptBuilder.build(report, inputs, cfg, runtimeInput,
                repairContext);
        int allowedFormatRepairs = maxFormatRepairs < 0
                ? Math.max(0, cfg.getMaxRepairRounds()) : Math.max(0, maxFormatRepairs);

        List<ChatMessage> messages = new ArrayList<>();
        messages.add(SystemMessage.from(prompt.systemPrompt()));
        messages.add(UserMessage.from(prompt.userPrompt()));
        ParsedEdits parsed = null;
        int repairsUsed = 0;
        while (true) {
            ChatResponse response;
            try {
                llmCalls[0]++;
                response = llmClient.chat(ChatRequest.builder().messages(messages).build());
            } catch (RuntimeException e) {
                fail(patchId, ErrorCode.LLM_ERROR.name(), "模型调用失败：" + failureReason(e),
                        null, null, startedNanos);
                return;
            }
            AiMessage aiMessage = response == null ? null : response.aiMessage();
            String rawText = aiMessage == null || aiMessage.text() == null ? "" : aiMessage.text();
            ParsedEdits outcome = parseEdits(rawText, cfg);
            if (outcome.ok()) {
                parsed = outcome;
                break;
            }
            if (repairsUsed < allowedFormatRepairs) {
                repairsUsed++;
                messages.add(AiMessage.from(rawText));
                messages.add(UserMessage.from(PatchPromptBuilder.repairPrompt(outcome.error())));
                continue;
            }
            fail(patchId, PATCH_INVALID, "模型输出无法解析为编辑列表：" + outcome.error(),
                    null, null, startedNanos);
            return;
        }

        PatchEditValidator.ValidationResult result = validator.validate(contents, selection.knownReasons(),
                parsed.edits(), parsed.structuralErrors(), cfg, parserSettings.languageLevel(),
                task.getIndexJobId(), symbolValidator);
        PatchValidationView validation = toValidationView(result);
        String editsJson = writeJson(result.submitted());
        String validationJson = writeJson(validation);
        if (result.accepted().isEmpty()) {
            String message = allRejectedMessage(result);
            fail(patchId, NO_VALID_EDITS, message, editsJson, validationJson, startedNanos);
            log.info("Patch suggestion {} finished with NO_VALID_EDITS: submitted={}, accepted=0, rejected={}",
                    patchId, result.submitted().size(), result.items().size());
            return;
        }
        String diff = diffGenerator.generate(result.fileChanges(), cfg.getContextLines());
        if (diff == null || diff.isBlank()) {
            fail(patchId, PATCH_FAILED, "生成的 diff 为空，未产出修复建议", editsJson, validationJson, startedNanos);
            return;
        }
        int updated = patchMapper.markReady(patchId, diff, editsJson, validationJson,
                durationMs(startedNanos), LocalDateTime.now());
        if (updated != 1) {
            log.warn("Patch suggestion {} was no longer GENERATING; result not persisted", patchId);
            return;
        }
        log.info("Patch suggestion {} READY: taskId={}, version={}, submitted={}, accepted={}, rejected={}, files={}",
                patchId, task.getId(), patch.getVersion(), result.submitted().size(), result.accepted().size(),
                result.items().size() - result.accepted().size(), result.fileChanges().size());
    }

    private PatchPromptBuilder.RuntimeEvidenceInput loadRuntimeEvidence(Long taskId) {
        if (runtimeEvidenceService == null) {
            return null;
        }
        try {
            RuntimeEvidenceBundleView bundle = runtimeEvidenceService.getRuntimeEvidenceForTask(taskId);
            if (bundle == null) {
                return null;
            }
            // buildBundle only includes citations whose status is ACCEPTED; rejected citations
            // and knowledge entries never reach the prompt.
            PatchPromptBuilder.RuntimeEvidenceInput input =
                    new PatchPromptBuilder.RuntimeEvidenceInput(bundle.logs(), bundle.records());
            return input.isEmpty() ? null : input;
        } catch (RuntimeException e) {
            log.warn("Failed to load runtime evidence for patch prompt (task {}): {}", taskId,
                    e.getClass().getSimpleName());
            return null;
        }
    }

    private Selection selectEligibleFiles(InvestigationTask task, InvestigationReport report) {
        AppProperties.Patch cfg = properties.getPatch();
        int maxFiles = cfg.getMaxFiles();
        Map<String, List<PatchPromptBuilder.LineRange>> rangesByPath = new LinkedHashMap<>();
        if (report.evidence() != null) {
            for (ReportEvidenceItem item : report.evidence()) {
                if (item == null || item.file() == null || item.file().isBlank()) {
                    continue;
                }
                String path;
                try {
                    path = FileTreeService.normalizePath(item.file().trim());
                } catch (BizException e) {
                    continue;
                }
                List<PatchPromptBuilder.LineRange> ranges = rangesByPath.computeIfAbsent(path,
                        key -> new ArrayList<>());
                if (item.startLine() != null && item.endLine() != null && item.startLine() >= 1
                        && item.endLine() >= item.startLine()) {
                    ranges.add(new PatchPromptBuilder.LineRange(item.startLine(), item.endLine()));
                }
            }
        }
        List<EligibleFile> files = new ArrayList<>();
        Map<String, String> knownReasons = new LinkedHashMap<>();
        for (Map.Entry<String, List<PatchPromptBuilder.LineRange>> entry : rangesByPath.entrySet()) {
            String path = entry.getKey();
            String fileName = path.substring(path.lastIndexOf('/') + 1);
            if (SensitiveRules.isSensitive(fileName)) {
                knownReasons.put(path, "敏感文件不可修改");
                continue;
            }
            if (task.getIndexJobId() == null) {
                knownReasons.put(path, "快照索引不可用，无法修改该文件");
                continue;
            }
            IndexedFile indexed = indexedFileMapper.findByJobIdAndPath(task.getIndexJobId(), path);
            if (indexed == null) {
                knownReasons.put(path, "文件不在该快照索引中");
                continue;
            }
            if ("SKIPPED_SENSITIVE".equals(indexed.getParseStatus())) {
                knownReasons.put(path, "敏感文件不可修改");
                continue;
            }
            if (!Languages.JAVA.equals(indexed.getLanguage())) {
                knownReasons.put(path, "仅允许修改证据涉及的 Java 文件");
                continue;
            }
            if (files.size() >= maxFiles) {
                knownReasons.put(path, "超过单次最多 " + maxFiles + " 个文件上限，未在本次提供");
                continue;
            }
            String content;
            try {
                content = sourceService.readSourceText(task.getSnapshotId(), path);
            } catch (BizException e) {
                knownReasons.put(path, "源码读取校验失败：" + clip(e.getMessage(), 200));
                continue;
            }
            files.add(new EligibleFile(path, content, entry.getValue()));
        }
        return new Selection(files, knownReasons);
    }

    private ParsedEdits parseEdits(String rawText, AppProperties.Patch cfg) {
        if (rawText == null || rawText.isBlank()) {
            return ParsedEdits.error("模型输出为空");
        }
        if (rawText.length() > MAX_RAW_RESPONSE_CHARS) {
            return ParsedEdits.error("模型输出过长（超过 " + MAX_RAW_RESPONSE_CHARS + " 字符）");
        }
        String text = rawText.trim();
        int first = text.indexOf('{');
        int last = text.lastIndexOf('}');
        if (first < 0 || last <= first) {
            return ParsedEdits.error("输出不是 JSON 对象");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(text.substring(first, last + 1));
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return ParsedEdits.error("JSON 解析失败：" + clip(message.replaceAll("[\\r\\n]+", " "), 200));
        }
        if (root == null || !root.isObject()) {
            return ParsedEdits.error("输出不是 JSON 对象");
        }
        JsonNode editsNode = root.get("edits");
        if (editsNode == null || !editsNode.isArray()) {
            return ParsedEdits.error("缺少 edits 数组");
        }
        if (editsNode.size() > MAX_PARSED_EDITS) {
            return ParsedEdits.error("edits 条数过多（" + editsNode.size() + " 条）");
        }
        List<PatchEditItem> edits = new ArrayList<>();
        Map<Integer, String> structuralErrors = new HashMap<>();
        for (int i = 0; i < editsNode.size(); i++) {
            JsonNode item = editsNode.get(i);
            if (item == null || !item.isObject()) {
                edits.add(new PatchEditItem(i, null, null, null, null));
                structuralErrors.put(i, "编辑条目必须是对象");
                continue;
            }
            List<String> fieldErrors = new ArrayList<>();
            String file = textField(item, "file", i, fieldErrors);
            String original = textField(item, "originalSnippet", i, fieldErrors);
            String replacement = textField(item, "replacementSnippet", i, fieldErrors);
            String rationale = textField(item, "rationale", i, fieldErrors);
            if (!fieldErrors.isEmpty()) {
                structuralErrors.put(i, String.join("；", fieldErrors));
            }
            if (rationale != null) {
                rationale = clip(rationale.trim(), cfg.getMaxRationaleChars());
            }
            edits.add(new PatchEditItem(i, file == null ? null : file.trim(), original, replacement, rationale));
        }
        return new ParsedEdits(true, edits, structuralErrors, null);
    }

    private static String textField(JsonNode item, String field, int index, List<String> errors) {
        JsonNode node = item.get(field);
        if (node == null || !node.isTextual()) {
            errors.add("edits[" + index + "]." + field + " 必须是字符串");
            return null;
        }
        return node.asText();
    }

    private PatchValidationView toValidationView(PatchEditValidator.ValidationResult result) {
        List<String> filesChanged = result.fileChanges().stream()
                .map(UnifiedDiffGenerator.FileChange::path).toList();
        int submitted = result.submitted().size();
        int accepted = result.accepted().size();
        return new PatchValidationView(submitted, accepted, result.items().size() - accepted,
                filesChanged, result.items());
    }

    private String allRejectedMessage(PatchEditValidator.ValidationResult result) {
        if (result.submitted().isEmpty()) {
            return "模型未返回任何编辑（edits 为空），未生成 diff";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("全部 ").append(result.submitted().size()).append(" 条编辑未通过校验，未生成 diff");
        int shown = 0;
        for (PatchValidationItem item : result.items()) {
            if (!"REJECTED".equals(item.status())) {
                continue;
            }
            if (shown >= 3) {
                sb.append("；…");
                break;
            }
            sb.append("；#").append(item.index() + 1).append(' ');
            if (item.file() != null && !item.file().isBlank()) {
                sb.append(item.file()).append(' ');
            }
            sb.append(item.reason());
            shown++;
        }
        return clip(sb.toString(), MAX_ERROR_CHARS);
    }

    private PatchSuggestionView toView(PatchSuggestion row) {
        List<PatchEditItem> edits = List.of();
        if (row.getEditsJson() != null && !row.getEditsJson().isBlank()) {
            try {
                edits = objectMapper.readValue(row.getEditsJson(), EDIT_LIST);
                if (edits == null) {
                    edits = List.of();
                }
            } catch (Exception e) {
                log.warn("Failed to parse patch edits JSON for patch suggestion {}: {}", row.getId(),
                        e.getClass().getSimpleName());
                edits = List.of();
            }
        }
        PatchValidationView validation = null;
        if (row.getValidationJson() != null && !row.getValidationJson().isBlank()) {
            try {
                validation = objectMapper.readValue(row.getValidationJson(), PatchValidationView.class);
            } catch (Exception e) {
                log.warn("Failed to parse patch validation JSON for patch suggestion {}: {}", row.getId(),
                        e.getClass().getSimpleName());
            }
        }
        String diff = STATUS_READY.equals(row.getStatus()) ? row.getDiffText() : null;
        return new PatchSuggestionView(row.getId(), row.getInvestigationTaskId(), nvl(row.getVersion()),
                row.getStatus(), row.getModelName(), diff, edits, validation, row.getErrorCode(),
                row.getErrorMessage(), row.getDurationMs(), row.getCreatedAt(), row.getStartedAt(),
                row.getFinishedAt());
    }

    private InvestigationTask requireTask(Long taskId) {
        InvestigationTask task = taskMapper.findById(taskId);
        if (task == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "调查任务不存在");
        }
        return task;
    }

    private InvestigationReport parseReport(InvestigationTask task) {
        if (task.getReportJson() == null || task.getReportJson().isBlank()) {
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

    private void fail(Long patchId, String errorCode, String errorMessage, String editsJson,
                      String validationJson, long startedNanos) {
        try {
            int updated = patchMapper.markFailed(patchId, clip(errorCode, MAX_CODE_CHARS),
                    clip(errorMessage, MAX_ERROR_CHARS), editsJson, validationJson,
                    durationMs(startedNanos), LocalDateTime.now());
            if (updated != 1) {
                log.warn("Patch suggestion {} was no longer active; failure not persisted", patchId);
            }
        } catch (RuntimeException e) {
            log.error("Failed to persist failure for patch suggestion {}: {}", patchId, e.getClass().getName());
        }
        log.info("Patch suggestion {} finished with {}: {}", patchId, clip(errorCode, MAX_CODE_CHARS),
                clip(errorMessage, MAX_ERROR_CHARS));
    }

    private String failureReason(RuntimeException e) {
        String reason = sanitizeError(e.getMessage());
        return reason.isBlank() ? e.getClass().getSimpleName() : reason;
    }

    private String writeJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            log.warn("Failed to serialize patch JSON: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    private String sanitizeError(String message) {
        if (message == null) {
            return "";
        }
        String clean = null;
        try {
            clean = llmClient.sanitize(message);
        } catch (RuntimeException e) {
            clean = null;
        }
        if (clean == null || clean.isBlank()) {
            clean = message;
        }
        return clip(clean.replaceAll("[\\r\\n]+", " ").trim(), MAX_ERROR_CHARS);
    }

    private static long durationMs(long startedNanos) {
        long elapsed = (System.nanoTime() - startedNanos) / 1_000_000L;
        return Math.max(0L, elapsed);
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }

    private static int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    private record EligibleFile(String path, String content, List<PatchPromptBuilder.LineRange> ranges) {
    }

    private record Selection(List<EligibleFile> files, Map<String, String> knownReasons) {
    }

    private record ParsedEdits(boolean ok, List<PatchEditItem> edits, Map<Integer, String> structuralErrors,
                               String error) {
        static ParsedEdits error(String message) {
            return new ParsedEdits(false, List.of(), Map.of(), message);
        }
    }
}
