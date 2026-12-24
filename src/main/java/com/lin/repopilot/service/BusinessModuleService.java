package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.BusinessAssetMapper;
import com.lin.repopilot.mapper.BusinessCodeRefMapper;
import com.lin.repopilot.mapper.BusinessModuleMapper;
import com.lin.repopilot.mapper.RepositoryMapper;
import com.lin.repopilot.mapper.TicketBusinessModuleMapper;
import com.lin.repopilot.model.dto.BusinessAssetRequest;
import com.lin.repopilot.model.dto.BusinessAssetView;
import com.lin.repopilot.model.dto.BusinessCodeRefRequest;
import com.lin.repopilot.model.dto.BusinessCodeRefView;
import com.lin.repopilot.model.dto.BusinessModuleCreateRequest;
import com.lin.repopilot.model.dto.BusinessModuleDetailView;
import com.lin.repopilot.model.dto.BusinessModuleSummaryView;
import com.lin.repopilot.model.dto.BusinessModuleUpdateRequest;
import com.lin.repopilot.model.dto.LinkedTicketView;
import com.lin.repopilot.model.dto.PageView;
import com.lin.repopilot.model.dto.TicketBusinessModuleView;
import com.lin.repopilot.model.entity.BusinessAsset;
import com.lin.repopilot.model.entity.BusinessCodeRef;
import com.lin.repopilot.model.entity.BusinessModule;
import com.lin.repopilot.model.entity.RepositoryEntity;
import com.lin.repopilot.model.entity.TicketBusinessModule;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Business module CRUD, assets, code references (validated against latest snapshot + SUCCESS
 * index) and ticket-link read helpers. Business context is display-only: it is never injected
 * into investigation prompts and never used as evidence.
 */
@Service
public class BusinessModuleService {

    private static final int LIST_MAX_PAGE_SIZE = 100;
    private static final int KEYWORD_MAX = 100;

    private final BusinessModuleMapper moduleMapper;
    private final BusinessAssetMapper assetMapper;
    private final BusinessCodeRefMapper codeRefMapper;
    private final TicketBusinessModuleMapper ticketLinkMapper;
    private final RepositoryMapper repositoryMapper;
    private final BusinessContextSupport support;
    private final RepositoryMutationLock repoLock;
    private final TicketMutationLock ticketLock;
    private final TransactionTemplate transactionTemplate;

    public BusinessModuleService(BusinessModuleMapper moduleMapper, BusinessAssetMapper assetMapper,
                                 BusinessCodeRefMapper codeRefMapper, TicketBusinessModuleMapper ticketLinkMapper,
                                 RepositoryMapper repositoryMapper, BusinessContextSupport support,
                                 RepositoryMutationLock repoLock, TicketMutationLock ticketLock,
                                 PlatformTransactionManager transactionManager) {
        this.moduleMapper = moduleMapper;
        this.assetMapper = assetMapper;
        this.codeRefMapper = codeRefMapper;
        this.ticketLinkMapper = ticketLinkMapper;
        this.repositoryMapper = repositoryMapper;
        this.support = support;
        this.repoLock = repoLock;
        this.ticketLock = ticketLock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public BusinessModuleDetailView createModule(Long repositoryId, BusinessModuleCreateRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String operator = support.requireActor(request.operator(), "操作者 operator");
        String name = support.requireLine(request.name(), "模块名称 name", BusinessContextSupport.MODULE_NAME_MAX);
        String summary = support.optionalLine(request.summary(), "模块摘要 summary",
                BusinessContextSupport.MODULE_SUMMARY_MAX);
        String description = support.optionalMulti(request.description(), "模块描述 description",
                BusinessContextSupport.MODULE_DESCRIPTION_MAX);
        String owner = support.optionalLine(request.owner(), "负责人 owner", BusinessContextSupport.ACTOR_MAX);
        Long id;
        synchronized (repoLock) {
            try {
                id = transactionTemplate.execute(status -> {
                    requireRepository(repositoryId);
                    if (moduleMapper.findByRepositoryIdAndName(repositoryId, name) != null) {
                        throw new BizException(ErrorCode.MODULE_EXISTS, "同一仓库已存在同名业务模块：" + name);
                    }
                    BusinessModule module = new BusinessModule();
                    module.setRepositoryId(repositoryId);
                    module.setName(name);
                    module.setSummary(summary);
                    module.setDescription(description);
                    module.setOwner(owner);
                    module.setCreatedBy(operator);
                    module.setUpdatedBy(operator);
                    module.setLockVersion(0);
                    moduleMapper.insert(module);
                    return module.getId();
                });
            } catch (DuplicateKeyException e) {
                throw new BizException(ErrorCode.MODULE_EXISTS, "同一仓库已存在同名业务模块：" + name);
            }
        }
        return getModule(id);
    }

    public BusinessModuleDetailView updateModule(Long id, BusinessModuleUpdateRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String operator = support.requireActor(request.operator(), "操作者 operator");
        if (request.lockVersion() != null && request.lockVersion() < 0) {
            throw invalid("参数 lockVersion 不能为负数");
        }
        String name = support.requireLine(request.name(), "模块名称 name", BusinessContextSupport.MODULE_NAME_MAX);
        String summary = support.optionalLine(request.summary(), "模块摘要 summary",
                BusinessContextSupport.MODULE_SUMMARY_MAX);
        String description = support.optionalMulti(request.description(), "模块描述 description",
                BusinessContextSupport.MODULE_DESCRIPTION_MAX);
        String owner = support.optionalLine(request.owner(), "负责人 owner", BusinessContextSupport.ACTOR_MAX);
        synchronized (repoLock) {
            try {
                transactionTemplate.executeWithoutResult(status -> {
                    BusinessModule existing = requireModule(id);
                    BusinessModule sameName = moduleMapper.findByRepositoryIdAndName(existing.getRepositoryId(), name);
                    if (sameName != null && !sameName.getId().equals(id)) {
                        throw new BizException(ErrorCode.MODULE_EXISTS, "同一仓库已存在同名业务模块：" + name);
                    }
                    int currentVersion = existing.getLockVersion() == null ? 0 : existing.getLockVersion();
                    int expectedVersion = request.lockVersion() == null ? currentVersion : request.lockVersion();
                    BusinessModule patch = new BusinessModule();
                    patch.setId(id);
                    patch.setName(name);
                    patch.setSummary(summary);
                    patch.setDescription(description);
                    patch.setOwner(owner);
                    patch.setUpdatedBy(operator);
                    int rows = moduleMapper.update(patch, expectedVersion);
                    if (rows != 1) {
                        BusinessModule now = moduleMapper.findById(id);
                        if (now == null) {
                            throw new BizException(ErrorCode.MODULE_NOT_FOUND, "业务模块不存在");
                        }
                        throw new BizException(ErrorCode.MODULE_CONFLICT,
                                "业务模块已被其他操作修改（当前 lockVersion=" + now.getLockVersion() + "），请刷新后重试");
                    }
                });
            } catch (DuplicateKeyException e) {
                throw new BizException(ErrorCode.MODULE_EXISTS, "同一仓库已存在同名业务模块：" + name);
            }
        }
        return getModule(id);
    }

    public void deleteModule(Long id, String rawOperator) {
        String operator = support.requireActor(rawOperator, "操作者 operator");
        synchronized (ticketLock) {
            synchronized (repoLock) {
                transactionTemplate.executeWithoutResult(status -> {
                    requireModule(id);
                    int activeLinked = ticketLinkMapper.countActiveByModuleId(id);
                    if (activeLinked > 0) {
                        throw new BizException(ErrorCode.MODULE_IN_USE,
                                "业务模块已被 " + activeLinked + " 个未删除工单关联，拒绝删除，请先解除关联");
                    }
                    // Links belonging only to soft-deleted tickets are historical rows; clear them so the
                    // ON DELETE RESTRICT FK does not permanently block module deletion.
                    ticketLinkMapper.deleteByModuleId(id);
                    moduleMapper.deleteById(id);
                });
            }
        }
    }

    public PageView<BusinessModuleSummaryView> listModules(Long repositoryId, String rawKeyword, int page, int size) {
        if (page < 1) {
            throw invalid("参数 page 必须 >= 1");
        }
        if (size < 1 || size > LIST_MAX_PAGE_SIZE) {
            throw invalid("参数 size 必须在 1-" + LIST_MAX_PAGE_SIZE + " 之间");
        }
        RepositoryEntity repository = requireRepository(repositoryId);
        String keyword = rawKeyword == null || rawKeyword.isBlank() ? null
                : support.optionalLine(rawKeyword, "关键词 keyword", KEYWORD_MAX);
        String keywordLower = keyword == null ? null : keyword.toLowerCase(Locale.ROOT);
        long total = moduleMapper.countPage(repositoryId, keywordLower);
        long offset = (long) (page - 1) * size;
        List<BusinessModuleSummaryView> items = total == 0 ? List.of()
                : moduleMapper.findPage(repositoryId, keywordLower, offset, size).stream()
                .map(m -> toSummary(m, repository.getFullName())).toList();
        return PageView.of(items, total, page, size);
    }

    public BusinessModuleDetailView getModule(Long id) {
        BusinessModule module = requireModule(id);
        return buildDetail(module);
    }

    public BusinessAssetView addAsset(Long moduleId, BusinessAssetRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String operator = support.requireActor(request.operator(), "操作者 operator");
        BusinessContextSupport.ValidatedAsset validated = support.validateAsset(request.assetType(), request.name(),
                request.identifier(), request.detail(), request.url());
        Long id;
        synchronized (repoLock) {
            try {
                id = transactionTemplate.execute(status -> {
                    requireModule(moduleId);
                    if (assetMapper.findByNaturalKey(moduleId, validated.assetType(), validated.name()) != null) {
                        throw new BizException(ErrorCode.ASSET_EXISTS, "同一模块下已存在相同类型与名称的资产");
                    }
                    BusinessAsset asset = new BusinessAsset();
                    asset.setModuleId(moduleId);
                    applyAsset(asset, validated, operator);
                    asset.setCreatedBy(operator);
                    assetMapper.insert(asset);
                    return asset.getId();
                });
            } catch (DuplicateKeyException e) {
                throw new BizException(ErrorCode.ASSET_EXISTS, "同一模块下已存在相同类型与名称的资产");
            }
        }
        return toAssetView(requireAsset(moduleId, id));
    }

    public BusinessAssetView updateAsset(Long moduleId, Long assetId, BusinessAssetRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String operator = support.requireActor(request.operator(), "操作者 operator");
        BusinessContextSupport.ValidatedAsset validated = support.validateAsset(request.assetType(), request.name(),
                request.identifier(), request.detail(), request.url());
        synchronized (repoLock) {
            try {
                transactionTemplate.executeWithoutResult(status -> {
                    requireModule(moduleId);
                    BusinessAsset existing = requireAsset(moduleId, assetId);
                    BusinessAsset same = assetMapper.findByNaturalKey(moduleId, validated.assetType(), validated.name());
                    if (same != null && !same.getId().equals(assetId)) {
                        throw new BizException(ErrorCode.ASSET_EXISTS, "同一模块下已存在相同类型与名称的资产");
                    }
                    BusinessAsset patch = new BusinessAsset();
                    patch.setId(assetId);
                    patch.setModuleId(existing.getModuleId());
                    applyAsset(patch, validated, operator);
                    int rows = assetMapper.update(patch);
                    if (rows != 1) {
                        throw new BizException(ErrorCode.ASSET_NOT_FOUND, "业务资产不存在");
                    }
                });
            } catch (DuplicateKeyException e) {
                throw new BizException(ErrorCode.ASSET_EXISTS, "同一模块下已存在相同类型与名称的资产");
            }
        }
        return toAssetView(requireAsset(moduleId, assetId));
    }

    public void deleteAsset(Long moduleId, Long assetId, String rawOperator) {
        support.requireActor(rawOperator, "操作者 operator");
        synchronized (repoLock) {
            transactionTemplate.executeWithoutResult(status -> {
                requireModule(moduleId);
                requireAsset(moduleId, assetId);
                int rows = assetMapper.deleteByIdAndModuleId(assetId, moduleId);
                if (rows != 1) {
                    throw new BizException(ErrorCode.ASSET_NOT_FOUND, "业务资产不存在");
                }
            });
        }
    }

    public BusinessCodeRefView addCodeRef(Long moduleId, BusinessCodeRefRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String operator = support.requireActor(request.operator(), "操作者 operator");
        BusinessContextSupport.ValidatedCodeRef validated = support.validateCodeRef(request.filePath(),
                request.qualifiedName());
        Long id;
        synchronized (repoLock) {
            try {
                id = transactionTemplate.execute(status -> {
                    BusinessModule module = requireModule(moduleId);
                    if (codeRefMapper.findByModuleIdAndRefKey(moduleId, validated.refKey()) != null) {
                        throw new BizException(ErrorCode.CODE_REF_EXISTS, "该代码关联已存在（文件路径 + 全限定名重复）");
                    }
                    BusinessCodeRef ref = new BusinessCodeRef();
                    ref.setModuleId(moduleId);
                    ref.setFilePath(validated.filePath());
                    ref.setQualifiedName(validated.qualifiedName());
                    ref.setRefKey(validated.refKey());
                    applyValidation(ref, module.getRepositoryId(), validated);
                    ref.setCreatedBy(operator);
                    ref.setUpdatedBy(operator);
                    codeRefMapper.insert(ref);
                    return ref.getId();
                });
            } catch (DuplicateKeyException e) {
                throw new BizException(ErrorCode.CODE_REF_EXISTS, "该代码关联已存在（文件路径 + 全限定名重复）");
            }
        }
        return toCodeRefView(requireCodeRef(moduleId, id), null);
    }

    public BusinessCodeRefView updateCodeRef(Long moduleId, Long refId, BusinessCodeRefRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String operator = support.requireActor(request.operator(), "操作者 operator");
        BusinessContextSupport.ValidatedCodeRef validated = support.validateCodeRef(request.filePath(),
                request.qualifiedName());
        synchronized (repoLock) {
            try {
                transactionTemplate.executeWithoutResult(status -> {
                    BusinessModule module = requireModule(moduleId);
                    BusinessCodeRef existing = requireCodeRef(moduleId, refId);
                    BusinessCodeRef same = codeRefMapper.findByModuleIdAndRefKey(moduleId, validated.refKey());
                    if (same != null && !same.getId().equals(refId)) {
                        throw new BizException(ErrorCode.CODE_REF_EXISTS, "该代码关联已存在（文件路径 + 全限定名重复）");
                    }
                    BusinessCodeRef patch = new BusinessCodeRef();
                    patch.setId(existing.getId());
                    patch.setModuleId(moduleId);
                    patch.setFilePath(validated.filePath());
                    patch.setQualifiedName(validated.qualifiedName());
                    patch.setRefKey(validated.refKey());
                    applyValidation(patch, module.getRepositoryId(), validated);
                    patch.setUpdatedBy(operator);
                    int rows = codeRefMapper.update(patch);
                    if (rows != 1) {
                        throw new BizException(ErrorCode.CODE_REF_NOT_FOUND, "代码关联不存在");
                    }
                });
            } catch (DuplicateKeyException e) {
                throw new BizException(ErrorCode.CODE_REF_EXISTS, "该代码关联已存在（文件路径 + 全限定名重复）");
            }
        }
        return toCodeRefView(requireCodeRef(moduleId, refId), null);
    }

    public void deleteCodeRef(Long moduleId, Long refId, String rawOperator) {
        support.requireActor(rawOperator, "操作者 operator");
        synchronized (repoLock) {
            transactionTemplate.executeWithoutResult(status -> {
                requireModule(moduleId);
                requireCodeRef(moduleId, refId);
                int rows = codeRefMapper.deleteByIdAndModuleId(refId, moduleId);
                if (rows != 1) {
                    throw new BizException(ErrorCode.CODE_REF_NOT_FOUND, "代码关联不存在");
                }
            });
        }
    }

    public BusinessModuleDetailView revalidateModule(Long id) {
        synchronized (repoLock) {
            transactionTemplate.executeWithoutResult(status -> {
                BusinessModule module = requireModule(id);
                List<BusinessCodeRef> refs = codeRefMapper.findByModuleId(id);
                LocalDateTime now = LocalDateTime.now();
                for (BusinessCodeRef ref : refs) {
                    BusinessContextSupport.RefCheck check = support.validate(module.getRepositoryId(),
                            ref.getFilePath(), ref.getQualifiedName());
                    codeRefMapper.updateValidation(ref.getId(), id, check.status(), check.snapshotId(),
                            check.indexJobId(), now);
                }
            });
        }
        return getModule(id);
    }

    public List<TicketBusinessModuleView> listModulesForTicket(Long ticketId) {
        List<TicketBusinessModule> links = ticketLinkMapper.findByTicketId(ticketId);
        return links.stream().map(link -> {
            BusinessModule module = moduleMapper.findById(link.getModuleId());
            if (module == null) {
                return null;
            }
            List<BusinessCodeRef> refs = codeRefMapper.findByModuleId(module.getId());
            long[] counts = statusCounts(refs);
            return new TicketBusinessModuleView(
                    module.getId(), module.getName(), module.getSummary(), module.getOwner(),
                    module.getRepositoryId(), assetMapper.countByModuleId(module.getId()), refs.size(),
                    counts[0], counts[1], counts[2], counts[3],
                    link.getCreatedBy(), link.getCreatedAt());
        }).filter(Objects::nonNull).toList();
    }

    public List<LinkedTicketView> listLinkedTickets(Long moduleId) {
        requireModule(moduleId);
        return ticketLinkMapper.findLinkedTicketsByModuleId(moduleId);
    }

    public boolean hasLinkedModules(Long ticketId) {
        return ticketLinkMapper.countByTicketId(ticketId) > 0;
    }

    public BusinessCodeRefView toCodeRefView(BusinessCodeRef ref, BusinessContextSupport.Baseline baseline) {
        BusinessContextSupport.Baseline current = baseline;
        if (current == null) {
            current = support.baseline(requireModule(ref.getModuleId()).getRepositoryId());
        }
        boolean stale = !Objects.equals(ref.getValidatedSnapshotId(), current.snapshotId())
                || !Objects.equals(ref.getValidatedIndexJobId(), current.indexJobId());
        return new BusinessCodeRefView(ref.getId(), ref.getModuleId(), ref.getFilePath(), ref.getQualifiedName(),
                ref.getValidationStatus(), ref.getValidatedSnapshotId(), ref.getValidatedIndexJobId(),
                ref.getValidatedAt(), stale, ref.getCreatedBy(), ref.getUpdatedBy(),
                ref.getCreatedAt(), ref.getUpdatedAt());
    }

    private BusinessModuleDetailView buildDetail(BusinessModule module) {
        RepositoryEntity repository = repositoryMapper.findById(module.getRepositoryId());
        BusinessContextSupport.Baseline baseline = support.baseline(module.getRepositoryId());
        List<BusinessAsset> assets = assetMapper.findByModuleId(module.getId());
        List<BusinessCodeRef> refs = codeRefMapper.findByModuleId(module.getId());
        List<BusinessCodeRefView> refViews = refs.stream().map(r -> toCodeRefView(r, baseline)).toList();
        List<LinkedTicketView> linkedTickets = ticketLinkMapper.findLinkedTicketsByModuleId(module.getId());
        long[] counts = statusCounts(refs);
        return new BusinessModuleDetailView(
                module.getId(), module.getRepositoryId(), repository == null ? null : repository.getFullName(),
                module.getName(), module.getSummary(), module.getDescription(), module.getOwner(),
                module.getLockVersion(), baseline.snapshotId(), baseline.snapshotCommitSha(),
                baseline.indexJobId(), assets.size(), refs.size(), counts[0], counts[1], counts[2], counts[3],
                linkedTickets.size(), assets.stream().map(BusinessModuleService::toAssetView).toList(),
                refViews, linkedTickets, module.getCreatedAt(), module.getUpdatedAt());
    }

    private BusinessModuleSummaryView toSummary(BusinessModule module, String repositoryFullName) {
        List<BusinessCodeRef> refs = codeRefMapper.findByModuleId(module.getId());
        long[] counts = statusCounts(refs);
        return new BusinessModuleSummaryView(
                module.getId(), module.getRepositoryId(), repositoryFullName, module.getName(),
                module.getSummary(), module.getOwner(), module.getLockVersion(),
                assetMapper.countByModuleId(module.getId()), refs.size(),
                counts[0], counts[1], counts[2], counts[3],
                ticketLinkMapper.countByModuleId(module.getId()), module.getCreatedAt(), module.getUpdatedAt());
    }

    private static long[] statusCounts(List<BusinessCodeRef> refs) {
        long found = 0;
        long notFound = 0;
        long noIndex = 0;
        long noSnapshot = 0;
        for (BusinessCodeRef ref : refs) {
            String status = ref.getValidationStatus();
            if (BusinessContextSupport.FOUND.equals(status)) {
                found++;
            } else if (BusinessContextSupport.NOT_FOUND.equals(status)) {
                notFound++;
            } else if (BusinessContextSupport.NO_INDEX.equals(status)) {
                noIndex++;
            } else if (BusinessContextSupport.NO_SNAPSHOT.equals(status)) {
                noSnapshot++;
            }
        }
        return new long[] {found, notFound, noIndex, noSnapshot};
    }

    private void applyValidation(BusinessCodeRef ref, Long repositoryId,
                                 BusinessContextSupport.ValidatedCodeRef validated) {
        BusinessContextSupport.RefCheck check = support.validate(repositoryId, validated.filePath(),
                validated.qualifiedName());
        ref.setValidationStatus(check.status());
        ref.setValidatedSnapshotId(check.snapshotId());
        ref.setValidatedIndexJobId(check.indexJobId());
        ref.setValidatedAt(LocalDateTime.now());
    }

    private static void applyAsset(BusinessAsset asset, BusinessContextSupport.ValidatedAsset validated,
                                   String operator) {
        asset.setAssetType(validated.assetType());
        asset.setName(validated.name());
        asset.setIdentifier(validated.identifier());
        asset.setDetail(validated.detail());
        asset.setUrl(validated.url());
        asset.setUpdatedBy(operator);
    }

    private static BusinessAssetView toAssetView(BusinessAsset asset) {
        return new BusinessAssetView(asset.getId(), asset.getModuleId(), asset.getAssetType(), asset.getName(),
                asset.getIdentifier(), asset.getDetail(), asset.getUrl(), asset.getCreatedBy(), asset.getUpdatedBy(),
                asset.getCreatedAt(), asset.getUpdatedAt());
    }

    private RepositoryEntity requireRepository(Long repositoryId) {
        if (repositoryId == null) {
            throw invalid("仓库 ID 不能为空");
        }
        RepositoryEntity repository = repositoryMapper.findById(repositoryId);
        if (repository == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "仓库不存在");
        }
        return repository;
    }

    private BusinessModule requireModule(Long id) {
        BusinessModule module = id == null ? null : moduleMapper.findById(id);
        if (module == null) {
            throw new BizException(ErrorCode.MODULE_NOT_FOUND, "业务模块不存在");
        }
        return module;
    }

    private BusinessAsset requireAsset(Long moduleId, Long assetId) {
        BusinessAsset asset = assetId == null ? null : assetMapper.findByIdAndModuleId(assetId, moduleId);
        if (asset == null) {
            throw new BizException(ErrorCode.ASSET_NOT_FOUND, "业务资产不存在");
        }
        return asset;
    }

    private BusinessCodeRef requireCodeRef(Long moduleId, Long refId) {
        BusinessCodeRef ref = refId == null ? null : codeRefMapper.findByIdAndModuleId(refId, moduleId);
        if (ref == null) {
            throw new BizException(ErrorCode.CODE_REF_NOT_FOUND, "代码关联不存在");
        }
        return ref;
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_PARAMETER, message);
    }
}
