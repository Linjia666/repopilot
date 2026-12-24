package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.config.AppProperties;
import com.lin.repopilot.mapper.BusinessAssetMapper;
import com.lin.repopilot.mapper.BusinessCodeRefMapper;
import com.lin.repopilot.mapper.BusinessModuleMapper;
import com.lin.repopilot.mapper.CodeSymbolMapper;
import com.lin.repopilot.mapper.IndexJobMapper;
import com.lin.repopilot.mapper.RepositoryMapper;
import com.lin.repopilot.mapper.SnapshotMapper;
import com.lin.repopilot.model.dto.BusinessModuleImportReportView;
import com.lin.repopilot.model.dto.BusinessModuleImportRequest;
import com.lin.repopilot.model.dto.ImportAssetItem;
import com.lin.repopilot.model.dto.ImportCodeRefItem;
import com.lin.repopilot.model.dto.ImportItemResultView;
import com.lin.repopilot.model.dto.ImportModuleItem;
import com.lin.repopilot.model.entity.BusinessAsset;
import com.lin.repopilot.model.entity.BusinessCodeRef;
import com.lin.repopilot.model.entity.BusinessModule;
import com.lin.repopilot.model.entity.IndexJob;
import com.lin.repopilot.model.entity.RepositoryEntity;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

class BusinessModuleImportServiceTest {

    private static final long REPO_ID = 13L;
    private static final long MODULE_ID = 30L;
    private static final long SNAPSHOT_ID = 11L;
    private static final long JOB_ID = 12L;
    private static final String FAKE_KEY = "ABCDEF1234567890";
    private static final String REF_PATH = "src/main/java/com/mall/pay/service/PayCallbackService.java";
    private static final String REF_FQN = "com.mall.pay.service.PayCallbackService.handle";

    private BusinessModuleMapper moduleMapper;
    private BusinessAssetMapper assetMapper;
    private BusinessCodeRefMapper codeRefMapper;
    private RepositoryMapper repositoryMapper;
    private SnapshotMapper snapshotMapper;
    private IndexJobMapper indexJobMapper;
    private CodeSymbolMapper codeSymbolMapper;
    private BusinessModuleImportService service;

    @BeforeEach
    void setUp() {
        moduleMapper = mock(BusinessModuleMapper.class);
        assetMapper = mock(BusinessAssetMapper.class);
        codeRefMapper = mock(BusinessCodeRefMapper.class);
        repositoryMapper = mock(RepositoryMapper.class);
        snapshotMapper = mock(SnapshotMapper.class);
        indexJobMapper = mock(IndexJobMapper.class);
        codeSymbolMapper = mock(CodeSymbolMapper.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        AppProperties properties = new AppProperties();
        TicketTextProcessor textProcessor = new TicketTextProcessor(new SecretScanner(properties), properties);
        BusinessContextSupport support = new BusinessContextSupport(textProcessor, snapshotMapper,
                indexJobMapper, codeSymbolMapper);
        service = new BusinessModuleImportService(moduleMapper, assetMapper, codeRefMapper, repositoryMapper,
                support, new RepositoryMutationLock(), txManager);
        RepositoryEntity repo = new RepositoryEntity();
        repo.setId(REPO_ID);
        repo.setFullName("fixture/mall-pay");
        when(repositoryMapper.findById(REPO_ID)).thenReturn(repo);
        when(moduleMapper.insert(any(BusinessModule.class))).thenAnswer(inv -> {
            BusinessModule m = inv.getArgument(0);
            m.setId(MODULE_ID);
            return 1;
        });
        when(snapshotMapper.findLatestByRepositoryId(REPO_ID)).thenReturn(snapshot());
        when(indexJobMapper.findLatestSuccessBySnapshotId(SNAPSHOT_ID)).thenReturn(job());
        when(codeSymbolMapper.countByJobPathAndQualifiedName(eq(JOB_ID), eq(REF_PATH), eq(REF_FQN)))
                .thenReturn(1L);
    }

    @Test
    void importCreatesModuleWithAssetsAndValidatedCodeRefs() {
        BusinessModuleImportReportView report = service.importModules(REPO_ID,
                new BusinessModuleImportRequest("taylor", List.of(paymentModule())));
        assertEquals(1, report.total());
        assertEquals(1, report.created());
        assertEquals(0, report.failed());
        ImportItemResultView item = report.items().get(0);
        assertEquals("CREATED", item.status());
        assertEquals(MODULE_ID, item.moduleId());
        assertEquals(4, item.assets().created());
        assertEquals(0, item.assets().updated());
        assertEquals(0, item.assets().unchanged());
        assertEquals(1, item.codeRefs().created());
        assertTrue(item.errors().isEmpty());

        ArgumentCaptor<BusinessAsset> assets = ArgumentCaptor.forClass(BusinessAsset.class);
        verify(assetMapper, org.mockito.Mockito.times(4)).insert(assets.capture());
        ArgumentCaptor<BusinessCodeRef> ref = ArgumentCaptor.forClass(BusinessCodeRef.class);
        verify(codeRefMapper).insert(ref.capture());
        assertEquals("FOUND", ref.getValue().getValidationStatus());
        assertEquals(SNAPSHOT_ID, ref.getValue().getValidatedSnapshotId());
        assertEquals(JOB_ID, ref.getValue().getValidatedIndexJobId());
    }

    @Test
    void identicalReimportIsUnchangedAndDoesNotWrite() {
        BusinessModule existing = module("支付回调", "处理回调");
        when(moduleMapper.findByRepositoryIdAndName(REPO_ID, "支付回调")).thenReturn(existing);
        when(assetMapper.findByNaturalKey(eq(MODULE_ID), any(), any())).thenAnswer(inv -> {
            String type = inv.getArgument(1);
            String name = inv.getArgument(2);
            BusinessAsset a = new BusinessAsset();
            a.setId(100L);
            a.setModuleId(MODULE_ID);
            a.setAssetType(type);
            a.setName(name);
            a.setIdentifier(identifierFor(type, name));
            a.setDetail(detailFor(type, name));
            a.setUrl(urlFor(type, name));
            return a;
        });
        BusinessCodeRef ref = new BusinessCodeRef();
        ref.setId(200L);
        ref.setModuleId(MODULE_ID);
        ref.setFilePath(REF_PATH);
        ref.setQualifiedName(REF_FQN);
        ref.setRefKey(BusinessContextSupport.refKey(REF_PATH, REF_FQN));
        when(codeRefMapper.findByModuleIdAndRefKey(MODULE_ID, ref.getRefKey())).thenReturn(ref);

        BusinessModuleImportReportView report = service.importModules(REPO_ID,
                new BusinessModuleImportRequest("taylor", List.of(paymentModule())));
        ImportItemResultView item = report.items().get(0);
        assertEquals("UNCHANGED", item.status());
        assertEquals(1, report.unchanged());
        assertEquals(4, item.assets().unchanged());
        assertEquals(1, item.codeRefs().unchanged());
        verify(moduleMapper, never()).update(any(), org.mockito.ArgumentMatchers.anyInt());
        verify(assetMapper, never()).update(any());
        verify(assetMapper, never()).insert(any());
        verify(codeRefMapper, never()).insert(any());
    }

    @Test
    void changedModuleAndAssetProduceUpdatedAndMergeWithoutDeleting() {
        BusinessModule existing = module("支付回调", "旧摘要");
        when(moduleMapper.findByRepositoryIdAndName(REPO_ID, "支付回调")).thenReturn(existing);
        when(moduleMapper.update(any(), eq(0))).thenReturn(1);
        BusinessAsset existingApi = new BusinessAsset();
        existingApi.setId(100L);
        existingApi.setModuleId(MODULE_ID);
        existingApi.setAssetType("API");
        existingApi.setName("支付回调通知接口");
        existingApi.setIdentifier("POST /api/pay/notify");
        existingApi.setDetail("旧说明");
        when(assetMapper.findByNaturalKey(eq(MODULE_ID), any(), any())).thenAnswer(inv -> {
            String type = inv.getArgument(1);
            String name = inv.getArgument(2);
            if ("API".equals(type) && "支付回调通知接口".equals(name)) {
                return existingApi;
            }
            if ("DATA_TABLE".equals(type)) {
                BusinessAsset a = new BusinessAsset();
                a.setId(101L);
                a.setModuleId(MODULE_ID);
                a.setAssetType(type);
                a.setName(name);
                a.setIdentifier(identifierFor(type, name));
                a.setDetail(detailFor(type, name));
                return a;
            }
            return null;
        });
        when(codeRefMapper.findByModuleIdAndRefKey(eq(MODULE_ID), any())).thenReturn(null);

        BusinessModuleImportReportView report = service.importModules(REPO_ID,
                new BusinessModuleImportRequest("alice", List.of(paymentModule())));
        ImportItemResultView item = report.items().get(0);
        assertEquals("UPDATED", item.status());
        assertEquals(1, report.updated());
        assertEquals(1, item.assets().unchanged());
        assertEquals(1, item.assets().updated());
        assertEquals(2, item.assets().created());
        assertEquals(1, item.codeRefs().created());
        verify(moduleMapper).update(any(), eq(0));
        verify(assetMapper).update(any());
        verify(assetMapper, never()).deleteByIdAndModuleId(anyLong(), anyLong());
        verify(codeRefMapper, never()).deleteByIdAndModuleId(anyLong(), anyLong());
    }

    @Test
    void failedItemIsIsolatedAndOtherItemsStillSucceed() {
        ImportModuleItem bad = new ImportModuleItem("坏模块", null, null, null,
                List.of(new ImportAssetItem("DOC_LINK", "坏链接", null, null, "javascript:alert(1)")), null);
        ImportModuleItem good = new ImportModuleItem("支付订单", "订单上下文", null, null, null, null);
        BusinessModuleImportReportView report = service.importModules(REPO_ID,
                new BusinessModuleImportRequest("taylor", List.of(bad, good)));
        assertEquals(2, report.total());
        assertEquals(1, report.failed());
        assertEquals(1, report.created());
        assertEquals("FAILED", report.items().get(0).status());
        assertFalse(report.items().get(0).errors().isEmpty());
        assertEquals(0, report.items().get(0).assets().created());
        assertEquals("CREATED", report.items().get(1).status());
        assertEquals("支付订单", report.items().get(1).name());
        ArgumentCaptor<BusinessModule> captor = ArgumentCaptor.forClass(BusinessModule.class);
        verify(moduleMapper).insert(captor.capture());
        assertEquals("支付订单", captor.getValue().getName());
    }

    @Test
    void duplicateModuleNamesInPayloadMarkLaterItemFailed() {
        ImportModuleItem item = new ImportModuleItem("支付回调", "摘要", null, null, List.of(), List.of());
        BusinessModuleImportReportView report = service.importModules(REPO_ID,
                new BusinessModuleImportRequest("taylor", List.of(item, item)));
        assertEquals("CREATED", report.items().get(0).status());
        assertEquals("FAILED", report.items().get(1).status());
        assertTrue(report.items().get(1).errors().get(0).contains("模块名重复"));
        verify(moduleMapper, org.mockito.Mockito.times(1)).insert(any());
    }

    @Test
    void duplicateModuleNamesAreDetectedCaseInsensitively() {
        ImportModuleItem upper = new ImportModuleItem("PayCallback", "摘要", null, null, List.of(), List.of());
        ImportModuleItem lower = new ImportModuleItem("paycallback", "摘要", null, null, List.of(), List.of());
        BusinessModuleImportReportView report = service.importModules(REPO_ID,
                new BusinessModuleImportRequest("taylor", List.of(upper, lower)));
        assertEquals("CREATED", report.items().get(0).status());
        assertEquals("FAILED", report.items().get(1).status());
        assertTrue(report.items().get(1).errors().get(0).contains("模块名重复"));
        verify(moduleMapper, org.mockito.Mockito.times(1)).insert(any());
    }

    @Test
    void repositoryDisappearingDuringImportFailsItemWithoutWrites() {
        RepositoryEntity repo = new RepositoryEntity();
        repo.setId(REPO_ID);
        repo.setFullName("fixture/mall-pay");
        when(repositoryMapper.findById(REPO_ID)).thenReturn(repo, (RepositoryEntity) null);
        BusinessModuleImportReportView report = service.importModules(REPO_ID,
                new BusinessModuleImportRequest("taylor", List.of(oneModule())));
        assertEquals(1, report.failed());
        assertEquals("FAILED", report.items().get(0).status());
        assertTrue(report.items().get(0).errors().get(0).contains("仓库不存在"));
        verify(moduleMapper, never()).insert(any());
    }

    @Test
    void topLevelValidationRejectsEmptyAndOversizeModules() {
        BizException empty = assertThrows(BizException.class,
                () -> service.importModules(REPO_ID, new BusinessModuleImportRequest("taylor", List.of())));
        assertEquals(ErrorCode.INVALID_PARAMETER, empty.errorCode());

        List<ImportModuleItem> tooMany = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            tooMany.add(new ImportModuleItem("m" + i, null, null, null, null, null));
        }
        BizException over = assertThrows(BizException.class,
                () -> service.importModules(REPO_ID, new BusinessModuleImportRequest("taylor", tooMany)));
        assertEquals(ErrorCode.INVALID_PARAMETER, over.errorCode());

        BizException noOp = assertThrows(BizException.class,
                () -> service.importModules(REPO_ID, new BusinessModuleImportRequest(" ", List.of(oneModule()))));
        assertEquals(ErrorCode.INVALID_PARAMETER, noOp.errorCode());
    }

    @Test
    void perItemLimitsAndDuplicatesAreReportedAsFailed() {
        List<ImportAssetItem> assets = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            assets.add(new ImportAssetItem("PROCESS", "流程" + i, null, null, null));
        }
        ImportModuleItem tooManyAssets = new ImportModuleItem("模块A", null, null, null, assets, null);
        ImportModuleItem duplicateAsset = new ImportModuleItem("模块B", null, null, null,
                List.of(new ImportAssetItem("API", "同一接口", null, null, null),
                        new ImportAssetItem("API", "同一接口", null, null, null)), null);
        BusinessModuleImportReportView report = service.importModules(REPO_ID,
                new BusinessModuleImportRequest("taylor", List.of(tooManyAssets, duplicateAsset)));
        assertEquals(2, report.failed());
        assertTrue(report.items().get(0).errors().get(0).contains("不能超过 50"));
        assertTrue(report.items().get(1).errors().stream().anyMatch(e -> e.contains("重复")));
        verify(moduleMapper, never()).insert(any());
    }

    @Test
    void importTextIsMaskedAndOversizeIsRejected() {
        String longDesc = "x".repeat(5001);
        ImportModuleItem masked = new ImportModuleItem("支付回调", "摘要", "api_key=" + FAKE_KEY, "taylor",
                null, null);
        ImportModuleItem oversize = new ImportModuleItem("超长描述", null, longDesc, null, null, null);
        BusinessModuleImportReportView report = service.importModules(REPO_ID,
                new BusinessModuleImportRequest("taylor", List.of(masked, oversize)));
        assertEquals(1, report.created());
        assertEquals(1, report.failed());
        assertEquals("FAILED", report.items().get(1).status());
        assertTrue(report.items().get(1).errors().get(0).contains("不能超过 5000"));

        ArgumentCaptor<BusinessModule> captor = ArgumentCaptor.forClass(BusinessModule.class);
        verify(moduleMapper).insert(captor.capture());
        BusinessModule saved = captor.getValue();
        assertFalse(saved.getDescription().contains(FAKE_KEY));
        assertTrue(saved.getDescription().contains("AB***90"));
    }

    @Test
    void concurrentUniqueKeyConflictBecomesFailedItemNot500() {
        when(moduleMapper.insert(any())).thenThrow(new DuplicateKeyException("dup"));
        BusinessModuleImportReportView report = service.importModules(REPO_ID,
                new BusinessModuleImportRequest("taylor", List.of(oneModule())));
        assertEquals(1, report.failed());
        assertEquals("FAILED", report.items().get(0).status());
        assertTrue(report.items().get(0).errors().get(0).contains("唯一键冲突"));
    }

    @Test
    void invalidCodeRefPathOrQualifiedNameFailsItem() {
        ImportModuleItem item = new ImportModuleItem("支付回调", null, null, null, null,
                List.of(new ImportCodeRefItem("../escape.java", "a.B.c")));
        BusinessModuleImportReportView report = service.importModules(REPO_ID,
                new BusinessModuleImportRequest("taylor", List.of(item)));
        assertEquals(1, report.failed());
        verify(moduleMapper, never()).insert(any());
    }

    private static ImportModuleItem oneModule() {
        return new ImportModuleItem("支付回调", null, null, null, null, null);
    }

    private static ImportModuleItem paymentModule() {
        List<ImportAssetItem> assets = List.of(
                new ImportAssetItem("API", "支付回调通知接口", "POST /api/pay/notify", "参数 notifyId/orderId/amount", null),
                new ImportAssetItem("DATA_TABLE", "pay_order", "pay_order", "支付订单表", null),
                new ImportAssetItem("PROCESS", "支付回调处理流程", null, "验签 → 幂等校验 → 入账", null),
                new ImportAssetItem("DOC_LINK", "支付回调接入文档", null, null, "https://example.com/docs/pay/notify"));
        return new ImportModuleItem("支付回调", "处理回调", "处理支付渠道异步回调", "payment-team", assets,
                List.of(new ImportCodeRefItem(REF_PATH, REF_FQN)));
    }

    private static String identifierFor(String type, String name) {
        if ("API".equals(type)) {
            return "POST /api/pay/notify";
        }
        if ("DATA_TABLE".equals(type)) {
            return "pay_order";
        }
        return null;
    }

    private static String detailFor(String type, String name) {
        return switch (type) {
            case "API" -> "参数 notifyId/orderId/amount";
            case "DATA_TABLE" -> "支付订单表";
            case "PROCESS" -> "验签 → 幂等校验 → 入账";
            default -> null;
        };
    }

    private static String urlFor(String type, String name) {
        return "DOC_LINK".equals(type) ? "https://example.com/docs/pay/notify" : null;
    }

    private static BusinessModule module(String name, String summary) {
        BusinessModule m = new BusinessModule();
        m.setId(MODULE_ID);
        m.setRepositoryId(REPO_ID);
        m.setName(name);
        m.setSummary(summary);
        m.setDescription("处理支付渠道异步回调");
        m.setOwner("payment-team");
        m.setLockVersion(0);
        return m;
    }

    private static RepositorySnapshot snapshot() {
        RepositorySnapshot s = new RepositorySnapshot();
        s.setId(SNAPSHOT_ID);
        s.setRepositoryId(REPO_ID);
        s.setCommitSha("560cb84eb0c9367d9098e9f04d3a5ac3a2d9f51f");
        return s;
    }

    private static IndexJob job() {
        IndexJob j = new IndexJob();
        j.setId(JOB_ID);
        j.setSnapshotId(SNAPSHOT_ID);
        j.setStatus("SUCCESS");
        return j;
    }
}
