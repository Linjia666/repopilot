package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.BusinessAssetMapper;
import com.lin.repopilot.mapper.BusinessCodeRefMapper;
import com.lin.repopilot.mapper.BusinessModuleMapper;
import com.lin.repopilot.mapper.CallEdgeMapper;
import com.lin.repopilot.mapper.CodeSymbolMapper;
import com.lin.repopilot.mapper.IndexedFileMapper;
import com.lin.repopilot.mapper.TicketBusinessModuleMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.model.dto.CallEdgeView;
import com.lin.repopilot.model.dto.ImpactSymbol;
import com.lin.repopilot.model.dto.ResolvedCallEdge;
import com.lin.repopilot.model.entity.BusinessAsset;
import com.lin.repopilot.model.entity.BusinessCodeRef;
import com.lin.repopilot.model.entity.BusinessModule;
import com.lin.repopilot.model.entity.IndexedFile;
import com.lin.repopilot.model.entity.TicketBusinessModule;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ImpactStaticAnalyzerTest {

    private static final long REPO_ID = 13L;
    private static final long TICKET_ID = 1L;
    private static final long JOB_ID = 12L;
    private static final long MODULE_ID = 3L;
    private static final String NOTIFY_PATH = "src/main/java/com/mall/pay/controller/PayNotifyController.java";
    private static final String CALLBACK_PATH = "src/main/java/com/mall/pay/service/PayCallbackService.java";
    private static final String ACCOUNT_PATH = "src/main/java/com/mall/pay/service/PayAccountService.java";
    private static final String NOTIFY_QN = "com.mall.pay.controller.PayNotifyController.notify";
    private static final String HANDLE_QN = "com.mall.pay.service.PayCallbackService.handle";
    private static final String MISSING_QN = "com.mall.pay.service.PayCallbackService.missingMethod";
    private static final String CREDIT_QN = "com.mall.pay.service.PayAccountService.credit";
    private static final int EDGE_LIMIT = ImpactStaticAnalyzer.MAX_EDGES_PER_SYMBOL;

    private TicketBusinessModuleMapper ticketLinkMapper;
    private BusinessModuleMapper moduleMapper;
    private BusinessAssetMapper assetMapper;
    private BusinessCodeRefMapper codeRefMapper;
    private IndexedFileMapper indexedFileMapper;
    private CodeSymbolMapper codeSymbolMapper;
    private CallEdgeMapper callEdgeMapper;
    private TicketInvestigationMapper investigationMapper;
    private ImpactStaticAnalyzer analyzer;

    @BeforeEach
    void setUp() {
        ticketLinkMapper = mock(TicketBusinessModuleMapper.class);
        moduleMapper = mock(BusinessModuleMapper.class);
        assetMapper = mock(BusinessAssetMapper.class);
        codeRefMapper = mock(BusinessCodeRefMapper.class);
        indexedFileMapper = mock(IndexedFileMapper.class);
        codeSymbolMapper = mock(CodeSymbolMapper.class);
        callEdgeMapper = mock(CallEdgeMapper.class);
        investigationMapper = mock(TicketInvestigationMapper.class);
        AppProperties properties = new AppProperties();
        TicketTextProcessor textProcessor = new TicketTextProcessor(new SecretScanner(properties), properties);
        analyzer = new ImpactStaticAnalyzer(ticketLinkMapper, moduleMapper, assetMapper, codeRefMapper,
                indexedFileMapper, codeSymbolMapper, callEdgeMapper, investigationMapper,
                new ObjectMapper(), textProcessor);
    }

    @Test
    void collectsStaticFactsFromLinkedModuleWithResolvedEvidence() {
        IndexedFile pom = file(1L, "pom.xml", 40);
        IndexedFile notifyFile = file(2L, NOTIFY_PATH, 19);
        IndexedFile callbackFile = file(3L, CALLBACK_PATH, 19);
        IndexedFile accountFile = file(4L, ACCOUNT_PATH, 17);
        when(indexedFileMapper.findByIndexJobId(JOB_ID)).thenReturn(List.of(pom, notifyFile, callbackFile, accountFile));

        TicketBusinessModule link = new TicketBusinessModule();
        link.setTicketId(TICKET_ID);
        link.setModuleId(MODULE_ID);
        when(ticketLinkMapper.findByTicketId(TICKET_ID)).thenReturn(List.of(link));
        BusinessModule module = module(MODULE_ID, REPO_ID, "支付回调",
                "处理支付渠道异步回调并驱动订单与账户入账", "payment-team");
        when(moduleMapper.findById(MODULE_ID)).thenReturn(module);
        when(moduleMapper.findByRepositoryId(REPO_ID)).thenReturn(List.of(module));

        when(codeRefMapper.findByModuleId(MODULE_ID)).thenReturn(List.of(
                ref(1L, MODULE_ID, NOTIFY_PATH, NOTIFY_QN),
                ref(2L, MODULE_ID, CALLBACK_PATH, HANDLE_QN),
                ref(3L, MODULE_ID, CALLBACK_PATH, MISSING_QN, "NOT_FOUND")));
        ImpactSymbol notifySym = symbol(101L, 2L, NOTIFY_PATH, NOTIFY_QN, 16, 18);
        ImpactSymbol handleSym = symbol(102L, 3L, CALLBACK_PATH, HANDLE_QN, 15, 19);
        when(codeSymbolMapper.findByJobFilePathAndQualifiedName(JOB_ID, NOTIFY_PATH, NOTIFY_QN, 5))
                .thenReturn(List.of(notifySym));
        when(codeSymbolMapper.findByJobFilePathAndQualifiedName(JOB_ID, NOTIFY_PATH, NOTIFY_QN, 1))
                .thenReturn(List.of(notifySym));
        when(codeSymbolMapper.findByJobFilePathAndQualifiedName(JOB_ID, CALLBACK_PATH, HANDLE_QN, 5))
                .thenReturn(List.of(handleSym));
        when(codeSymbolMapper.findByJobFilePathAndQualifiedName(JOB_ID, CALLBACK_PATH, MISSING_QN, 5))
                .thenReturn(List.of());
        when(callEdgeMapper.findResolvedCallers(JOB_ID, 102L, EDGE_LIMIT)).thenReturn(List.of(
                edge(1L, 101L, NOTIFY_QN, NOTIFY_PATH, 16, 18, 102L, HANDLE_QN, CALLBACK_PATH, 15, 19,
                        NOTIFY_PATH, 17)));
        when(callEdgeMapper.findResolvedCallees(JOB_ID, 102L, EDGE_LIMIT)).thenReturn(List.of(
                edge(2L, 102L, HANDLE_QN, CALLBACK_PATH, 15, 19, 103L, CREDIT_QN, ACCOUNT_PATH, 7, 12,
                        CALLBACK_PATH, 17)));

        when(assetMapper.findByModuleId(MODULE_ID)).thenReturn(List.of(
                asset(11L, MODULE_ID, "API", "支付回调通知接口", "POST /api/pay/notify", "参数 notifyId/orderId/amount", null),
                asset(12L, MODULE_ID, "DATA_TABLE", "pay_order", "pay_order", "支付订单表", null),
                asset(13L, MODULE_ID, "PROCESS", "支付回调处理流程", null, "验签 → 幂等校验 → 更新订单 → 账户入账", null),
                asset(14L, MODULE_ID, "DOC_LINK", "支付回调接入文档", null, null,
                        "https://example.com/docs/pay/notify")));

        List<ImpactStaticAnalyzer.StaticDraft> drafts = analyzer.analyze(REPO_ID, TICKET_ID, JOB_ID);

        assertEquals(List.of("MODULE", "API", "DATA_TABLE", "PROCESS", "DOC_LINK", "UPSTREAM", "DOWNSTREAM",
                        "CONFIG_FILE"),
                drafts.stream().map(ImpactStaticAnalyzer.StaticDraft::category).toList());

        ImpactStaticAnalyzer.StaticDraft mod = drafts.get(0);
        assertEquals("支付回调", mod.title());
        assertTrue(mod.detail().contains("工单关联业务模块"));
        assertTrue(mod.detail().contains("payment-team"));
        assertEquals(MODULE_ID, mod.relatedModuleId());
        assertEquals("支付回调", mod.relatedModuleName());
        assertEquals(NOTIFY_PATH, mod.evidenceFile());
        assertEquals(16, mod.evidenceStartLine());
        assertEquals(18, mod.evidenceEndLine());
        assertEquals(JOB_ID, mod.evidenceIndexJobId());
        assertNull(mod.evidenceRef());

        ImpactStaticAnalyzer.StaticDraft api = drafts.get(1);
        assertEquals("API", api.category());
        assertEquals("支付回调通知接口", api.title());
        assertTrue(api.detail().contains("POST /api/pay/notify"));
        assertTrue(api.detail().contains("所属模块：支付回调"));
        assertEquals(11L, api.relatedAssetId());
        assertEquals("支付回调通知接口", api.relatedAssetName());
        assertEquals(NOTIFY_PATH, api.evidenceFile());
        assertEquals(JOB_ID, api.evidenceIndexJobId());

        ImpactStaticAnalyzer.StaticDraft doc = drafts.get(4);
        assertEquals("DOC_LINK", doc.category());
        assertTrue(doc.detail().contains("https://example.com/docs/pay/notify"));

        ImpactStaticAnalyzer.StaticDraft upstream = drafts.get(5);
        assertEquals("UPSTREAM", upstream.category());
        assertEquals(NOTIFY_QN, upstream.title());
        assertTrue(upstream.detail().contains("PayCallbackService.handle"));
        assertTrue(upstream.detail().contains("上游第 1 层"));
        assertEquals(NOTIFY_PATH, upstream.evidenceFile());
        assertEquals(17, upstream.evidenceStartLine());
        assertEquals(17, upstream.evidenceEndLine());
        assertEquals(JOB_ID, upstream.evidenceIndexJobId());

        ImpactStaticAnalyzer.StaticDraft downstream = drafts.get(6);
        assertEquals("DOWNSTREAM", downstream.category());
        assertEquals(CREDIT_QN, downstream.title());
        assertTrue(downstream.detail().contains("PayCallbackService.handle"));
        assertTrue(downstream.detail().contains("下游第 1 层"));
        assertEquals(CALLBACK_PATH, downstream.evidenceFile());
        assertEquals(17, downstream.evidenceStartLine());
        assertEquals(JOB_ID, downstream.evidenceIndexJobId());
        assertFalse(drafts.stream().anyMatch(d -> HANDLE_QN.equals(d.title()) && "DOWNSTREAM".equals(d.category())));

        ImpactStaticAnalyzer.StaticDraft config = drafts.get(7);
        assertEquals("pom.xml", config.title());
        assertTrue(config.detail().contains("仅记录路径，未读取内容"));
        assertEquals("pom.xml", config.evidenceFile());
        assertEquals(1, config.evidenceStartLine());
        assertEquals(1, config.evidenceEndLine());
        assertEquals(JOB_ID, config.evidenceIndexJobId());
    }

    @Test
    void resolvedOnlyQueriesExcludeUnresolvedEdgesAndLegacyMethodsAreNeverUsed() throws Exception {
        Method callers = CallEdgeMapper.class.getMethod("findResolvedCallers", Long.class, Long.class, int.class);
        Method callees = CallEdgeMapper.class.getMethod("findResolvedCallees", Long.class, Long.class, int.class);
        String callersSql = String.join(" ", callers.getAnnotation(Select.class).value());
        String calleesSql = String.join(" ", callees.getAnnotation(Select.class).value());
        assertTrue(callersSql.contains("resolution_status = 'RESOLVED'"));
        assertTrue(callersSql.contains("caller_symbol_id IS NOT NULL"));
        assertTrue(callersSql.contains("callee_symbol_id IS NOT NULL"));
        assertTrue(calleesSql.contains("resolution_status = 'RESOLVED'"));
        assertTrue(calleesSql.contains("caller_symbol_id IS NOT NULL"));
        assertTrue(calleesSql.contains("callee_symbol_id IS NOT NULL"));

        stubSingleLinkedModuleWithNotifySeed();
        // Legacy unfiltered queries would return edges; the analyzer must never call them.
        when(callEdgeMapper.findCallers(eq(JOB_ID), anyLong(), anyInt(), anyLong()))
                .thenReturn(List.of(mock(CallEdgeView.class)));
        when(callEdgeMapper.findCallees(eq(JOB_ID), anyLong(), anyInt(), anyLong()))
                .thenReturn(List.of(mock(CallEdgeView.class)));

        List<ImpactStaticAnalyzer.StaticDraft> drafts = analyzer.analyze(REPO_ID, TICKET_ID, JOB_ID);

        verify(callEdgeMapper, never()).findCallers(anyLong(), anyLong(), anyInt(), anyLong());
        verify(callEdgeMapper, never()).findCallees(anyLong(), anyLong(), anyInt(), anyLong());
        assertTrue(drafts.stream().noneMatch(d -> "UPSTREAM".equals(d.category()) || "DOWNSTREAM".equals(d.category())));
    }

    @Test
    void matchesInvestigationEvidenceByFileLineRangeAndIgnoresRejectedEvidence() {
        IndexedFile notifyFile = file(2L, NOTIFY_PATH, 19);
        IndexedFile accountFile = file(4L, ACCOUNT_PATH, 17);
        when(indexedFileMapper.findByIndexJobId(JOB_ID)).thenReturn(List.of(notifyFile, accountFile));
        when(ticketLinkMapper.findByTicketId(TICKET_ID)).thenReturn(List.of());
        when(moduleMapper.findByRepositoryId(REPO_ID)).thenReturn(List.of());
        String report = "{\"problemRestatement\":\"重复入账\",\"rootCauseHypotheses\":[{\"hypothesis\":\"无幂等\","
                + "\"confidence\":\"HIGH\"}],\"evidence\":[{\"file\":\"" + ACCOUNT_PATH + "\",\"startLine\":5,"
                + "\"endLine\":12,\"note\":\"credit\",\"unresolved\":false}],\"impactScope\":\"支付\","
                + "\"fixSuggestions\":[\"加幂等\"],\"confidence\":\"HIGH\",\"uncertainties\":[],"
                + "\"evidenceSummary\":{\"submitted\":1,\"valid\":1,\"rejected\":0},\"rejectedEvidence\":[{"
                + "\"file\":\"" + NOTIFY_PATH + "\",\"startLine\":1,\"endLine\":2,\"note\":\"x\","
                + "\"reasons\":[\"invalid\"]}],\"warnings\":[],\"confidenceAdjusted\":false,"
                + "\"unresolvedEvidenceCount\":0}";
        when(investigationMapper.findLatestConcludedReportJson(TICKET_ID)).thenReturn(report);
        ImpactSymbol creditSym = symbol(103L, 4L, ACCOUNT_PATH, CREDIT_QN, 7, 12);
        when(codeSymbolMapper.findOverlappingInFile(eq(JOB_ID), eq(4L), eq(5), eq(12), anyInt()))
                .thenReturn(List.of(creditSym));
        when(callEdgeMapper.findResolvedCallees(JOB_ID, 103L, EDGE_LIMIT)).thenReturn(List.of(
                edge(5L, 103L, CREDIT_QN, ACCOUNT_PATH, 7, 12, 104L, "com.mall.pay.service.LedgerService.record",
                        ACCOUNT_PATH, 14, 16, ACCOUNT_PATH, 11)));

        List<ImpactStaticAnalyzer.StaticDraft> drafts = analyzer.analyze(REPO_ID, TICKET_ID, JOB_ID);

        verify(codeSymbolMapper).findOverlappingInFile(eq(JOB_ID), eq(4L), eq(5), eq(12), anyInt());
        verify(codeSymbolMapper, never()).findOverlappingInFile(eq(JOB_ID), eq(2L), anyInt(), anyInt(), anyInt());
        verify(codeSymbolMapper, never()).findByJobFilePathAndQualifiedName(anyLong(), any(), any(), anyInt());
        ImpactStaticAnalyzer.StaticDraft downstream = drafts.stream()
                .filter(d -> "DOWNSTREAM".equals(d.category())).findFirst().orElseThrow();
        assertEquals("com.mall.pay.service.LedgerService.record", downstream.title());
        assertEquals(ACCOUNT_PATH, downstream.evidenceFile());
        assertEquals(11, downstream.evidenceStartLine());
        assertEquals(JOB_ID, downstream.evidenceIndexJobId());
    }

    @Test
    void unparseableInvestigationReportIsIgnored() {
        when(indexedFileMapper.findByIndexJobId(JOB_ID)).thenReturn(List.of());
        when(ticketLinkMapper.findByTicketId(TICKET_ID)).thenReturn(List.of());
        when(investigationMapper.findLatestConcludedReportJson(TICKET_ID)).thenReturn("{not-json");

        List<ImpactStaticAnalyzer.StaticDraft> drafts = analyzer.analyze(REPO_ID, TICKET_ID, JOB_ID);

        assertTrue(drafts.isEmpty());
    }

    @Test
    void findsTestFilesByResolvedCallerAndClassName() {
        String testCallerPath = "src/test/java/com/mall/pay/PayCallbackServiceIT.java";
        String classMatchPath = "src/test/java/com/mall/pay/PayAccountServiceTest.java";
        String testsSuffixPath = "src/test/java/com/mall/pay/PayNotifyControllerTests.java";
        String unrelatedPath = "src/test/java/com/mall/pay/HelperTest.java";
        IndexedFile notifyFile = file(2L, NOTIFY_PATH, 19);
        IndexedFile callbackFile = file(3L, CALLBACK_PATH, 19);
        IndexedFile accountFile = file(4L, ACCOUNT_PATH, 17);
        IndexedFile testCaller = file(20L, testCallerPath, 40);
        IndexedFile classMatch = file(21L, classMatchPath, 40);
        IndexedFile testsSuffix = file(22L, testsSuffixPath, 40);
        IndexedFile unrelated = file(23L, unrelatedPath, 40);
        when(indexedFileMapper.findByIndexJobId(JOB_ID)).thenReturn(
                List.of(notifyFile, callbackFile, accountFile, testCaller, classMatch, testsSuffix, unrelated));

        stubSingleLinkedModuleWithNotifySeed();
        when(callEdgeMapper.findResolvedCallers(JOB_ID, 101L, EDGE_LIMIT)).thenReturn(List.of(
                edge(10L, 201L, "com.mall.pay.PayCallbackServiceIT.callback", testCallerPath, 28, 32,
                        101L, NOTIFY_QN, NOTIFY_PATH, 16, 18, testCallerPath, 30)));
        when(callEdgeMapper.findResolvedCallees(JOB_ID, 101L, EDGE_LIMIT)).thenReturn(List.of(
                edge(11L, 101L, NOTIFY_QN, NOTIFY_PATH, 16, 18, 102L, HANDLE_QN, CALLBACK_PATH, 15, 19,
                        NOTIFY_PATH, 17)));
        when(callEdgeMapper.findResolvedCallees(JOB_ID, 102L, EDGE_LIMIT)).thenReturn(List.of(
                edge(12L, 102L, HANDLE_QN, CALLBACK_PATH, 15, 19, 103L, CREDIT_QN, ACCOUNT_PATH, 7, 12,
                        CALLBACK_PATH, 17)));
        when(codeSymbolMapper.findTypeStartLine(JOB_ID, classMatchPath, "PayAccountServiceTest")).thenReturn(12);

        List<ImpactStaticAnalyzer.StaticDraft> drafts = analyzer.analyze(REPO_ID, TICKET_ID, JOB_ID);

        List<ImpactStaticAnalyzer.StaticDraft> tests = drafts.stream()
                .filter(d -> "TEST_FILE".equals(d.category())).toList();
        assertEquals(List.of(classMatchPath, testCallerPath, testsSuffixPath),
                tests.stream().map(ImpactStaticAnalyzer.StaticDraft::title).toList());
        ImpactStaticAnalyzer.StaticDraft callerTest = tests.stream()
                .filter(d -> testCallerPath.equals(d.title())).findFirst().orElseThrow();
        assertEquals(30, callerTest.evidenceStartLine());
        assertEquals(30, callerTest.evidenceEndLine());
        assertTrue(callerTest.detail().contains("RESOLVED 调用边"));
        assertEquals(JOB_ID, callerTest.evidenceIndexJobId());
        ImpactStaticAnalyzer.StaticDraft matchedByClass = tests.stream()
                .filter(d -> classMatchPath.equals(d.title())).findFirst().orElseThrow();
        assertEquals(12, matchedByClass.evidenceStartLine());
        assertTrue(matchedByClass.detail().contains("类名匹配受影响类 PayAccountService"));
        ImpactStaticAnalyzer.StaticDraft testsSuffixDraft = tests.stream()
                .filter(d -> testsSuffixPath.equals(d.title())).findFirst().orElseThrow();
        assertEquals(1, testsSuffixDraft.evidenceStartLine());
        assertTrue(testsSuffixDraft.detail().contains("PayNotifyController"));
        verify(codeSymbolMapper, never()).findTypeStartLine(JOB_ID, unrelatedPath, "HelperTest");
        // Test caller is also an upstream symbol (RESOLVED caller of the seed).
        assertTrue(drafts.stream().anyMatch(d -> "UPSTREAM".equals(d.category())
                && "com.mall.pay.PayCallbackServiceIT.callback".equals(d.title())));
    }

    @Test
    void capsTestFilesAtFifty() {
        List<IndexedFile> files = new ArrayList<>();
        files.add(file(2L, NOTIFY_PATH, 19));
        List<ResolvedCallEdge> edges = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            String testPath = "src/test/java/T" + (i < 10 ? "0" : "") + i + "Test.java";
            files.add(file(100L + i, testPath, 10));
            edges.add(edge(1000L + i, 2000L + i, "T" + i + "Test.call", testPath, 1, 5, 101L,
                    NOTIFY_QN, NOTIFY_PATH, 16, 18, testPath, i + 1));
        }
        when(indexedFileMapper.findByIndexJobId(JOB_ID)).thenReturn(files);
        stubSingleLinkedModuleWithNotifySeed();
        when(callEdgeMapper.findResolvedCallers(JOB_ID, 101L, EDGE_LIMIT)).thenReturn(edges);

        List<ImpactStaticAnalyzer.StaticDraft> drafts = analyzer.analyze(REPO_ID, TICKET_ID, JOB_ID);

        List<ImpactStaticAnalyzer.StaticDraft> tests = drafts.stream()
                .filter(d -> "TEST_FILE".equals(d.category())).toList();
        assertEquals(50, tests.size());
        assertEquals("src/test/java/T00Test.java", tests.get(0).title());
        assertEquals("src/test/java/T49Test.java", tests.get(49).title());
    }

    @Test
    void findsConfigFilesFromWhitelistOnly() {
        String[] paths = {"pom.xml", "build.gradle.kts", "src/main/resources/application.yml",
                "src/main/resources/mapper/User.xml", "src/main/java/com/x/notes.xml", "config/pom.xml",
                "src/test/resources/application.yml", "src/main/resources/static/app.js",
                "src/main/resources/application.properties"};
        List<IndexedFile> files = new ArrayList<>();
        for (int i = 0; i < paths.length; i++) {
            files.add(file(i + 1L, paths[i], 20));
        }
        when(indexedFileMapper.findByIndexJobId(JOB_ID)).thenReturn(files);
        when(ticketLinkMapper.findByTicketId(TICKET_ID)).thenReturn(List.of());

        List<ImpactStaticAnalyzer.StaticDraft> drafts = analyzer.analyze(REPO_ID, TICKET_ID, JOB_ID);

        assertEquals(List.of("build.gradle.kts", "pom.xml", "src/main/resources/application.properties",
                        "src/main/resources/application.yml", "src/main/resources/mapper/User.xml"),
                drafts.stream().map(ImpactStaticAnalyzer.StaticDraft::title).toList());
        assertTrue(drafts.stream().allMatch(d -> "CONFIG_FILE".equals(d.category())
                && Integer.valueOf(1).equals(d.evidenceStartLine()) && JOB_ID == d.evidenceIndexJobId()));
        ImpactStaticAnalyzer.StaticDraft pom = drafts.stream().filter(d -> "pom.xml".equals(d.title()))
                .findFirst().orElseThrow();
        assertTrue(pom.detail().contains("构建配置文件"));
        ImpactStaticAnalyzer.StaticDraft yml = drafts.stream()
                .filter(d -> "src/main/resources/application.yml".equals(d.title())).findFirst().orElseThrow();
        assertTrue(yml.detail().contains("资源配置文件"));
    }

    @Test
    void includesModuleHittingReachedSymbolAndItsAssets() {
        IndexedFile notifyFile = file(2L, NOTIFY_PATH, 19);
        IndexedFile accountFile = file(4L, ACCOUNT_PATH, 17);
        when(indexedFileMapper.findByIndexJobId(JOB_ID)).thenReturn(List.of(notifyFile, accountFile));
        TicketBusinessModule link = new TicketBusinessModule();
        link.setTicketId(TICKET_ID);
        link.setModuleId(MODULE_ID);
        when(ticketLinkMapper.findByTicketId(TICKET_ID)).thenReturn(List.of(link));
        BusinessModule payModule = module(MODULE_ID, REPO_ID, "支付回调", "回调处理", "payment-team");
        BusinessModule orderModule = module(4L, REPO_ID, "支付订单", "订单生命周期", "payment-team");
        when(moduleMapper.findById(MODULE_ID)).thenReturn(payModule);
        when(moduleMapper.findByRepositoryId(REPO_ID)).thenReturn(List.of(payModule, orderModule));
        when(codeRefMapper.findByModuleId(MODULE_ID)).thenReturn(List.of(ref(1L, MODULE_ID, NOTIFY_PATH, NOTIFY_QN)));
        when(codeRefMapper.findByModuleId(4L)).thenReturn(List.of(ref(2L, 4L, ACCOUNT_PATH, CREDIT_QN)));
        ImpactSymbol notifySym = symbol(101L, 2L, NOTIFY_PATH, NOTIFY_QN, 16, 18);
        ImpactSymbol creditSym = symbol(103L, 4L, ACCOUNT_PATH, CREDIT_QN, 7, 12);
        when(codeSymbolMapper.findByJobFilePathAndQualifiedName(JOB_ID, NOTIFY_PATH, NOTIFY_QN, 5))
                .thenReturn(List.of(notifySym));
        when(codeSymbolMapper.findByJobFilePathAndQualifiedName(JOB_ID, NOTIFY_PATH, NOTIFY_QN, 1))
                .thenReturn(List.of(notifySym));
        when(codeSymbolMapper.findByJobFilePathAndQualifiedName(JOB_ID, ACCOUNT_PATH, CREDIT_QN, 1))
                .thenReturn(List.of(creditSym));
        when(callEdgeMapper.findResolvedCallees(JOB_ID, 101L, EDGE_LIMIT)).thenReturn(List.of(
                edge(1L, 101L, NOTIFY_QN, NOTIFY_PATH, 16, 18, 103L, CREDIT_QN, ACCOUNT_PATH, 7, 12,
                        NOTIFY_PATH, 17)));
        when(assetMapper.findByModuleId(MODULE_ID)).thenReturn(List.of());
        when(assetMapper.findByModuleId(4L)).thenReturn(List.of(
                asset(21L, 4L, "API", "订单查询接口", "GET /api/pay/order/{orderId}", "查询支付订单状态", null)));

        List<ImpactStaticAnalyzer.StaticDraft> drafts = analyzer.analyze(REPO_ID, TICKET_ID, JOB_ID);

        List<ImpactStaticAnalyzer.StaticDraft> modules = drafts.stream().filter(d -> "MODULE".equals(d.category())).toList();
        assertEquals(2, modules.size());
        ImpactStaticAnalyzer.StaticDraft order = modules.stream().filter(d -> "支付订单".equals(d.title()))
                .findFirst().orElseThrow();
        assertTrue(order.detail().contains("代码关联命中受影响符号"));
        assertTrue(order.detail().contains(CREDIT_QN));
        assertEquals(4L, order.relatedModuleId());
        assertEquals(ACCOUNT_PATH, order.evidenceFile());
        assertEquals(7, order.evidenceStartLine());
        ImpactStaticAnalyzer.StaticDraft api = drafts.stream()
                .filter(d -> "API".equals(d.category()) && "订单查询接口".equals(d.title())).findFirst().orElseThrow();
        assertEquals(4L, api.relatedModuleId());
        assertEquals(21L, api.relatedAssetId());
        assertEquals(ACCOUNT_PATH, api.evidenceFile());
        assertEquals(JOB_ID, api.evidenceIndexJobId());
        assertTrue(drafts.stream().anyMatch(d -> "DOWNSTREAM".equals(d.category()) && CREDIT_QN.equals(d.title())));
    }

    @Test
    void moduleWithoutResolvableCodeUsesReferenceEvidence() {
        when(indexedFileMapper.findByIndexJobId(JOB_ID)).thenReturn(List.of());
        TicketBusinessModule link = new TicketBusinessModule();
        link.setTicketId(TICKET_ID);
        link.setModuleId(MODULE_ID);
        when(ticketLinkMapper.findByTicketId(TICKET_ID)).thenReturn(List.of(link));
        BusinessModule module = module(MODULE_ID, REPO_ID, "支付回调", "回调处理", "payment-team");
        when(moduleMapper.findById(MODULE_ID)).thenReturn(module);
        when(moduleMapper.findByRepositoryId(REPO_ID)).thenReturn(List.of(module));
        when(codeRefMapper.findByModuleId(MODULE_ID)).thenReturn(List.of(ref(1L, MODULE_ID, CALLBACK_PATH, MISSING_QN)));
        when(codeSymbolMapper.findByJobFilePathAndQualifiedName(JOB_ID, CALLBACK_PATH, MISSING_QN, 1))
                .thenReturn(List.of());
        when(assetMapper.findByModuleId(MODULE_ID)).thenReturn(List.of(
                asset(11L, MODULE_ID, "API", "支付回调通知接口", "POST /api/pay/notify", "说明", null)));

        List<ImpactStaticAnalyzer.StaticDraft> drafts = analyzer.analyze(REPO_ID, TICKET_ID, JOB_ID);

        assertEquals(2, drafts.size());
        ImpactStaticAnalyzer.StaticDraft mod = drafts.get(0);
        assertEquals("MODULE", mod.category());
        assertNull(mod.evidenceFile());
        assertNull(mod.evidenceStartLine());
        assertNull(mod.evidenceEndLine());
        assertNull(mod.evidenceIndexJobId());
        assertEquals("business_module:" + MODULE_ID, mod.evidenceRef());
        ImpactStaticAnalyzer.StaticDraft api = drafts.get(1);
        assertEquals("API", api.category());
        assertNull(api.evidenceFile());
        assertNull(api.evidenceIndexJobId());
        assertEquals("business_asset:11", api.evidenceRef());
        assertEquals(MODULE_ID, api.relatedModuleId());
    }

    @Test
    void dedupesRepeatedSymbolsHandlesCyclesAndStopsAtDepthThree() {
        when(indexedFileMapper.findByIndexJobId(JOB_ID)).thenReturn(List.of());
        stubSingleLinkedModuleWithNotifySeed();
        when(callEdgeMapper.findResolvedCallees(JOB_ID, 101L, EDGE_LIMIT)).thenReturn(List.of(
                edge(1L, 101L, NOTIFY_QN, NOTIFY_PATH, 16, 18, 201L, "A1", NOTIFY_PATH, 1, 2, NOTIFY_PATH, 10),
                edge(2L, 101L, NOTIFY_QN, NOTIFY_PATH, 16, 18, 201L, "A1", NOTIFY_PATH, 1, 2, NOTIFY_PATH, 12),
                edge(3L, 101L, NOTIFY_QN, NOTIFY_PATH, 16, 18, 101L, NOTIFY_QN, NOTIFY_PATH, 16, 18,
                        NOTIFY_PATH, 9)));
        when(callEdgeMapper.findResolvedCallees(JOB_ID, 201L, EDGE_LIMIT)).thenReturn(List.of(
                edge(4L, 201L, "A1", NOTIFY_PATH, 1, 2, 202L, "A2", NOTIFY_PATH, 3, 4, NOTIFY_PATH, 11)));
        when(callEdgeMapper.findResolvedCallees(JOB_ID, 202L, EDGE_LIMIT)).thenReturn(List.of(
                edge(5L, 202L, "A2", NOTIFY_PATH, 3, 4, 203L, "A3", NOTIFY_PATH, 5, 6, NOTIFY_PATH, 12)));
        when(callEdgeMapper.findResolvedCallees(JOB_ID, 203L, EDGE_LIMIT)).thenReturn(List.of(
                edge(6L, 203L, "A3", NOTIFY_PATH, 5, 6, 204L, "A4", NOTIFY_PATH, 7, 8, NOTIFY_PATH, 13)));

        List<ImpactStaticAnalyzer.StaticDraft> drafts = analyzer.analyze(REPO_ID, TICKET_ID, JOB_ID);

        List<ImpactStaticAnalyzer.StaticDraft> downstream = drafts.stream()
                .filter(d -> "DOWNSTREAM".equals(d.category())).toList();
        assertEquals(List.of("A1", "A2", "A3"), downstream.stream()
                .map(ImpactStaticAnalyzer.StaticDraft::title).toList());
        assertEquals(10, downstream.get(0).evidenceStartLine());
        verify(callEdgeMapper, never()).findResolvedCallees(JOB_ID, 203L, EDGE_LIMIT);
    }

    @Test
    void capsEachDirectionAtOneHundredItems() {
        when(indexedFileMapper.findByIndexJobId(JOB_ID)).thenReturn(List.of());
        stubSingleLinkedModuleWithNotifySeed();
        List<ResolvedCallEdge> edges = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            edges.add(edge(1000L + i, 101L, NOTIFY_QN, NOTIFY_PATH, 16, 18, 500L + i, "C" + i, NOTIFY_PATH, 1, 2,
                    NOTIFY_PATH, 20 + i));
        }
        when(callEdgeMapper.findResolvedCallees(JOB_ID, 101L, EDGE_LIMIT)).thenReturn(edges);

        List<ImpactStaticAnalyzer.StaticDraft> drafts = analyzer.analyze(REPO_ID, TICKET_ID, JOB_ID);

        assertEquals(100, drafts.stream().filter(d -> "DOWNSTREAM".equals(d.category())).count());
    }

    @Test
    void resolvesSeedWithoutTrustingCachedValidationStatus() {
        when(indexedFileMapper.findByIndexJobId(JOB_ID)).thenReturn(List.of());
        TicketBusinessModule link = new TicketBusinessModule();
        link.setTicketId(TICKET_ID);
        link.setModuleId(MODULE_ID);
        when(ticketLinkMapper.findByTicketId(TICKET_ID)).thenReturn(List.of(link));
        BusinessModule module = module(MODULE_ID, REPO_ID, "支付回调", "回调处理", "payment-team");
        when(moduleMapper.findById(MODULE_ID)).thenReturn(module);
        when(moduleMapper.findByRepositoryId(REPO_ID)).thenReturn(List.of(module));
        // Cached status says NOT_FOUND (stale); the baseline index query is the only source of truth.
        when(codeRefMapper.findByModuleId(MODULE_ID)).thenReturn(List.of(
                ref(1L, MODULE_ID, CALLBACK_PATH, HANDLE_QN, "NOT_FOUND")));
        ImpactSymbol handleSym = symbol(102L, 3L, CALLBACK_PATH, HANDLE_QN, 15, 19);
        when(codeSymbolMapper.findByJobFilePathAndQualifiedName(JOB_ID, CALLBACK_PATH, HANDLE_QN, 5))
                .thenReturn(List.of(handleSym));
        when(codeSymbolMapper.findByJobFilePathAndQualifiedName(JOB_ID, CALLBACK_PATH, HANDLE_QN, 1))
                .thenReturn(List.of(handleSym));
        when(callEdgeMapper.findResolvedCallees(JOB_ID, 102L, EDGE_LIMIT)).thenReturn(List.of(
                edge(1L, 102L, HANDLE_QN, CALLBACK_PATH, 15, 19, 103L, CREDIT_QN, ACCOUNT_PATH, 7, 12,
                        CALLBACK_PATH, 17)));

        List<ImpactStaticAnalyzer.StaticDraft> drafts = analyzer.analyze(REPO_ID, TICKET_ID, JOB_ID);

        assertTrue(drafts.stream().anyMatch(d -> "DOWNSTREAM".equals(d.category()) && CREDIT_QN.equals(d.title())));
    }

    @Test
    void findsTestFileCallingDownstreamReachedSymbol() {
        String testPath = "src/test/java/com/mall/pay/PayAccountServiceTest.java";
        IndexedFile notifyFile = file(2L, NOTIFY_PATH, 19);
        IndexedFile accountFile = file(4L, ACCOUNT_PATH, 17);
        IndexedFile testFile = file(21L, testPath, 40);
        when(indexedFileMapper.findByIndexJobId(JOB_ID)).thenReturn(List.of(notifyFile, accountFile, testFile));
        stubSingleLinkedModuleWithNotifySeed();
        when(callEdgeMapper.findResolvedCallees(JOB_ID, 101L, EDGE_LIMIT)).thenReturn(List.of(
                edge(1L, 101L, NOTIFY_QN, NOTIFY_PATH, 16, 18, 103L, CREDIT_QN, ACCOUNT_PATH, 7, 12,
                        NOTIFY_PATH, 17)));
        when(callEdgeMapper.findResolvedCallers(JOB_ID, 103L, EDGE_LIMIT)).thenReturn(List.of(
                edge(2L, 301L, "com.mall.pay.PayAccountServiceTest.credit", testPath, 24, 28,
                        103L, CREDIT_QN, ACCOUNT_PATH, 7, 12, testPath, 25)));

        List<ImpactStaticAnalyzer.StaticDraft> drafts = analyzer.analyze(REPO_ID, TICKET_ID, JOB_ID);

        ImpactStaticAnalyzer.StaticDraft testDraft = drafts.stream()
                .filter(d -> "TEST_FILE".equals(d.category()) && testPath.equals(d.title()))
                .findFirst().orElseThrow();
        assertEquals(25, testDraft.evidenceStartLine());
        assertEquals(25, testDraft.evidenceEndLine());
        assertTrue(testDraft.detail().contains("RESOLVED 调用边"));
    }

    private void stubSingleLinkedModuleWithNotifySeed() {
        TicketBusinessModule link = new TicketBusinessModule();
        link.setTicketId(TICKET_ID);
        link.setModuleId(MODULE_ID);
        when(ticketLinkMapper.findByTicketId(TICKET_ID)).thenReturn(List.of(link));
        BusinessModule module = module(MODULE_ID, REPO_ID, "支付回调", "回调处理", "payment-team");
        when(moduleMapper.findById(MODULE_ID)).thenReturn(module);
        when(moduleMapper.findByRepositoryId(REPO_ID)).thenReturn(List.of(module));
        when(codeRefMapper.findByModuleId(MODULE_ID)).thenReturn(List.of(ref(1L, MODULE_ID, NOTIFY_PATH, NOTIFY_QN)));
        ImpactSymbol notifySym = symbol(101L, 2L, NOTIFY_PATH, NOTIFY_QN, 16, 18);
        when(codeSymbolMapper.findByJobFilePathAndQualifiedName(JOB_ID, NOTIFY_PATH, NOTIFY_QN, 5))
                .thenReturn(List.of(notifySym));
        when(codeSymbolMapper.findByJobFilePathAndQualifiedName(JOB_ID, NOTIFY_PATH, NOTIFY_QN, 1))
                .thenReturn(List.of(notifySym));
    }

    private static IndexedFile file(long id, String path, int lineCount) {
        IndexedFile f = new IndexedFile();
        f.setId(id);
        f.setIndexJobId(JOB_ID);
        f.setPath(path);
        f.setLineCount(lineCount);
        return f;
    }

    private static BusinessModule module(long id, long repoId, String name, String summary, String owner) {
        BusinessModule m = new BusinessModule();
        m.setId(id);
        m.setRepositoryId(repoId);
        m.setName(name);
        m.setSummary(summary);
        m.setOwner(owner);
        return m;
    }

    private static BusinessAsset asset(long id, long moduleId, String type, String name, String identifier,
                                       String detail, String url) {
        BusinessAsset a = new BusinessAsset();
        a.setId(id);
        a.setModuleId(moduleId);
        a.setAssetType(type);
        a.setName(name);
        a.setIdentifier(identifier);
        a.setDetail(detail);
        a.setUrl(url);
        return a;
    }

    private static BusinessCodeRef ref(long id, long moduleId, String path, String qn) {
        return ref(id, moduleId, path, qn, "FOUND");
    }

    private static BusinessCodeRef ref(long id, long moduleId, String path, String qn, String status) {
        BusinessCodeRef r = new BusinessCodeRef();
        r.setId(id);
        r.setModuleId(moduleId);
        r.setFilePath(path);
        r.setQualifiedName(qn);
        r.setValidationStatus(status);
        return r;
    }

    private static ImpactSymbol symbol(long id, long fileId, String path, String qn, int start, int end) {
        String name = qn.substring(qn.lastIndexOf('.') + 1);
        return new ImpactSymbol(id, fileId, path, "METHOD", name, qn, start, end);
    }

    private static ResolvedCallEdge edge(long id, long callerId, String callerQn, String callerPath,
                                         int callerStart, int callerEnd, long calleeId, String calleeQn,
                                         String calleePath, int calleeStart, int calleeEnd, String callPath,
                                         int callLine) {
        return new ResolvedCallEdge(id, callerId, calleeId, callerQn, callerPath, callerStart, callerEnd,
                calleeQn, calleePath, calleeStart, calleeEnd, callPath, callLine);
    }
}
