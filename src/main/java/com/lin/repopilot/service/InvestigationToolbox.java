package com.lin.repopilot.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.common.BizException;
import com.lin.repopilot.model.dto.CallEdgeView;
import com.lin.repopilot.model.dto.CodeContentHit;
import com.lin.repopilot.model.dto.CodeContentSearchView;
import com.lin.repopilot.model.dto.EvidenceRef;
import com.lin.repopilot.model.dto.IndexedFileView;
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.model.dto.SearchView;
import com.lin.repopilot.model.dto.SourceView;
import com.lin.repopilot.model.dto.SymbolDefinitionView;
import com.lin.repopilot.model.dto.TreeEntry;
import com.lin.repopilot.model.dto.TreeView;
import com.lin.repopilot.model.entity.IndexJob;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Read-only tool whitelist exposed to the investigation model. Every tool is bound to the task's
 * own snapshot id (the model never supplies snapshotId), validates arguments in code, checks that
 * the snapshot has a usable SUCCESS index and turns every failure into a structured error result
 * instead of crashing the task.
 */
@Component
public class InvestigationToolbox {

    private static final Logger log = LoggerFactory.getLogger(InvestigationToolbox.class);

    public static final String FIND_DEFINITIONS = "find_symbol_definitions";
    public static final String SEARCH_KEYWORD = "search_keyword";
    public static final String SEARCH_CODE_CONTENT = "search_code_content";
    public static final String GET_CALLERS = "get_callers";
    public static final String GET_CALLEES = "get_callees";
    public static final String GET_SOURCE = "get_source";
    public static final String LIST_FILES = "list_files";
    public static final String QUERY_LOGS_BY_TRACE = "query_logs_by_trace";
    public static final String QUERY_BUSINESS_RECORD = "query_business_record";

    private static final List<String> KIND_LIST = List.of(
            "CLASS", "INTERFACE", "ENUM", "RECORD", "ANNOTATION", "METHOD", "CONSTRUCTOR", "FIELD");
    private static final Set<String> KINDS = Set.copyOf(KIND_LIST);
    private static final int MAX_TOOL_PAGE_SIZE = 30;
    private static final int DEFAULT_TOOL_PAGE_SIZE = 10;
    private static final int DEFAULT_SEARCH_PAGE_SIZE = 5;
    private static final int DEFAULT_SOURCE_LINES = 60;
    private static final int LIST_FILES_LIMIT = 200;

    private final IndexJobService indexJobService;
    private final SourceService sourceService;
    private final FileTreeService fileTreeService;
    private final ObjectMapper objectMapper;
    private final RuntimeEvidenceService runtimeEvidenceService;
    private final ThreadLocal<RuntimeReadTracker> activeRuntimeReads = new ThreadLocal<>();

    public InvestigationToolbox(IndexJobService indexJobService, SourceService sourceService,
                                FileTreeService fileTreeService, ObjectMapper objectMapper) {
        this(indexJobService, sourceService, fileTreeService, objectMapper, null);
    }

    @Autowired
    public InvestigationToolbox(IndexJobService indexJobService, SourceService sourceService,
                                FileTreeService fileTreeService, ObjectMapper objectMapper,
                                RuntimeEvidenceService runtimeEvidenceService) {
        this.indexJobService = indexJobService;
        this.sourceService = sourceService;
        this.fileTreeService = fileTreeService;
        this.objectMapper = objectMapper;
        this.runtimeEvidenceService = runtimeEvidenceService;
    }

    /** Whether runtime-only tools are registered on this toolbox. */
    public boolean runtimeToolsEnabled() {
        return runtimeEvidenceService != null;
    }

    /** Binds a fresh per-task runtime read tracker to the executing worker thread. */
    public void withRuntimeReads(RuntimeReadTracker tracker) {
        activeRuntimeReads.set(tracker);
    }

    public void clearRuntimeReads() {
        activeRuntimeReads.remove();
    }

    public RuntimeReadTracker runtimeReads() {
        return activeRuntimeReads.get();
    }

    public void recordRuntimeReads(String toolName, String resultText) {
        RuntimeReadTracker tracker = activeRuntimeReads.get();
        if (tracker != null) {
            tracker.recordFromResultText(toolName, resultText);
        }
    }

    public record ParsedToolCall(String toolName, Map<String, Object> args, String fingerprint) {
    }

    public record ToolResult(String resultText, List<EvidenceRef> evidenceRefs, String resultStatus) {
    }

    public static class ToolCallException extends RuntimeException {
        private final String code;

        public ToolCallException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    public List<ToolSpecification> specifications() {
        List<ToolSpecification> specs = new ArrayList<>();
        specs.add(ToolSpecification.builder()
                .name(FIND_DEFINITIONS)
                .description("按名称查询符号定义（类、接口、枚举、record、方法、构造器、字段）。name 支持名称片段模糊匹配（如 Repository、ErrorCode）。返回符号位置与签名。")
                .parameters(JsonObjectSchema.builder()
                        .addStringProperty("name", "符号名或名称片段，1-200 个字符")
                        .addBooleanProperty("exact", "是否精确匹配名称，默认 false")
                        .addEnumProperty("kind", KIND_LIST, "符号类型，可选")
                        .addIntegerProperty("page", "页码，从 1 开始，默认 1")
                        .addIntegerProperty("size", "每页数量 1-30，默认 10")
                        .required("name")
                        .additionalProperties(false)
                        .build())
                .build());
        specs.add(ToolSpecification.builder()
                .name(SEARCH_KEYWORD)
                .description("关键词搜索：按路径搜索文件，并搜索符号名/限定名/签名（各最多返回 50 条）。不搜索文件内容/注释；查错误码、字符串字面量或方法体内容请用 search_code_content。")
                .parameters(JsonObjectSchema.builder()
                        .addStringProperty("q", "关键词，1-200 个字符")
                        .required("q")
                        .additionalProperties(false)
                        .build())
                .build());
        specs.add(ToolSpecification.builder()
                .name(SEARCH_CODE_CONTENT)
                .description("在快照索引的 Java 文件源码内容中做大小写不敏感的字面量关键词搜索（直接读 Git blob；敏感文件跳过不读，非 Java 不搜）。返回文件路径、命中行号、命中行文本，以及命中行 ±"
                        + SourceService.CONTENT_CONTEXT_RADIUS + " 行的上下文（contextStart/contextEnd 与 context[{line,text}]，含命中行；每行文本截断为 "
                        + SourceService.CONTENT_HIT_MAX_CHARS + " 字符）；最多收集 " + SourceService.MAX_CONTENT_HITS
                        + " 条命中，超出时 truncated=true；支持 page/size 分页（size 1-30，默认 "
                        + DEFAULT_SEARCH_PAGE_SIZE + "）。返回 total/returned/totalPages：若 totalPages>1 或 returned<total（或 resultTruncated=true），必须继续翻页（page=page+1，必要时按 notice 的 nextPage/suggestedSize）读取剩余命中，不要只看第一页命中就下结论。上下文只用于定位线索，引用行作证据前必须用 get_source 读取覆盖该行的范围。")
                .parameters(JsonObjectSchema.builder()
                        .addStringProperty("keyword", "要搜索的源码内容关键词（字面量、大小写不敏感），1-200 个字符")
                        .addIntegerProperty("page", "页码，从 1 开始，默认 1")
                        .addIntegerProperty("size", "每页命中数 1-30，默认 " + DEFAULT_SEARCH_PAGE_SIZE + "（每条命中带 ±3 行上下文，建议不超过 5 以免整页超出返回长度）")
                        .required("keyword")
                        .additionalProperties(false)
                        .build())
                .build());
        specs.add(ToolSpecification.builder()
                .name(GET_CALLERS)
                .description("查询某个符号的调用方列表。每条调用边含 resolutionStatus；UNRESOLVED 不能视为确定调用关系。")
                .parameters(JsonObjectSchema.builder()
                        .addIntegerProperty("symbolId", "符号 id（来自 find_symbol_definitions 或 search_keyword 的结果）")
                        .addIntegerProperty("page", "页码，从 1 开始，默认 1")
                        .addIntegerProperty("size", "每页数量 1-30，默认 10")
                        .required("symbolId")
                        .additionalProperties(false)
                        .build())
                .build());
        specs.add(ToolSpecification.builder()
                .name(GET_CALLEES)
                .description("查询某个符号的被调用方列表。每条调用边含 resolutionStatus；UNRESOLVED 未解析，不能当作确定调用关系。")
                .parameters(JsonObjectSchema.builder()
                        .addIntegerProperty("symbolId", "符号 id（来自 find_symbol_definitions 或 search_keyword 的结果）")
                        .addIntegerProperty("page", "页码，从 1 开始，默认 1")
                        .addIntegerProperty("size", "每页数量 1-30，默认 10")
                        .required("symbolId")
                        .additionalProperties(false)
                        .build())
                .build());
        specs.add(ToolSpecification.builder()
                .name(GET_SOURCE)
                .description("只读读取一个普通文件的一段源码（Git blob）。默认 60 行，单次最多 200 行；敏感文件被禁止。结果受总长度上限约束：被截断时返回 truncated=true、实际返回的 startLine/endLine 与 requestedEndLine，需要后续行时从 endLine+1 继续读取。")
                .parameters(JsonObjectSchema.builder()
                        .addStringProperty("path", "相对仓库根的路径，例如 src/main/java/A.java")
                        .addIntegerProperty("startLine", "起始行（含），从 1 开始，默认 1")
                        .addIntegerProperty("endLine", "结束行（含），默认 startLine+59，跨度最多 200 行")
                        .required("path")
                        .additionalProperties(false)
                        .build())
                .build());
        specs.add(ToolSpecification.builder()
                .name(LIST_FILES)
                .description("列出快照某个目录下的直接子项（文件/子目录），最多 200 条；path 省略表示根目录。")
                .parameters(JsonObjectSchema.builder()
                        .addStringProperty("path", "目录相对路径，省略表示根目录")
                        .additionalProperties(false)
                        .build())
                .build());
        if (runtimeEvidenceService != null) {
            specs.add(ToolSpecification.builder()
                    .name(QUERY_LOGS_BY_TRACE)
                    .description("只读查询运行时日志证据库（runtime_log_entry），按 TraceId/时间窗/服务名/级别过滤；不直连业务库、不执行任意查询。返回 source=runtime_log_entry、queriedAt、truncated 与 items（含 logId），报告引用运行时日志必须填写实际返回的 logId。")
                    .parameters(JsonObjectSchema.builder()
                            .addStringProperty("traceId", "必填，日志 TraceId，1-128 字符")
                            .addStringProperty("serviceName", "可选，服务名")
                            .addEnumProperty("level", List.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR", "FATAL"), "可选，日志级别")
                            .addStringProperty("from", "可选，起始时间 yyyy-MM-dd'T'HH:mm:ss.SSS")
                            .addStringProperty("to", "可选，结束时间 yyyy-MM-dd'T'HH:mm:ss.SSS")
                            .addIntegerProperty("limit", "1-100，默认 50")
                            .required("traceId")
                            .additionalProperties(false)
                            .build())
                    .build());
            specs.add(ToolSpecification.builder()
                    .name(QUERY_BUSINESS_RECORD)
                    .description("只读查询运行时业务记录证据库（runtime_business_record），仅支持 ORDER/PAYMENT/NOTIFY_RECORD/LEDGER_ENTRY 白名单类型（recordType 可选，省略时不限类型）；recordKey 与 traceId 至少提供一个：只给 traceId 时返回该链路全部业务记录及真实 id/recordKey，推荐先用 traceId 查询拿到真实 recordKey 与 id 再精确引用。不直连业务库、不执行 SQL。返回 source=runtime_business_record、queriedAt 与 items（含 id/recordKey/dataJson），报告引用业务记录必须填写实际返回的 id 与 recordKey。")
                    .parameters(JsonObjectSchema.builder()
                            .addEnumProperty("recordType", List.of("ORDER", "PAYMENT", "NOTIFY_RECORD", "LEDGER_ENTRY"), "可选，业务记录类型白名单")
                            .addStringProperty("recordKey", "可选（与 traceId 至少提供一个），精确记录键，1-128 字符")
                            .addStringProperty("serviceName", "可选，服务名")
                            .addStringProperty("traceId", "可选（与 recordKey 至少提供一个），TraceId")
                            .addIntegerProperty("limit", "可选，返回条数上限 1-100，默认 50")
                            .additionalProperties(false)
                            .build())
                    .build());
        }
        return specs;
    }

    /**
     * Validates tool name and arguments in code, fills defaults and produces a canonical
     * fingerprint over the effective arguments so semantically identical calls are detected.
     */
    public ParsedToolCall parse(String toolName, String rawArguments) {
        if (toolName == null || toolName.isBlank()) {
            throw new ToolCallException("UNKNOWN_TOOL", "工具名不能为空，可用工具：" + String.join("/", toolNames()));
        }
        String name = toolName.trim();
        if (!activeToolNames().contains(name)) {
            throw new ToolCallException("UNKNOWN_TOOL", "未知工具：" + name + "，可用工具：" + String.join("/", activeToolNames()));
        }
        JsonNode root;
        try {
            String raw = rawArguments == null || rawArguments.isBlank() ? "{}" : rawArguments;
            root = objectMapper.readTree(raw);
        } catch (Exception e) {
            throw new ToolCallException("INVALID_PARAMETER", "工具参数不是合法 JSON 对象");
        }
        if (root == null || !root.isObject()) {
            throw new ToolCallException("INVALID_PARAMETER", "工具参数必须是 JSON 对象");
        }
        Map<String, Object> args = switch (name) {
            case FIND_DEFINITIONS -> parseFindDefinitions(root);
            case SEARCH_KEYWORD -> parseSearchKeyword(root);
            case SEARCH_CODE_CONTENT -> parseSearchCodeContent(root);
            case GET_CALLERS, GET_CALLEES -> parseCallEdges(root);
            case GET_SOURCE -> parseGetSource(root);
            case LIST_FILES -> parseListFiles(root);
            case QUERY_LOGS_BY_TRACE -> parseQueryLogsByTrace(root);
            case QUERY_BUSINESS_RECORD -> parseQueryBusinessRecord(root);
            default -> throw new ToolCallException("UNKNOWN_TOOL", "未知工具：" + name);
        };
        return new ParsedToolCall(name, args, fingerprint(name, args));
    }

    public ToolResult execute(Long snapshotId, ParsedToolCall call) {
        try {
            if (QUERY_LOGS_BY_TRACE.equals(call.toolName()) || QUERY_BUSINESS_RECORD.equals(call.toolName())) {
                return executeRuntimeTool(call);
            }
            IndexJob job = indexJobService.requireLatestSuccessJob(snapshotId);
            return switch (call.toolName()) {
                case FIND_DEFINITIONS -> executeFindDefinitions(snapshotId, call.args());
                case SEARCH_KEYWORD -> executeSearchKeyword(snapshotId, call.args());
                case SEARCH_CODE_CONTENT -> executeSearchCodeContent(snapshotId, job.getId(), call.args());
                case GET_CALLERS -> executeCallEdges(snapshotId, call.args(), true);
                case GET_CALLEES -> executeCallEdges(snapshotId, call.args(), false);
                case GET_SOURCE -> executeGetSource(snapshotId, call.args());
                case LIST_FILES -> executeListFiles(snapshotId, call.args());
                default -> errorResult("UNKNOWN_TOOL", "未知工具");
            };
        } catch (BizException e) {
            return errorResult(e.errorCode().name(), e.getMessage());
        } catch (RuntimeException e) {
            log.warn("Investigation tool {} failed: {}", call.toolName(), e.getClass().getSimpleName());
            return errorResult("TOOL_ERROR", "工具执行失败：" + call.toolName());
        }
    }

    private ToolResult executeRuntimeTool(ParsedToolCall call) {
        if (runtimeEvidenceService == null) {
            return errorResult("UNKNOWN_TOOL", "运行时证据工具未启用");
        }
        String json = QUERY_LOGS_BY_TRACE.equals(call.toolName())
                ? runtimeEvidenceService.toolQueryLogs(call.args())
                : runtimeEvidenceService.toolQueryBusinessRecord(call.args());
        recordRuntimeReads(call.toolName(), json);
        return new ToolResult(json, List.of(), "OK");
    }

    public static List<String> toolNames() {
        return List.of(FIND_DEFINITIONS, SEARCH_KEYWORD, SEARCH_CODE_CONTENT, GET_CALLERS, GET_CALLEES,
                GET_SOURCE, LIST_FILES);
    }

    public List<String> activeToolNames() {
        return runtimeEvidenceService == null ? toolNames()
                : List.of(FIND_DEFINITIONS, SEARCH_KEYWORD, SEARCH_CODE_CONTENT, GET_CALLERS, GET_CALLEES,
                        GET_SOURCE, LIST_FILES, QUERY_LOGS_BY_TRACE, QUERY_BUSINESS_RECORD);
    }

    private Map<String, Object> parseQueryLogsByTrace(JsonNode root) {
        rejectUnknownKeys(root, Set.of("traceId", "serviceName", "level", "from", "to", "limit"));
        String traceId = requiredString(root, "traceId").trim();
        if (traceId.isEmpty() || traceId.length() > 128) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 traceId 长度必须在 1-128 之间");
        }
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("traceId", traceId);
        putOptionalString(args, root, "serviceName", 100);
        putOptionalString(args, root, "level", 16);
        putOptionalString(args, root, "from", 40);
        putOptionalString(args, root, "to", 40);
        Integer limit = optionalInteger(root, "limit");
        if (limit != null) {
            if (limit < 1 || limit > RuntimeEvidenceService.MAX_TOOL_LIMIT) {
                throw new ToolCallException("INVALID_PARAMETER",
                        "参数 limit 必须在 1-" + RuntimeEvidenceService.MAX_TOOL_LIMIT + " 之间");
            }
            args.put("limit", limit);
        }
        return args;
    }

    private Map<String, Object> parseQueryBusinessRecord(JsonNode root) {
        rejectUnknownKeys(root, Set.of("recordType", "recordKey", "serviceName", "traceId", "limit"));
        Map<String, Object> args = new LinkedHashMap<>();
        String recordType = optionalString(root, "recordType");
        if (recordType != null && !recordType.isBlank()) {
            String normalized = recordType.trim().toUpperCase(Locale.ROOT);
            if (!RuntimeEvidenceService.RECORD_TYPES.contains(normalized)) {
                throw new ToolCallException("RUNTIME_QUERY_NOT_ALLOWED",
                        "recordType 不在白名单中：" + String.join("/", RuntimeEvidenceService.RECORD_TYPES));
            }
            args.put("recordType", normalized);
        }
        String recordKey = optionalString(root, "recordKey");
        if (recordKey != null && !recordKey.isBlank()) {
            String trimmedKey = recordKey.trim();
            if (trimmedKey.length() > 128) {
                throw new ToolCallException("INVALID_PARAMETER", "参数 recordKey 长度必须在 1-128 之间");
            }
            args.put("recordKey", trimmedKey);
        }
        putOptionalString(args, root, "serviceName", 100);
        putOptionalString(args, root, "traceId", 128);
        if (!args.containsKey("recordKey") && !args.containsKey("traceId")) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 traceId 与 recordKey 至少提供一个");
        }
        Integer limit = optionalInteger(root, "limit");
        if (limit != null) {
            if (limit < 1 || limit > RuntimeEvidenceService.MAX_TOOL_LIMIT) {
                throw new ToolCallException("INVALID_PARAMETER",
                        "参数 limit 必须在 1-" + RuntimeEvidenceService.MAX_TOOL_LIMIT + " 之间");
            }
            args.put("limit", limit);
        }
        return args;
    }

    private static void putOptionalString(Map<String, Object> args, JsonNode root, String field, int max) {
        String value = optionalString(root, field);
        if (value == null || value.isBlank()) {
            return;
        }
        if (value.trim().length() > max) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 " + field + " 超过 " + max + " 字符");
        }
        args.put(field, value.trim());
    }

    private Map<String, Object> parseFindDefinitions(JsonNode root) {
        rejectUnknownKeys(root, Set.of("name", "exact", "kind", "page", "size"));
        String name = requiredString(root, "name").trim();
        if (name.isEmpty() || name.length() > 200) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 name 长度必须在 1-200 之间");
        }
        boolean exact = optionalBoolean(root, "exact", false);
        String kind = optionalString(root, "kind");
        if (kind != null) {
            kind = kind.trim().toUpperCase(Locale.ROOT);
            if (!KINDS.contains(kind)) {
                throw new ToolCallException("INVALID_PARAMETER", "参数 kind 非法，可选值：" + String.join("/", KIND_LIST));
            }
        }
        int page = page(root, "page", 1);
        int size = toolPageSize(root);
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("name", name);
        args.put("exact", exact);
        if (kind != null) {
            args.put("kind", kind);
        }
        args.put("page", page);
        args.put("size", size);
        return args;
    }

    private Map<String, Object> parseSearchKeyword(JsonNode root) {
        rejectUnknownKeys(root, Set.of("q"));
        String q = requiredString(root, "q").trim();
        if (q.isEmpty() || q.length() > 200) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 q 长度必须在 1-200 之间");
        }
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("q", q);
        return args;
    }

    private Map<String, Object> parseSearchCodeContent(JsonNode root) {
        rejectUnknownKeys(root, Set.of("keyword", "page", "size"));
        String keyword = requiredString(root, "keyword").trim();
        if (keyword.isEmpty() || keyword.length() > 200) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 keyword 长度必须在 1-200 之间");
        }
        int page = page(root, "page", 1);
        Integer sizeNode = optionalInteger(root, "size");
        int size = sizeNode == null ? DEFAULT_SEARCH_PAGE_SIZE : sizeNode;
        if (size < 1 || size > MAX_TOOL_PAGE_SIZE) {
            throw new ToolCallException("INVALID_PARAMETER",
                    "参数 size 必须在 1-" + MAX_TOOL_PAGE_SIZE + " 之间");
        }
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("keyword", keyword);
        args.put("page", page);
        args.put("size", size);
        return args;
    }

    private Map<String, Object> parseCallEdges(JsonNode root) {
        rejectUnknownKeys(root, Set.of("symbolId", "page", "size"));
        long symbolId = requiredLong(root, "symbolId");
        if (symbolId < 1) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 symbolId 必须 >= 1");
        }
        int page = page(root, "page", 1);
        int size = toolPageSize(root);
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("symbolId", symbolId);
        args.put("page", page);
        args.put("size", size);
        return args;
    }

    private Map<String, Object> parseGetSource(JsonNode root) {
        rejectUnknownKeys(root, Set.of("path", "startLine", "endLine"));
        String rawPath = requiredString(root, "path");
        if (rawPath.isBlank()) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 path 不能为空");
        }
        String path = normalizeToolPath(rawPath);
        if (path.isEmpty()) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 path 不能为空");
        }
        int start = optionalIntOrDefault(root, "startLine", 1);
        if (start < 1) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 startLine 必须 >= 1");
        }
        Integer endNode = optionalInteger(root, "endLine");
        long proposedEnd = endNode == null ? (long) start + DEFAULT_SOURCE_LINES - 1 : endNode;
        if (proposedEnd < start) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 endLine 必须 >= startLine");
        }
        if (proposedEnd - start + 1 > SourceService.MAX_LINES) {
            throw new ToolCallException("INVALID_PARAMETER", "单次最多读取 " + SourceService.MAX_LINES + " 行源码");
        }
        if (proposedEnd > Integer.MAX_VALUE) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 endLine 超出范围");
        }
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("path", path);
        args.put("startLine", start);
        args.put("endLine", (int) proposedEnd);
        return args;
    }

    private Map<String, Object> parseListFiles(JsonNode root) {
        rejectUnknownKeys(root, Set.of("path"));
        String rawPath = optionalString(root, "path");
        String path = rawPath == null || rawPath.isBlank() ? "" : normalizeToolPath(rawPath);
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("path", path);
        return args;
    }

    private ToolResult executeFindDefinitions(Long snapshotId, Map<String, Object> args) {
        PageView<SymbolDefinitionView> page = indexJobService.getDefinitions(snapshotId,
                (String) args.get("name"), (Boolean) args.get("exact"),
                (String) args.get("kind"), (Integer) args.get("page"), (Integer) args.get("size"));
        List<EvidenceRef> refs = new ArrayList<>();
        for (SymbolDefinitionView item : page.items()) {
            refs.add(new EvidenceRef(item.filePath(), item.startLine(), item.endLine(), null, null));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", page.items());
        result.put("total", page.total());
        result.put("page", page.page());
        result.put("size", page.size());
        result.put("totalPages", page.totalPages());
        return okResult(result, refs);
    }

    private ToolResult executeSearchKeyword(Long snapshotId, Map<String, Object> args) {
        SearchView search = indexJobService.search(snapshotId, (String) args.get("q"));
        List<EvidenceRef> refs = new ArrayList<>();
        for (SymbolDefinitionView item : search.symbols()) {
            refs.add(new EvidenceRef(item.filePath(), item.startLine(), item.endLine(), null, null));
        }
        List<Map<String, Object>> files = new ArrayList<>();
        for (IndexedFileView file : search.files()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("path", file.path());
            item.put("language", file.language());
            item.put("sizeBytes", file.sizeBytes());
            item.put("lineCount", file.lineCount());
            item.put("parseStatus", file.parseStatus());
            files.add(item);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("query", search.query());
        result.put("files", files);
        result.put("filesTotal", search.filesTotal());
        result.put("symbols", search.symbols());
        result.put("symbolsTotal", search.symbolsTotal());
        return okResult(result, refs);
    }

    private ToolResult executeSearchCodeContent(Long snapshotId, Long indexJobId, Map<String, Object> args) {
        CodeContentSearchView view = sourceService.searchJavaContent(snapshotId, indexJobId,
                (String) args.get("keyword"), (Integer) args.get("page"), (Integer) args.get("size"));
        List<EvidenceRef> refs = new ArrayList<>();
        for (CodeContentHit hit : view.hits()) {
            refs.add(new EvidenceRef(hit.path(), hit.contextStart(), hit.contextEnd(), null, null));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("keyword", view.keyword());
        result.put("indexJobId", view.indexJobId());
        result.put("total", view.total());
        result.put("page", view.page());
        result.put("size", view.size());
        result.put("totalPages", view.totalPages());
        result.put("returned", view.returned());
        result.put("truncated", view.truncated());
        result.put("hitLimit", view.hitLimit());
        result.put("filesScanned", view.filesScanned());
        result.put("filesSkippedSensitive", view.filesSkippedSensitive());
        if (view.totalPages() > view.page()) {
            result.put("notice", "当前只返回第 " + view.page() + "/" + view.totalPages() + " 页（共 "
                    + view.total() + " 条命中，本页 " + view.returned() + " 条）；请继续用 page="
                    + (view.page() + 1) + " 读取剩余命中后再判断，不要只看本页命中就下结论。");
        }
        result.put("hits", view.hits());
        return okResult(result, refs);
    }

    private ToolResult executeCallEdges(Long snapshotId, Map<String, Object> args, boolean callers) {
        long symbolId = (Long) args.get("symbolId");
        int pageNo = (Integer) args.get("page");
        int size = (Integer) args.get("size");
        PageView<CallEdgeView> page = callers
                ? indexJobService.getCallers(snapshotId, symbolId, pageNo, size)
                : indexJobService.getCallees(snapshotId, symbolId, pageNo, size);
        List<EvidenceRef> refs = new ArrayList<>();
        List<Map<String, Object>> items = new ArrayList<>();
        for (CallEdgeView edge : page.items()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", edge.getId());
            item.put("callerSymbolId", edge.getCallerSymbolId());
            item.put("callerKind", edge.getCallerKind());
            item.put("callerName", edge.getCallerName());
            item.put("callerQualifiedName", edge.getCallerQualifiedName());
            item.put("callerSignature", edge.getCallerSignature());
            item.put("callerFilePath", edge.getCallerFilePath());
            item.put("callerStartLine", edge.getCallerStartLine());
            item.put("calleeSymbolId", edge.getCalleeSymbolId());
            item.put("calleeKind", edge.getCalleeKind());
            item.put("calleeName", edge.getCalleeName());
            item.put("calleeSignature", edge.getCalleeSignature());
            item.put("calleeQualifiedName", edge.getCalleeQualifiedName());
            item.put("calleeFilePath", edge.getCalleeFilePath());
            item.put("calleeStartLine", edge.getCalleeStartLine());
            item.put("callFilePath", edge.getCallFilePath());
            item.put("callLine", edge.getCallLine());
            item.put("resolutionStatus", edge.getResolutionStatus());
            items.add(item);
            refs.add(new EvidenceRef(edge.getCallFilePath(), edge.getCallLine(), edge.getCallLine(),
                    edge.getResolutionStatus(), callers ? null : edge.getCalleeName()));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("symbolId", symbolId);
        result.put("direction", callers ? "CALLERS" : "CALLEES");
        result.put("items", items);
        result.put("total", page.total());
        result.put("page", page.page());
        result.put("size", page.size());
        result.put("totalPages", page.totalPages());
        result.put("notice", callers
                ? "resolutionStatus=UNRESOLVED 的调用边未解析，不能视为确定调用关系。"
                : "resolutionStatus=UNRESOLVED 的调用边未解析，目标符号未知，不能视为确定调用关系。");
        return okResult(result, refs);
    }

    private ToolResult executeGetSource(Long snapshotId, Map<String, Object> args) {
        String path = (String) args.get("path");
        int start = (Integer) args.get("startLine");
        int end = (Integer) args.get("endLine");
        SourceView view = sourceService.getSource(snapshotId, path, start, end);
        List<EvidenceRef> refs = List.of(new EvidenceRef(view.path(), view.startLine(), view.endLine(), null, null));
        return okResult(view, refs);
    }

    private ToolResult executeListFiles(Long snapshotId, Map<String, Object> args) {
        String path = (String) args.get("path");
        TreeView tree = fileTreeService.listTree(snapshotId, path);
        List<TreeEntry> all = tree.entries();
        boolean truncated = all.size() > LIST_FILES_LIMIT;
        List<TreeEntry> entries = truncated ? all.subList(0, LIST_FILES_LIMIT) : all;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("path", tree.path());
        result.put("entries", entries);
        result.put("truncated", truncated);
        result.put("returned", entries.size());
        result.put("total", all.size());
        return okResult(result, List.of());
    }

    private ToolResult okResult(Object payload, List<EvidenceRef> refs) {
        try {
            return new ToolResult(objectMapper.writeValueAsString(payload), refs, "OK");
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize tool result", e);
        }
    }

    private ToolResult errorResult(String code, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message == null ? code : message);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("error", error);
        try {
            return new ToolResult(objectMapper.writeValueAsString(result), List.of(), "ERROR");
        } catch (Exception e) {
            return new ToolResult("{\"error\":{\"code\":\"" + code + "\",\"message\":\"tool error\"}}", List.of(), "ERROR");
        }
    }

    private String fingerprint(String toolName, Map<String, Object> args) {
        try {
            TreeMap<String, Object> sorted = new TreeMap<>(args);
            return toolName + "|" + objectMapper.writeValueAsString(sorted);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to build tool call fingerprint", e);
        }
    }

    private static String normalizeToolPath(String rawPath) {
        try {
            return FileTreeService.normalizePath(rawPath.trim());
        } catch (BizException e) {
            throw new ToolCallException(e.errorCode().name(), e.getMessage());
        }
    }

    private static void rejectUnknownKeys(JsonNode root, Set<String> allowed) {
        Iterator<String> names = root.fieldNames();
        while (names.hasNext()) {
            String field = names.next();
            if (!allowed.contains(field)) {
                throw new ToolCallException("INVALID_PARAMETER",
                        "不支持的参数：" + field + "，允许的参数：" + String.join("/", allowed.stream().sorted().toList()));
            }
        }
    }

    private static String requiredString(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            throw new ToolCallException("INVALID_PARAMETER", "缺少必填参数：" + field);
        }
        if (!node.isTextual()) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 " + field + " 必须是字符串");
        }
        return node.asText();
    }

    private static String optionalString(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 " + field + " 必须是字符串");
        }
        return node.asText();
    }

    private static boolean optionalBoolean(JsonNode root, String field, boolean defaultValue) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return defaultValue;
        }
        if (!node.isBoolean()) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 " + field + " 必须是布尔值");
        }
        return node.asBoolean();
    }

    private static Integer optionalInteger(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 " + field + " 必须是整数");
        }
        return node.asInt();
    }

    private static int optionalIntOrDefault(JsonNode root, String field, int defaultValue) {
        Integer value = optionalInteger(root, field);
        return value == null ? defaultValue : value;
    }

    private static long requiredLong(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            throw new ToolCallException("INVALID_PARAMETER", "缺少必填参数：" + field);
        }
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 " + field + " 必须是整数");
        }
        return node.asLong();
    }

    private static int page(JsonNode root, String field, int defaultValue) {
        int value = optionalIntOrDefault(root, field, defaultValue);
        if (value < 1) {
            throw new ToolCallException("INVALID_PARAMETER", "参数 " + field + " 必须 >= 1");
        }
        return value;
    }

    private static int toolPageSize(JsonNode root) {
        Integer size = optionalInteger(root, "size");
        int value = size == null ? DEFAULT_TOOL_PAGE_SIZE : size;
        if (value < 1 || value > MAX_TOOL_PAGE_SIZE) {
            throw new ToolCallException("INVALID_PARAMETER",
                    "参数 size 必须在 1-" + MAX_TOOL_PAGE_SIZE + " 之间");
        }
        return value;
    }
}
