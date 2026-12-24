package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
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
import com.lin.repopilot.mapper.TicketBusinessModuleMapper;
import com.lin.repopilot.model.dto.BusinessAssetRequest;
import com.lin.repopilot.model.dto.BusinessCodeRefRequest;
import com.lin.repopilot.model.dto.BusinessModuleCreateRequest;
import com.lin.repopilot.model.dto.BusinessModuleDetailView;
import com.lin.repopilot.model.dto.BusinessModuleUpdateRequest;
import com.lin.repopilot.model.entity.BusinessAsset;
import com.lin.repopilot.model.entity.BusinessCodeRef;
import com.lin.repopilot.model.entity.BusinessModule;
import com.lin.repopilot.model.entity.IndexJob;
import com.lin.repopilot.model.entity.RepositoryEntity;
import com.lin.repopilot.model.entity.RepositorySnapshot;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

class BusinessModuleServiceTest {

    private static final long REPO_ID = 13L;
    private static final long MODULE_ID = 30L;
    private static final long SNAPSHOT_ID = 11L;
    private static final long JOB_ID = 12L;
    private static final String FAKE_KEY = "ABCDEF1234567890";

    private BusinessModuleMapper moduleMapper;
    private BusinessAssetMapper assetMapper;
    private BusinessCodeRefMapper codeRefMapper;
    private TicketBusinessModuleMapper ticketLinkMapper;
    private RepositoryMapper repositoryMapper;
    private SnapshotMapper snapshotMapper;
    private IndexJobMapper indexJobMapper;
    private CodeSymbolMapper codeSymbolMapper;
    private BusinessModuleService service;
    private final AtomicReference<BusinessModule> savedModule = new AtomicReference<>();
    private final AtomicReference<BusinessAsset> savedAsset = new AtomicReference<>();
    private final AtomicReference<BusinessCodeRef> savedRef = new AtomicReference<>();

    @BeforeEach
    void setUp() {
        moduleMapper = mock(BusinessModuleMapper.class);
        assetMapper = mock(BusinessAssetMapper.class);
        codeRefMapper = mock(BusinessCodeRefMapper.class);
        ticketLinkMapper = mock(TicketBusinessModuleMapper.class);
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
        service = new BusinessModuleService(moduleMapper, assetMapper, codeRefMapper, ticketLinkMapper,
                repositoryMapper, support, new RepositoryMutationLock(), new TicketMutationLock(), txManager);
        when(repositoryMapper.findById(REPO_ID)).thenReturn(repository());
        when(moduleMapper.findById(anyLong())).thenAnswer(inv -> savedModule.get());
        when(assetMapper.findByIdAndModuleId(anyLong(), anyLong())).thenAnswer(inv -> savedAsset.get());
        when(codeRefMapper.findByIdAndModuleId(anyLong(), anyLong())).thenAnswer(inv -> savedRef.get());
        when(moduleMapper.insert(any(BusinessModule.class))).thenAnswer(inv -> {
            BusinessModule m = inv.getArgument(0);
            m.setId(MODULE_ID);
            savedModule.set(m);
            return 1;
        });
        when(assetMapper.insert(any(BusinessAsset.class))).thenAnswer(inv -> {
            BusinessAsset a = inv.getArgument(0);
            a.setId(50L);
            savedAsset.set(a);
            return 1;
        });
        when(codeRefMapper.insert(any(BusinessCodeRef.class))).thenAnswer(inv -> {
            BusinessCodeRef r = inv.getArgument(0);
            r.setId(60L);
            savedRef.set(r);
            return 1;
        });
        when(assetMapper.findByModuleId(anyLong())).thenReturn(List.of());
        when(codeRefMapper.findByModuleId(anyLong())).thenReturn(List.of());
        when(ticketLinkMapper.findLinkedTicketsByModuleId(anyLong())).thenReturn(List.of());
    }

    @Test
    void createModuleSanitizesSecretsAndPersists() {
        BusinessModuleDetailView view = service.createModule(REPO_ID,
                new BusinessModuleCreateRequest("支付回调 api_key=" + FAKE_KEY,
                        "摘要", "描述\u001b[31m危险", "payment-team", "taylor"));

        ArgumentCaptor<BusinessModule> captor = ArgumentCaptor.forClass(BusinessModule.class);
        verify(moduleMapper).insert(captor.capture());
        BusinessModule saved = captor.getValue();
        assertFalse(saved.getName().contains(FAKE_KEY));
        assertTrue(saved.getName().contains("AB***90"));
        assertFalse(saved.getDescription().contains("\u001b"));
        assertEquals("taylor", saved.getCreatedBy());
        assertEquals(0, saved.getLockVersion());
        assertEquals(MODULE_ID, view.id());
        assertEquals("fixture/mall-pay", view.repositoryFullName());
    }

    @Test
    void createModuleDuplicateNameReturnsModuleExists() {
        when(moduleMapper.findByRepositoryIdAndName(REPO_ID, "支付回调"))
                .thenReturn(module(MODULE_ID, "支付回调", "taylor"));

        BizException e = assertThrows(BizException.class, () -> service.createModule(REPO_ID,
                new BusinessModuleCreateRequest("支付回调", null, null, null, "taylor")));
        assertEquals(ErrorCode.MODULE_EXISTS, e.errorCode());
        verify(moduleMapper, never()).insert(any());
    }

    @Test
    void createModuleRequiresOperatorAndName() {
        BizException noOp = assertThrows(BizException.class, () -> service.createModule(REPO_ID,
                new BusinessModuleCreateRequest("支付回调", null, null, null, " ")));
        assertEquals(ErrorCode.INVALID_PARAMETER, noOp.errorCode());

        BizException noName = assertThrows(BizException.class, () -> service.createModule(REPO_ID,
                new BusinessModuleCreateRequest(" ", null, null, null, "taylor")));
        assertEquals(ErrorCode.INVALID_PARAMETER, noName.errorCode());
    }

    @Test
    void updateModuleUsesLockVersionAndConflict() {
        savedModule.set(module(MODULE_ID, "支付回调", "taylor"));
        when(moduleMapper.findByRepositoryIdAndName(REPO_ID, "支付回调2")).thenReturn(null);
        when(moduleMapper.update(any(), eq(3))).thenReturn(0);
        when(moduleMapper.findById(MODULE_ID)).thenReturn(module(MODULE_ID, "支付回调", "taylor"));

        BizException e = assertThrows(BizException.class, () -> service.updateModule(MODULE_ID,
                new BusinessModuleUpdateRequest("支付回调2", null, null, null, "alice", 2)));
        assertEquals(ErrorCode.MODULE_CONFLICT, e.errorCode());
        verify(moduleMapper).update(any(), eq(2));
    }

    @Test
    void deleteModuleBlockedByTicketLinkAndAllowedOtherwise() {
        savedModule.set(module(MODULE_ID, "支付回调", "taylor"));
        when(ticketLinkMapper.countActiveByModuleId(MODULE_ID)).thenReturn(2);

        BizException e = assertThrows(BizException.class, () -> service.deleteModule(MODULE_ID, "taylor"));
        assertEquals(ErrorCode.MODULE_IN_USE, e.errorCode());
        verify(moduleMapper, never()).deleteById(anyLong());

        when(ticketLinkMapper.countActiveByModuleId(MODULE_ID)).thenReturn(0);
        service.deleteModule(MODULE_ID, "taylor");
        verify(ticketLinkMapper).deleteByModuleId(MODULE_ID);
        verify(moduleMapper).deleteById(MODULE_ID);
    }

    @Test
    void addAssetValidatesTypeUrlAndMasksDetail() {
        savedModule.set(module(MODULE_ID, "支付回调", "taylor"));
        when(assetMapper.findByNaturalKey(MODULE_ID, "DOC_LINK", "接入文档")).thenReturn(null);

        assertCode(ErrorCode.INVALID_PARAMETER, () -> service.addAsset(MODULE_ID,
                new BusinessAssetRequest("DOC_LINK", "接入文档", null, null, "javascript:alert(1)", "taylor")));
        assertCode(ErrorCode.INVALID_PARAMETER, () -> service.addAsset(MODULE_ID,
                new BusinessAssetRequest("DOC_LINK", "接入文档", null, null, "https://user:pw@example.com/doc", "taylor")));
        assertCode(ErrorCode.INVALID_PARAMETER, () -> service.addAsset(MODULE_ID,
                new BusinessAssetRequest("API", "接口", "GET /x", null, "https://example.com", "taylor")));

        service.addAsset(MODULE_ID, new BusinessAssetRequest("DOC_LINK", "接入文档", null,
                "token=" + FAKE_KEY, "https://example.com/docs/pay", "taylor"));
        assertFalse(savedAsset.get().getDetail().contains(FAKE_KEY));
        assertTrue(savedAsset.get().getDetail().contains("AB***90"));
        assertEquals("https://example.com/docs/pay", savedAsset.get().getUrl());
    }

    @Test
    void addAssetDuplicateReturnsAssetExistsAndUpdateDeleteWork() {
        savedModule.set(module(MODULE_ID, "支付回调", "taylor"));
        BusinessAsset existing = asset(50L, MODULE_ID, "API", "回调接口", "POST /api/pay/notify");
        savedAsset.set(existing);
        when(assetMapper.findByNaturalKey(MODULE_ID, "API", "回调接口")).thenReturn(existing);
        assertCode(ErrorCode.ASSET_EXISTS, () -> service.addAsset(MODULE_ID,
                new BusinessAssetRequest("API", "回调接口", "POST /api/pay/notify", null, null, "taylor")));

        when(assetMapper.findByNaturalKey(MODULE_ID, "API", "新接口")).thenReturn(null);
        when(assetMapper.update(any())).thenReturn(1);
        service.updateAsset(MODULE_ID, 50L,
                new BusinessAssetRequest("API", "新接口", "POST /new", "说明", null, "alice"));
        verify(assetMapper).update(any());

        when(assetMapper.deleteByIdAndModuleId(50L, MODULE_ID)).thenReturn(1);
        service.deleteAsset(MODULE_ID, 50L, "alice");
        verify(assetMapper).deleteByIdAndModuleId(50L, MODULE_ID);
    }

    @Test
    void codeRefDistinguishesNoSnapshotNoIndexNotFoundAndFound() {
        savedModule.set(module(MODULE_ID, "支付回调", "taylor"));
        when(codeRefMapper.findByModuleIdAndRefKey(anyLong(), any())).thenReturn(null);

        BusinessCodeRefRequest req = new BusinessCodeRefRequest(
                "src/main/java/com/mall/pay/service/PayCallbackService.java",
                "com.mall.pay.service.PayCallbackService.handle", "taylor");

        service.addCodeRef(MODULE_ID, req);
        assertEquals("NO_SNAPSHOT", savedRef.get().getValidationStatus());

        when(snapshotMapper.findLatestByRepositoryId(REPO_ID)).thenReturn(snapshot());
        when(indexJobMapper.findLatestSuccessBySnapshotId(SNAPSHOT_ID)).thenReturn(null);
        service.addCodeRef(MODULE_ID, req);
        assertEquals("NO_INDEX", savedRef.get().getValidationStatus());
        assertEquals(SNAPSHOT_ID, savedRef.get().getValidatedSnapshotId());
        assertEquals(null, savedRef.get().getValidatedIndexJobId());

        when(indexJobMapper.findLatestSuccessBySnapshotId(SNAPSHOT_ID)).thenReturn(job());
        when(codeSymbolMapper.countByJobPathAndQualifiedName(JOB_ID,
                "src/main/java/com/mall/pay/service/PayCallbackService.java",
                "com.mall.pay.service.PayCallbackService.handle")).thenReturn(1L);
        service.addCodeRef(MODULE_ID, req);
        assertEquals("FOUND", savedRef.get().getValidationStatus());
        assertEquals(JOB_ID, savedRef.get().getValidatedIndexJobId());

        when(codeSymbolMapper.countByJobPathAndQualifiedName(anyLong(), any(), any())).thenReturn(0L);
        service.addCodeRef(MODULE_ID, req);
        assertEquals("NOT_FOUND", savedRef.get().getValidationStatus());
    }

    @Test
    void codeRefRejectsInvalidPathAndQualifiedNameAndDuplicate() {
        savedModule.set(module(MODULE_ID, "支付回调", "taylor"));
        assertCode(ErrorCode.PATH_FORBIDDEN, () -> service.addCodeRef(MODULE_ID,
                new BusinessCodeRefRequest("../secret.java", "a.B.c", "taylor")));
        assertCode(ErrorCode.PATH_FORBIDDEN, () -> service.addCodeRef(MODULE_ID,
                new BusinessCodeRefRequest("/abs/A.java", "a.B.c", "taylor")));
        assertCode(ErrorCode.PATH_FORBIDDEN, () -> service.addCodeRef(MODULE_ID,
                new BusinessCodeRefRequest("src/A\u0001.java", "a.B.c", "taylor")));
        assertCode(ErrorCode.INVALID_PARAMETER, () -> service.addCodeRef(MODULE_ID,
                new BusinessCodeRefRequest("src/A.java", "a.B c", "taylor")));

        BusinessCodeRef existing = ref(60L, MODULE_ID, "NO_INDEX");
        when(codeRefMapper.findByModuleIdAndRefKey(eq(MODULE_ID), any())).thenReturn(existing);
        assertCode(ErrorCode.CODE_REF_EXISTS, () -> service.addCodeRef(MODULE_ID,
                new BusinessCodeRefRequest("src/A.java", "a.B.c", "taylor")));
    }

    @Test
    void revalidateRefreshesStatusesAndDetailShowsStaleFlag() {
        savedModule.set(module(MODULE_ID, "支付回调", "taylor"));
        BusinessCodeRef existing = ref(60L, MODULE_ID, "NO_INDEX");
        existing.setFilePath("src/A.java");
        existing.setQualifiedName("a.B.c");
        existing.setValidatedSnapshotId(SNAPSHOT_ID);
        existing.setValidatedIndexJobId(null);
        savedRef.set(existing);
        when(codeRefMapper.findByModuleId(MODULE_ID)).thenReturn(List.of(existing));
        when(snapshotMapper.findLatestByRepositoryId(REPO_ID)).thenReturn(snapshot());
        when(indexJobMapper.findLatestSuccessBySnapshotId(SNAPSHOT_ID)).thenReturn(job());
        when(codeSymbolMapper.countByJobPathAndQualifiedName(JOB_ID, "src/A.java", "a.B.c")).thenReturn(1L);

        when(codeRefMapper.updateValidation(eq(60L), eq(MODULE_ID), eq("FOUND"), eq(SNAPSHOT_ID),
                eq(JOB_ID), any())).thenAnswer(inv -> {
            existing.setValidationStatus("FOUND");
            existing.setValidatedSnapshotId(SNAPSHOT_ID);
            existing.setValidatedIndexJobId(JOB_ID);
            existing.setValidatedAt(inv.getArgument(5));
            return 1;
        });

        BusinessModuleDetailView detail = service.revalidateModule(MODULE_ID);
        verify(codeRefMapper).updateValidation(eq(60L), eq(MODULE_ID), eq("FOUND"), eq(SNAPSHOT_ID),
                eq(JOB_ID), any());
        assertEquals(1, detail.foundCount());
        assertEquals("FOUND", detail.codeRefs().get(0).validationStatus());
        assertFalse(detail.codeRefs().get(0).stale());
    }

    @Test
    void getModuleAggregatesCountsAndStaleFlag() {
        savedModule.set(module(MODULE_ID, "支付回调", "taylor"));
        BusinessCodeRef found = ref(60L, MODULE_ID, "FOUND");
        found.setValidatedSnapshotId(SNAPSHOT_ID);
        found.setValidatedIndexJobId(JOB_ID);
        BusinessCodeRef stale = ref(61L, MODULE_ID, "NOT_FOUND");
        stale.setValidatedSnapshotId(SNAPSHOT_ID);
        stale.setValidatedIndexJobId(11L);
        when(codeRefMapper.findByModuleId(MODULE_ID)).thenReturn(List.of(found, stale));
        when(snapshotMapper.findLatestByRepositoryId(REPO_ID)).thenReturn(snapshot());
        when(indexJobMapper.findLatestSuccessBySnapshotId(SNAPSHOT_ID)).thenReturn(job());
        when(assetMapper.findByModuleId(MODULE_ID)).thenReturn(List.of(
                asset(50L, MODULE_ID, "API", "接口", "POST /api/pay/notify"),
                asset(51L, MODULE_ID, "DATA_TABLE", "pay_order", "pay_order"),
                asset(52L, MODULE_ID, "PROCESS", "流程", null)));
        when(ticketLinkMapper.findByModuleId(MODULE_ID)).thenReturn(List.of());
        when(ticketLinkMapper.findLinkedTicketsByModuleId(MODULE_ID)).thenReturn(List.of(
                new com.lin.repopilot.model.dto.LinkedTicketView(1L, "BUG-20261224-0001", "支付回调重复通知",
                        "FIXING", "P1", "DATA", REPO_ID, null, "taylor", null)));

        BusinessModuleDetailView detail = service.getModule(MODULE_ID);
        assertEquals(2, detail.codeRefCount());
        assertEquals(1, detail.foundCount());
        assertEquals(1, detail.notFoundCount());
        assertEquals(3, detail.assetCount());
        assertEquals(1, detail.linkedTicketCount());
        assertEquals(JOB_ID, detail.currentIndexJobId());
        assertFalse(detail.codeRefs().get(0).stale());
        assertTrue(detail.codeRefs().get(1).stale());
    }

    @Test
    void listModulesValidatesPagingAndReturnsSummary() {
        when(moduleMapper.countPage(REPO_ID, null)).thenReturn(1L);
        BusinessModule m = module(MODULE_ID, "支付回调", "taylor");
        m.setSummary("处理回调");
        when(moduleMapper.findPage(REPO_ID, null, 0, 20)).thenReturn(List.of(m));
        when(codeRefMapper.findByModuleId(MODULE_ID)).thenReturn(List.of(ref(60L, MODULE_ID, "FOUND")));
        when(assetMapper.countByModuleId(MODULE_ID)).thenReturn(2L);
        when(ticketLinkMapper.countByModuleId(MODULE_ID)).thenReturn(1);

        var page = service.listModules(REPO_ID, null, 1, 20);
        assertEquals(1, page.total());
        assertEquals("支付回调", page.items().get(0).name());
        assertEquals(2, page.items().get(0).assetCount());
        assertEquals(1, page.items().get(0).foundCount());

        assertCode(ErrorCode.INVALID_PARAMETER, () -> service.listModules(REPO_ID, null, 0, 20));
        assertCode(ErrorCode.INVALID_PARAMETER, () -> service.listModules(REPO_ID, null, 1, 101));
    }

    @Test
    void deleteModuleClearsHistoricalLinksOfSoftDeletedTickets() {
        savedModule.set(module(MODULE_ID, "支付回调", "taylor"));
        when(ticketLinkMapper.countActiveByModuleId(MODULE_ID)).thenReturn(0);
        service.deleteModule(MODULE_ID, "taylor");
        verify(ticketLinkMapper).deleteByModuleId(MODULE_ID);
        verify(moduleMapper).deleteById(MODULE_ID);
    }

    @Test
    void notFoundErrorsForModuleAssetAndCodeRef() {
        savedModule.set(null);
        assertCode(ErrorCode.MODULE_NOT_FOUND, () -> service.getModule(999L));
        savedModule.set(module(MODULE_ID, "支付回调", "taylor"));
        savedAsset.set(null);
        assertCode(ErrorCode.ASSET_NOT_FOUND, () -> service.deleteAsset(MODULE_ID, 999L, "taylor"));
        savedRef.set(null);
        assertCode(ErrorCode.CODE_REF_NOT_FOUND, () -> service.deleteCodeRef(MODULE_ID, 999L, "taylor"));
    }

    @Test
    void duplicateKeyOnCreateIsTranslated() {
        when(moduleMapper.insert(any())).thenThrow(new DuplicateKeyException("dup"));
        BizException e = assertThrows(BizException.class, () -> service.createModule(REPO_ID,
                new BusinessModuleCreateRequest("支付回调", null, null, null, "taylor")));
        assertEquals(ErrorCode.MODULE_EXISTS, e.errorCode());
    }

    private static void assertCode(ErrorCode code, Runnable action) {
        BizException e = assertThrows(BizException.class, action::run);
        assertEquals(code, e.errorCode());
    }

    private static RepositoryEntity repository() {
        RepositoryEntity r = new RepositoryEntity();
        r.setId(REPO_ID);
        r.setFullName("fixture/mall-pay");
        return r;
    }

    private static BusinessModule module(Long id, String name, String actor) {
        BusinessModule m = new BusinessModule();
        m.setId(id);
        m.setRepositoryId(REPO_ID);
        m.setName(name);
        m.setCreatedBy(actor);
        m.setUpdatedBy(actor);
        m.setLockVersion(3);
        return m;
    }

    private static BusinessAsset asset(Long id, Long moduleId, String type, String name, String identifier) {
        BusinessAsset a = new BusinessAsset();
        a.setId(id);
        a.setModuleId(moduleId);
        a.setAssetType(type);
        a.setName(name);
        a.setIdentifier(identifier);
        return a;
    }

    private static BusinessCodeRef ref(Long id, Long moduleId, String status) {
        BusinessCodeRef r = new BusinessCodeRef();
        r.setId(id);
        r.setModuleId(moduleId);
        r.setFilePath("src/main/java/com/mall/pay/service/PayCallbackService.java");
        r.setQualifiedName("com.mall.pay.service.PayCallbackService.handle");
        r.setRefKey("key-" + id);
        r.setValidationStatus(status);
        return r;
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
