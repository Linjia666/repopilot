package com.lin.repopilot.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.mapper.BusinessAssetMapper;
import com.lin.repopilot.mapper.BusinessCodeRefMapper;
import com.lin.repopilot.mapper.BusinessModuleMapper;
import com.lin.repopilot.mapper.CallEdgeMapper;
import com.lin.repopilot.mapper.CodeSymbolMapper;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.mapper.TicketBusinessModuleMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.model.dto.ImpactSymbol;
import com.lin.repopilot.model.dto.InvestigationReport;
import com.lin.repopilot.model.dto.ReportEvidenceItem;
import com.lin.repopilot.model.dto.ResolvedCallEdge;
import com.lin.repopilot.model.entity.BusinessAsset;
import com.lin.repopilot.model.entity.BusinessCodeRef;
import com.lin.repopilot.model.entity.BusinessModule;
import com.lin.repopilot.model.entity.IndexedFile;
import com.lin.repopilot.model.entity.TicketBusinessModule;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Deterministic static impact analyzer. Every fact comes from the baseline index only: RESOLVED
 * call edges (UNRESOLVED edges are never traversed and never treated as facts), module/asset
 * mappings, baseline indexed_file paths for test/config matching, and baseline symbols resolved
 * from linked module code references plus validated CONCLUDED investigation report evidence.
 * No LLM is involved here.
 */
@Component
public class ImpactStaticAnalyzer {

    private static final Logger log = LoggerFactory.getLogger(ImpactStaticAnalyzer.class);

    static final int MAX_DEPTH = 3;
    static final int MAX_DIRECTION_ITEMS = 100;
    static final int MAX_SEEDS = 200;
    static final int MAX_EDGES_PER_SYMBOL = 200;
    static final int MAX_VISITED = 500;
    static final int MAX_TEST_FILES = 50;
    static final int MAX_CONFIG_FILES = 50;

    private static final int MAX_TITLE = 200;
    private static final int MAX_DETAIL = 2000;
    private static final int MAX_EVIDENCE_FILE = 500;
    private static final int MAX_EVIDENCE_REF = 500;
    private static final int MAX_MODULE_NAME = 100;
    private static final int MAX_ASSET_NAME = 200;

    static final Set<String> ROOT_CONFIG_FILES = Set.of("pom.xml", "build.gradle", "build.gradle.kts",
            "settings.gradle", "settings.gradle.kts", "gradle.properties");
    private static final Set<String> RESOURCE_CONFIG_SUFFIXES =
            Set.of(".properties", ".yml", ".yaml", ".xml", ".conf", ".toml");
    private static final Set<String> TEST_FILE_SUFFIXES = Set.of("Test.java", "Tests.java", "IT.java", "ITCase.java");

    private final TicketBusinessModuleMapper ticketLinkMapper;
    private final BusinessModuleMapper moduleMapper;
    private final BusinessAssetMapper assetMapper;
    private final BusinessCodeRefMapper codeRefMapper;
    private final IndexedFileMapper indexedFileMapper;
    private final CodeSymbolMapper codeSymbolMapper;
    private final CallEdgeMapper callEdgeMapper;
    private final TicketInvestigationMapper investigationMapper;
    private final ObjectMapper objectMapper;
    private final TicketTextProcessor textProcessor;

    public ImpactStaticAnalyzer(TicketBusinessModuleMapper ticketLinkMapper, BusinessModuleMapper moduleMapper,
                               BusinessAssetMapper assetMapper, BusinessCodeRefMapper codeRefMapper,
                               IndexedFileMapper indexedFileMapper, CodeSymbolMapper codeSymbolMapper,
                               CallEdgeMapper callEdgeMapper, TicketInvestigationMapper investigationMapper,
                               ObjectMapper objectMapper, TicketTextProcessor textProcessor) {
        this.ticketLinkMapper = ticketLinkMapper;
        this.moduleMapper = moduleMapper;
        this.assetMapper = assetMapper;
        this.codeRefMapper = codeRefMapper;
        this.indexedFileMapper = indexedFileMapper;
        this.codeSymbolMapper = codeSymbolMapper;
        this.callEdgeMapper = callEdgeMapper;
        this.investigationMapper = investigationMapper;
        this.objectMapper = objectMapper;
        this.textProcessor = textProcessor;
    }

    public List<StaticDraft> analyze(Long repositoryId, Long ticketId, Long indexJobId) {
        List<IndexedFile> files = safeList(indexedFileMapper.findByIndexJobId(indexJobId));
        Map<String, IndexedFile> filesByPath = new LinkedHashMap<>();
        for (IndexedFile file : files) {
            if (file != null && file.getPath() != null) {
                filesByPath.putIfAbsent(file.getPath(), file);
            }
        }

        // 1) Linked modules of the ticket (same repository only).
        List<BusinessModule> linkedModules = new ArrayList<>();
        Set<Long> linkedIds = new LinkedHashSet<>();
        for (TicketBusinessModule link : safeList(ticketLinkMapper.findByTicketId(ticketId))) {
            if (link == null || link.getModuleId() == null) {
                continue;
            }
            BusinessModule module = moduleMapper.findById(link.getModuleId());
            if (module != null && repositoryId.equals(module.getRepositoryId()) && linkedIds.add(module.getId())) {
                linkedModules.add(module);
            }
        }

        // 2) Seeds: module code references resolved against the baseline index + investigation evidence.
        Map<Long, ImpactSymbol> seedById = new LinkedHashMap<>();
        for (BusinessModule module : linkedModules) {
            for (BusinessCodeRef ref : safeList(codeRefMapper.findByModuleId(module.getId()))) {
                if (ref == null || ref.getFilePath() == null || ref.getQualifiedName() == null) {
                    continue;
                }
                List<ImpactSymbol> symbols = safeList(codeSymbolMapper.findByJobFilePathAndQualifiedName(
                        indexJobId, ref.getFilePath(), ref.getQualifiedName(), 5));
                for (ImpactSymbol symbol : symbols) {
                    addSeed(seedById, symbol);
                }
            }
        }
        loadEvidenceSeeds(ticketId, indexJobId, filesByPath, seedById);

        // 3) Traversal: upstream callers then downstream callees, RESOLVED call edges only.
        // Seeds are starting points only: a seed reached as a caller is still listed as UPSTREAM,
        // while seeds themselves are never re-listed as DOWNSTREAM.
        Set<Long> emitted = new LinkedHashSet<>();
        Map<Long, ImpactSymbol> reachedSymbols = new LinkedHashMap<>();
        Map<String, Integer> testCallerLines = new LinkedHashMap<>();
        List<StaticDraft> upstreamDrafts = traverseUpstream(indexJobId, seedById, emitted, reachedSymbols,
                testCallerLines);
        List<StaticDraft> downstreamDrafts = traverseDownstream(indexJobId, seedById, emitted, reachedSymbols,
                testCallerLines);

        // 4) All modules in the repository: linked ones plus modules whose code refs hit affected symbols.
        Map<Long, BusinessModule> repoModuleById = new LinkedHashMap<>();
        for (BusinessModule module : safeList(moduleMapper.findByRepositoryId(repositoryId))) {
            if (module != null && repositoryId.equals(module.getRepositoryId())) {
                repoModuleById.putIfAbsent(module.getId(), module);
            }
        }
        for (BusinessModule module : linkedModules) {
            repoModuleById.putIfAbsent(module.getId(), module);
        }
        Map<Long, List<BusinessCodeRef>> refsByModule = new HashMap<>();
        for (Long moduleId : repoModuleById.keySet()) {
            refsByModule.put(moduleId, safeList(codeRefMapper.findByModuleId(moduleId)));
        }

        Map<Long, ImpactSymbol> affectedSymbols = new LinkedHashMap<>(seedById);
        for (Map.Entry<Long, ImpactSymbol> entry : reachedSymbols.entrySet()) {
            affectedSymbols.putIfAbsent(entry.getKey(), entry.getValue());
        }
        Set<String> affectedKeys = new HashSet<>();
        Set<String> affectedClassNames = new TreeSet<>();
        for (ImpactSymbol symbol : affectedSymbols.values()) {
            if (symbol == null || symbol.filePath() == null || symbol.qualifiedName() == null) {
                continue;
            }
            affectedKeys.add(refMatchKey(symbol.filePath(), symbol.qualifiedName()));
            String className = classNameFromPath(symbol.filePath());
            if (className != null) {
                affectedClassNames.add(className);
            }
        }

        Map<Long, List<ImpactSymbol>> matchedByModule = new HashMap<>();
        for (Map.Entry<Long, BusinessModule> entry : repoModuleById.entrySet()) {
            if (linkedIds.contains(entry.getKey())) {
                continue;
            }
            List<ImpactSymbol> matched = new ArrayList<>();
            for (BusinessCodeRef ref : refsByModule.getOrDefault(entry.getKey(), List.of())) {
                if (ref == null || ref.getFilePath() == null || ref.getQualifiedName() == null) {
                    continue;
                }
                if (affectedKeys.contains(refMatchKey(ref.getFilePath(), ref.getQualifiedName()))) {
                    matched.add(new ImpactSymbol(null, null, ref.getFilePath(), null, null,
                            ref.getQualifiedName(), null, null));
                }
            }
            if (!matched.isEmpty()) {
                matchedByModule.put(entry.getKey(), matched);
            }
        }

        List<BusinessModule> includedModules = new ArrayList<>(linkedModules);
        for (BusinessModule module : repoModuleById.values()) {
            if (!linkedIds.contains(module.getId()) && matchedByModule.containsKey(module.getId())) {
                includedModules.add(module);
            }
        }

        Map<Long, CodeLocation> representativeByModule = new HashMap<>();
        for (BusinessModule module : includedModules) {
            representativeByModule.put(module.getId(),
                    representativeLocation(indexJobId, refsByModule.getOrDefault(module.getId(), List.of())));
        }

        List<StaticDraft> moduleDrafts = new ArrayList<>();
        List<StaticDraft> assetDrafts = new ArrayList<>();
        for (BusinessModule module : includedModules) {
            boolean linked = linkedIds.contains(module.getId());
            CodeLocation location = representativeByModule.get(module.getId());
            String moduleName = clipLine(module.getName(), MAX_TITLE);
            String title = moduleName == null ? null : moduleName;
            String detail;
            if (linked) {
                StringBuilder sb = new StringBuilder("工单关联业务模块");
                if (module.getSummary() != null && !module.getSummary().isBlank()) {
                    sb.append("：").append(module.getSummary());
                }
                if (module.getOwner() != null && !module.getOwner().isBlank()) {
                    sb.append("（负责人：").append(module.getOwner()).append("）");
                }
                detail = clipMulti(sb.toString(), MAX_DETAIL);
            } else {
                List<ImpactSymbol> matched = matchedByModule.getOrDefault(module.getId(), List.of());
                List<String> names = new ArrayList<>();
                for (ImpactSymbol symbol : matched) {
                    if (symbol.qualifiedName() != null && !names.contains(symbol.qualifiedName())) {
                        names.add(symbol.qualifiedName());
                    }
                }
                String joined = String.join("、", names.subList(0, Math.min(3, names.size())));
                String suffix = names.size() > 3 ? " 等" : "";
                detail = clipMulti("代码关联命中受影响符号：" + joined + suffix, MAX_DETAIL);
            }
            moduleDrafts.add(new StaticDraft("MODULE", title, detail,
                    location == null ? null : location.file(), location == null ? null : location.startLine(),
                    location == null ? null : location.endLine(), location == null ? null : location.indexJobId(),
                    location == null ? clipLine("business_module:" + module.getId(), MAX_EVIDENCE_REF) : null,
                    module.getId(), clipLine(module.getName(), MAX_MODULE_NAME), null, null));

            for (BusinessAsset asset : safeList(assetMapper.findByModuleId(module.getId()))) {
                if (asset == null || asset.getAssetType() == null || asset.getName() == null) {
                    continue;
                }
                String category = asset.getAssetType().trim().toUpperCase(Locale.ROOT);
                if (!BusinessContextSupport.ASSET_TYPES.contains(category)) {
                    continue;
                }
                String assetTitle = clipLine(asset.getName(), MAX_TITLE);
                if (assetTitle == null) {
                    continue;
                }
                StringBuilder sb = new StringBuilder("所属模块：").append(moduleName == null ? "-" : moduleName);
                if (asset.getIdentifier() != null && !asset.getIdentifier().isBlank()) {
                    sb.append("；标识：").append(asset.getIdentifier());
                }
                if (asset.getDetail() != null && !asset.getDetail().isBlank()) {
                    sb.append("；说明：").append(asset.getDetail());
                }
                if (asset.getUrl() != null && !asset.getUrl().isBlank()) {
                    sb.append("；链接：").append(asset.getUrl());
                }
                assetDrafts.add(new StaticDraft(category, assetTitle, clipMulti(sb.toString(), MAX_DETAIL),
                        location == null ? null : location.file(),
                        location == null ? null : location.startLine(),
                        location == null ? null : location.endLine(),
                        location == null ? null : location.indexJobId(),
                        location == null ? clipLine("business_asset:" + asset.getId(), MAX_EVIDENCE_REF) : null,
                        module.getId(), clipLine(module.getName(), MAX_MODULE_NAME), asset.getId(),
                        clipLine(asset.getName(), MAX_ASSET_NAME)));
            }
        }

        // 5) Test files: RESOLVED test callers + file-name match against affected classes.
        List<StaticDraft> testDrafts = buildTestDrafts(indexJobId, filesByPath, testCallerLines, affectedClassNames);

        // 6) Config files by whitelist only (path + line 1, file content is never read).
        List<StaticDraft> configDrafts = buildConfigDrafts(indexJobId, filesByPath);

        List<StaticDraft> ordered = new ArrayList<>();
        ordered.addAll(moduleDrafts);
        ordered.addAll(assetDrafts);
        ordered.addAll(upstreamDrafts);
        ordered.addAll(downstreamDrafts);
        ordered.addAll(testDrafts);
        ordered.addAll(configDrafts);

        List<StaticDraft> deduped = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (StaticDraft draft : ordered) {
            if (draft.title() == null || draft.title().isBlank()) {
                continue;
            }
            String key = draft.category() + "\u0000" + draft.title() + "\u0000"
                    + (draft.evidenceFile() == null ? "" : draft.evidenceFile()) + "\u0000"
                    + (draft.evidenceStartLine() == null ? "" : draft.evidenceStartLine()) + "\u0000"
                    + (draft.evidenceRef() == null ? "" : draft.evidenceRef());
            if (seen.add(key)) {
                deduped.add(draft);
            }
        }
        return deduped;
    }

    private void loadEvidenceSeeds(Long ticketId, Long indexJobId, Map<String, IndexedFile> filesByPath,
                                   Map<Long, ImpactSymbol> seedById) {
        String reportJson = investigationMapper.findLatestConcludedReportJson(ticketId);
        if (reportJson == null || reportJson.isBlank()) {
            return;
        }
        InvestigationReport report;
        try {
            report = objectMapper.readValue(reportJson, InvestigationReport.class);
        } catch (Exception e) {
            log.warn("Impact analysis ignored unparseable investigation report for ticket {}: {}",
                    ticketId, e.getClass().getSimpleName());
            return;
        }
        if (report == null || report.evidence() == null) {
            return;
        }
        for (ReportEvidenceItem evidence : report.evidence()) {
            if (seedById.size() >= MAX_SEEDS) {
                return;
            }
            if (evidence == null || evidence.file() == null || evidence.file().isBlank()
                    || evidence.startLine() == null || evidence.endLine() == null) {
                continue;
            }
            String path;
            try {
                path = FileTreeService.normalizePath(evidence.file().trim());
            } catch (RuntimeException e) {
                continue;
            }
            IndexedFile file = filesByPath.get(path);
            if (file == null) {
                continue;
            }
            int start = Math.min(evidence.startLine(), evidence.endLine());
            int end = Math.max(evidence.startLine(), evidence.endLine());
            if (start < 1) {
                continue;
            }
            for (ImpactSymbol symbol : safeList(codeSymbolMapper.findOverlappingInFile(
                    indexJobId, file.getId(), start, end, 10))) {
                if (seedById.size() >= MAX_SEEDS) {
                    return;
                }
                addSeed(seedById, symbol);
            }
        }
    }

    private List<StaticDraft> traverseUpstream(Long indexJobId, Map<Long, ImpactSymbol> seedById,
                                               Set<Long> emitted, Map<Long, ImpactSymbol> reachedSymbols,
                                               Map<String, Integer> testCallerLines) {
        List<StaticDraft> drafts = new ArrayList<>();
        Set<Long> visited = new LinkedHashSet<>(seedById.keySet());
        Deque<QueueEntry> queue = new ArrayDeque<>();
        for (Long seedId : seedById.keySet()) {
            queue.add(new QueueEntry(seedId, 0));
        }
        while (!queue.isEmpty() && drafts.size() < MAX_DIRECTION_ITEMS) {
            QueueEntry current = queue.poll();
            if (current.depth() >= MAX_DEPTH) {
                continue;
            }
            for (ResolvedCallEdge edge : safeList(callEdgeMapper.findResolvedCallers(
                    indexJobId, current.id(), MAX_EDGES_PER_SYMBOL))) {
                if (edge == null) {
                    continue;
                }
                if (edge.callFilePath() != null && edge.callLine() != null && isTestPath(edge.callFilePath())) {
                    testCallerLines.merge(edge.callFilePath(), edge.callLine(), Math::min);
                }
                if (edge.callerSymbolId() == null) {
                    continue;
                }
                if (drafts.size() >= MAX_DIRECTION_ITEMS) {
                    break;
                }
                if (emitted.add(edge.callerSymbolId())) {
                    String callerName = clipLine(edge.callerQualifiedName(), MAX_TITLE);
                    String calleeName = clipLine(edge.calleeQualifiedName(), MAX_TITLE);
                    String detail = clipMulti((callerName == null ? "-" : callerName) + " → "
                            + (calleeName == null ? "-" : calleeName)
                            + "（上游第 " + (current.depth() + 1) + " 层）", MAX_DETAIL);
                    drafts.add(new StaticDraft("UPSTREAM", callerName, detail,
                            clipLine(edge.callFilePath(), MAX_EVIDENCE_FILE), edge.callLine(), edge.callLine(),
                            indexJobId, null, null, null, null, null));
                    reachedSymbols.putIfAbsent(edge.callerSymbolId(), new ImpactSymbol(edge.callerSymbolId(),
                            null, edge.callerFilePath(), null, null, edge.callerQualifiedName(),
                            edge.callerStartLine(), edge.callerEndLine()));
                }
                if (visited.add(edge.callerSymbolId()) && visited.size() <= MAX_VISITED
                        && current.depth() + 1 < MAX_DEPTH) {
                    queue.add(new QueueEntry(edge.callerSymbolId(), current.depth() + 1));
                }
            }
        }
        return drafts;
    }

    private List<StaticDraft> traverseDownstream(Long indexJobId, Map<Long, ImpactSymbol> seedById,
                                                Set<Long> emitted, Map<Long, ImpactSymbol> reachedSymbols,
                                                Map<String, Integer> testCallerLines) {
        List<StaticDraft> drafts = new ArrayList<>();
        Set<Long> visited = new LinkedHashSet<>(seedById.keySet());
        Deque<QueueEntry> queue = new ArrayDeque<>();
        for (Long seedId : seedById.keySet()) {
            queue.add(new QueueEntry(seedId, 0));
        }
        while (!queue.isEmpty() && drafts.size() < MAX_DIRECTION_ITEMS) {
            QueueEntry current = queue.poll();
            if (current.depth() >= MAX_DEPTH) {
                continue;
            }
            for (ResolvedCallEdge edge : safeList(callEdgeMapper.findResolvedCallees(
                    indexJobId, current.id(), MAX_EDGES_PER_SYMBOL))) {
                if (edge == null || edge.calleeSymbolId() == null) {
                    continue;
                }
                if (drafts.size() >= MAX_DIRECTION_ITEMS) {
                    break;
                }
                if (!seedById.containsKey(edge.calleeSymbolId())
                        && emitted.add(edge.calleeSymbolId())) {
                    String callerName = clipLine(edge.callerQualifiedName(), MAX_TITLE);
                    String calleeName = clipLine(edge.calleeQualifiedName(), MAX_TITLE);
                    String detail = clipMulti((callerName == null ? "-" : callerName) + " → "
                            + (calleeName == null ? "-" : calleeName)
                            + "（下游第 " + (current.depth() + 1) + " 层）", MAX_DETAIL);
                    drafts.add(new StaticDraft("DOWNSTREAM", calleeName, detail,
                            clipLine(edge.callFilePath(), MAX_EVIDENCE_FILE), edge.callLine(), edge.callLine(),
                            indexJobId, null, null, null, null, null));
                    reachedSymbols.putIfAbsent(edge.calleeSymbolId(), new ImpactSymbol(edge.calleeSymbolId(),
                            null, edge.calleeFilePath(), null, null, edge.calleeQualifiedName(),
                            edge.calleeStartLine(), edge.calleeEndLine()));
                    // Test files may call a downstream-reached symbol directly; their RESOLVED
                    // caller rows are evidence for TEST_FILE just like upstream callers.
                    for (ResolvedCallEdge callerEdge : safeList(callEdgeMapper.findResolvedCallers(
                            indexJobId, edge.calleeSymbolId(), MAX_EDGES_PER_SYMBOL))) {
                        if (callerEdge != null && callerEdge.callFilePath() != null
                                && callerEdge.callLine() != null && isTestPath(callerEdge.callFilePath())) {
                            testCallerLines.merge(callerEdge.callFilePath(), callerEdge.callLine(), Math::min);
                        }
                    }
                }
                if (visited.add(edge.calleeSymbolId()) && visited.size() <= MAX_VISITED
                        && current.depth() + 1 < MAX_DEPTH) {
                    queue.add(new QueueEntry(edge.calleeSymbolId(), current.depth() + 1));
                }
            }
        }
        return drafts;
    }

    private List<StaticDraft> buildTestDrafts(Long indexJobId, Map<String, IndexedFile> filesByPath,
                                             Map<String, Integer> testCallerLines, Set<String> affectedClassNames) {
        Map<String, TestMatch> matches = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : testCallerLines.entrySet()) {
            String path = entry.getKey();
            if (path != null && entry.getValue() != null && filesByPath.containsKey(path)
                    && matches.size() < MAX_TEST_FILES) {
                matches.put(path, new TestMatch(entry.getValue(), "RESOLVED 调用边调用受影响符号"));
            }
        }
        List<String> sortedPaths = new ArrayList<>(filesByPath.keySet());
        sortedPaths.sort(String::compareTo);
        for (String path : sortedPaths) {
            if (matches.size() >= MAX_TEST_FILES) {
                break;
            }
            if (matches.containsKey(path) || !isTestPath(path)) {
                continue;
            }
            String baseName = baseName(path);
            String matchedClass = null;
            for (String className : affectedClassNames) {
                if (matchesClassName(baseName, className)) {
                    matchedClass = className;
                    break;
                }
            }
            if (matchedClass == null) {
                continue;
            }
            Integer typeLine = codeSymbolMapper.findTypeStartLine(indexJobId, path, baseName);
            int line = typeLine == null || typeLine < 1 ? 1 : typeLine;
            matches.put(path, new TestMatch(line, "类名匹配受影响类 " + matchedClass));
        }
        List<String> sortedMatches = new ArrayList<>(matches.keySet());
        sortedMatches.sort(String::compareTo);
        List<StaticDraft> drafts = new ArrayList<>();
        for (String path : sortedMatches) {
            if (drafts.size() >= MAX_TEST_FILES) {
                break;
            }
            TestMatch match = matches.get(path);
            drafts.add(new StaticDraft("TEST_FILE", clipLine(path, MAX_TITLE),
                    clipMulti("相关测试文件：" + match.reason(), MAX_DETAIL),
                    clipLine(path, MAX_EVIDENCE_FILE), match.line(), match.line(), indexJobId,
                    null, null, null, null, null));
        }
        return drafts;
    }

    private List<StaticDraft> buildConfigDrafts(Long indexJobId, Map<String, IndexedFile> filesByPath) {
        List<String> configPaths = new ArrayList<>();
        for (String path : filesByPath.keySet()) {
            if (isConfigPath(path) && configPaths.size() < MAX_CONFIG_FILES) {
                configPaths.add(path);
            }
        }
        configPaths.sort(String::compareTo);
        List<StaticDraft> drafts = new ArrayList<>();
        for (String path : configPaths) {
            boolean buildFile = ROOT_CONFIG_FILES.contains(path);
            String detail = buildFile ? "构建配置文件（仅记录路径，未读取内容）" : "资源配置文件（仅记录路径，未读取内容）";
            drafts.add(new StaticDraft("CONFIG_FILE", clipLine(path, MAX_TITLE), detail,
                    clipLine(path, MAX_EVIDENCE_FILE), 1, 1, indexJobId, null, null, null, null, null));
        }
        return drafts;
    }

    private CodeLocation representativeLocation(Long indexJobId, List<BusinessCodeRef> refs) {
        for (BusinessCodeRef ref : refs) {
            if (ref == null || ref.getFilePath() == null || ref.getQualifiedName() == null) {
                continue;
            }
            List<ImpactSymbol> symbols = safeList(codeSymbolMapper.findByJobFilePathAndQualifiedName(
                    indexJobId, ref.getFilePath(), ref.getQualifiedName(), 1));
            if (symbols.isEmpty() || symbols.get(0) == null) {
                continue;
            }
            ImpactSymbol symbol = symbols.get(0);
            String filePath = symbol.filePath() == null ? ref.getFilePath() : symbol.filePath();
            return new CodeLocation(filePath, symbol.startLine(), symbol.endLine(), indexJobId);
        }
        return null;
    }

    private void addSeed(Map<Long, ImpactSymbol> seedById, ImpactSymbol symbol) {
        if (symbol == null || symbol.id() == null || seedById.size() >= MAX_SEEDS) {
            return;
        }
        seedById.putIfAbsent(symbol.id(), symbol);
    }

    static boolean isTestPath(String path) {
        if (path == null) {
            return false;
        }
        if (path.startsWith("src/test/") || path.contains("/src/test/")) {
            return true;
        }
        for (String suffix : TEST_FILE_SUFFIXES) {
            if (path.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    static boolean isConfigPath(String path) {
        if (path == null) {
            return false;
        }
        if (ROOT_CONFIG_FILES.contains(path)) {
            return true;
        }
        if (!path.startsWith("src/main/resources/")) {
            return false;
        }
        String lower = path.toLowerCase(Locale.ROOT);
        for (String suffix : RESOURCE_CONFIG_SUFFIXES) {
            if (lower.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesClassName(String fileBaseName, String className) {
        return fileBaseName.equals(className + "Test") || fileBaseName.equals(className + "Tests")
                || fileBaseName.equals(className + "IT") || fileBaseName.equals(className + "ITCase");
    }

    private static String baseName(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        return name.endsWith(".java") ? name.substring(0, name.length() - 5) : name;
    }

    private static String classNameFromPath(String path) {
        if (path == null || !path.endsWith(".java")) {
            return null;
        }
        String name = baseName(path);
        return name.isBlank() ? null : name;
    }

    private static String refMatchKey(String filePath, String qualifiedName) {
        return filePath + "\n" + qualifiedName;
    }

    private String clipLine(String raw, int max) {
        if (raw == null) {
            return null;
        }
        String value = textProcessor.sanitizeSingleLine(raw, max);
        return value == null || value.isBlank() ? null : value;
    }

    private String clipMulti(String raw, int max) {
        if (raw == null) {
            return null;
        }
        String value = textProcessor.sanitizeMultiLine(raw, max);
        return value == null || value.isBlank() ? null : value;
    }

    private static <T> List<T> safeList(List<T> list) {
        return list == null ? List.of() : list;
    }

    private record QueueEntry(Long id, int depth) {
    }

    private record CodeLocation(String file, Integer startLine, Integer endLine, Long indexJobId) {
    }

    private record TestMatch(int line, String reason) {
    }

    /** One deterministic static fact draft before persistence. */
    public record StaticDraft(
            String category,
            String title,
            String detail,
            String evidenceFile,
            Integer evidenceStartLine,
            Integer evidenceEndLine,
            Long evidenceIndexJobId,
            String evidenceRef,
            Long relatedModuleId,
            String relatedModuleName,
            Long relatedAssetId,
            String relatedAssetName) {
    }
}
