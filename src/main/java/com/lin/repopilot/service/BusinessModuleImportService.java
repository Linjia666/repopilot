package com.lin.repopilot.service;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.BusinessAssetMapper;
import com.lin.repopilot.mapper.BusinessCodeRefMapper;
import com.lin.repopilot.mapper.BusinessModuleMapper;
import com.lin.repopilot.mapper.RepositoryMapper;
import com.lin.repopilot.model.dto.BusinessModuleImportReportView;
import com.lin.repopilot.model.dto.BusinessModuleImportRequest;
import com.lin.repopilot.model.dto.ImportAssetItem;
import com.lin.repopilot.model.dto.ImportCodeRefItem;
import com.lin.repopilot.model.dto.ImportCounts;
import com.lin.repopilot.model.dto.ImportItemResultView;
import com.lin.repopilot.model.dto.ImportModuleItem;
import com.lin.repopilot.model.entity.BusinessAsset;
import com.lin.repopilot.model.entity.BusinessCodeRef;
import com.lin.repopilot.model.entity.BusinessModule;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Structured, per-module transactional import for business context. Existing modules are merged
 * (upsert by module name; unlisted assets/code refs are never deleted). Each module item reports
 * CREATED/UPDATED/UNCHANGED/FAILED independently and failed items write nothing.
 */
@Service
public class BusinessModuleImportService {

    private static final int MAX_MODULES = 50;
    private static final int MAX_ASSETS = 50;
    private static final int MAX_CODE_REFS = 100;

    private final BusinessModuleMapper moduleMapper;
    private final BusinessAssetMapper assetMapper;
    private final BusinessCodeRefMapper codeRefMapper;
    private final RepositoryMapper repositoryMapper;
    private final BusinessContextSupport support;
    private final RepositoryMutationLock repoLock;
    private final TransactionTemplate transactionTemplate;

    public BusinessModuleImportService(BusinessModuleMapper moduleMapper, BusinessAssetMapper assetMapper,
                                       BusinessCodeRefMapper codeRefMapper, RepositoryMapper repositoryMapper,
                                       BusinessContextSupport support, RepositoryMutationLock repoLock,
                                       PlatformTransactionManager transactionManager) {
        this.moduleMapper = moduleMapper;
        this.assetMapper = assetMapper;
        this.codeRefMapper = codeRefMapper;
        this.repositoryMapper = repositoryMapper;
        this.support = support;
        this.repoLock = repoLock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public BusinessModuleImportReportView importModules(Long repositoryId, BusinessModuleImportRequest request) {
        if (request == null) {
            throw invalid("请求体不能为空");
        }
        String operator = support.requireActor(request.operator(), "操作者 operator");
        if (repositoryId == null || repositoryMapper.findById(repositoryId) == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "仓库不存在");
        }
        if (request.modules() == null || request.modules().isEmpty()) {
            throw invalid("modules 不能为空");
        }
        if (request.modules().size() > MAX_MODULES) {
            throw invalid("modules 数量不能超过 " + MAX_MODULES);
        }

        List<ImportItemResultView> results = new ArrayList<>();
        Set<String> seenNames = new HashSet<>();
        int created = 0;
        int updated = 0;
        int unchanged = 0;
        int failed = 0;

        for (int i = 0; i < request.modules().size(); i++) {
            ImportModuleItem item = request.modules().get(i);
            ItemPlan plan = validateItem(item);
            if (plan.name() != null && !seenNames.add(plan.name().toLowerCase(Locale.ROOT))) {
                plan.errors().add("同一导入载荷中模块名重复：" + plan.name());
            }
            ImportItemResultView result;
            if (!plan.errors().isEmpty()) {
                result = failedResult(i, plan.name(), plan.errors());
            } else {
                try {
                    ItemOutcome outcome = runItem(repositoryId, operator, plan);
                    result = new ImportItemResultView(i, plan.name(), outcome.status(), outcome.moduleId(),
                            outcome.assets(), outcome.codeRefs(), List.of());
                    if ("CREATED".equals(outcome.status())) {
                        created++;
                    } else if ("UPDATED".equals(outcome.status())) {
                        updated++;
                    } else {
                        unchanged++;
                    }
                } catch (BizException e) {
                    result = failedResult(i, plan.name(), List.of(e.getMessage()));
                } catch (DuplicateKeyException e) {
                    result = failedResult(i, plan.name(), List.of("数据唯一键冲突，条目已回滚未写入"));
                }
            }
            if ("FAILED".equals(result.status())) {
                failed++;
            }
            results.add(result);
        }
        return new BusinessModuleImportReportView(repositoryId, request.modules().size(), created, updated,
                unchanged, failed, results);
    }

    private ItemOutcome runItem(Long repositoryId, String operator, ItemPlan plan) {
        synchronized (repoLock) {
            return transactionTemplate.execute(status -> {
                if (repositoryMapper.findById(repositoryId) == null) {
                    throw new BizException(ErrorCode.NOT_FOUND, "仓库不存在或已被删除");
                }
                BusinessModule module = moduleMapper.findByRepositoryIdAndName(repositoryId, plan.name());
                boolean moduleCreated = false;
                boolean changed = false;
                if (module == null) {
                    module = new BusinessModule();
                    module.setRepositoryId(repositoryId);
                    module.setName(plan.name());
                    module.setSummary(plan.summary());
                    module.setDescription(plan.description());
                    module.setOwner(plan.owner());
                    module.setCreatedBy(operator);
                    module.setUpdatedBy(operator);
                    module.setLockVersion(0);
                    moduleMapper.insert(module);
                    moduleCreated = true;
                    changed = true;
                } else {
                    boolean fieldDiff = !Objects.equals(module.getSummary(), plan.summary())
                            || !Objects.equals(module.getDescription(), plan.description())
                            || !Objects.equals(module.getOwner(), plan.owner());
                    if (fieldDiff) {
                        BusinessModule patch = new BusinessModule();
                        patch.setId(module.getId());
                        patch.setName(plan.name());
                        patch.setSummary(plan.summary());
                        patch.setDescription(plan.description());
                        patch.setOwner(plan.owner());
                        patch.setUpdatedBy(operator);
                        int currentVersion = module.getLockVersion() == null ? 0 : module.getLockVersion();
                        int rows = moduleMapper.update(patch, currentVersion);
                        if (rows != 1) {
                            throw new BizException(ErrorCode.MODULE_CONFLICT,
                                    "业务模块在导入期间被其他操作修改，条目未写入");
                        }
                        changed = true;
                    }
                }
                Long moduleId = module.getId();

                int assetCreated = 0;
                int assetUpdated = 0;
                int assetUnchanged = 0;
                for (BusinessContextSupport.ValidatedAsset validated : plan.assets()) {
                    BusinessAsset existing = assetMapper.findByNaturalKey(moduleId, validated.assetType(),
                            validated.name());
                    if (existing == null) {
                        BusinessAsset asset = new BusinessAsset();
                        asset.setModuleId(moduleId);
                        asset.setAssetType(validated.assetType());
                        asset.setName(validated.name());
                        asset.setIdentifier(validated.identifier());
                        asset.setDetail(validated.detail());
                        asset.setUrl(validated.url());
                        asset.setCreatedBy(operator);
                        asset.setUpdatedBy(operator);
                        assetMapper.insert(asset);
                        assetCreated++;
                        changed = true;
                    } else if (Objects.equals(existing.getIdentifier(), validated.identifier())
                            && Objects.equals(existing.getDetail(), validated.detail())
                            && Objects.equals(existing.getUrl(), validated.url())) {
                        assetUnchanged++;
                    } else {
                        BusinessAsset patch = new BusinessAsset();
                        patch.setId(existing.getId());
                        patch.setModuleId(moduleId);
                        patch.setAssetType(validated.assetType());
                        patch.setName(validated.name());
                        patch.setIdentifier(validated.identifier());
                        patch.setDetail(validated.detail());
                        patch.setUrl(validated.url());
                        patch.setUpdatedBy(operator);
                        assetMapper.update(patch);
                        assetUpdated++;
                        changed = true;
                    }
                }

                int refCreated = 0;
                int refUnchanged = 0;
                for (BusinessContextSupport.ValidatedCodeRef validated : plan.codeRefs()) {
                    BusinessCodeRef existing = codeRefMapper.findByModuleIdAndRefKey(moduleId, validated.refKey());
                    if (existing != null) {
                        refUnchanged++;
                        continue;
                    }
                    BusinessContextSupport.RefCheck check = support.validate(repositoryId, validated.filePath(),
                            validated.qualifiedName());
                    BusinessCodeRef ref = new BusinessCodeRef();
                    ref.setModuleId(moduleId);
                    ref.setFilePath(validated.filePath());
                    ref.setQualifiedName(validated.qualifiedName());
                    ref.setRefKey(validated.refKey());
                    ref.setValidationStatus(check.status());
                    ref.setValidatedSnapshotId(check.snapshotId());
                    ref.setValidatedIndexJobId(check.indexJobId());
                    ref.setValidatedAt(LocalDateTime.now());
                    ref.setCreatedBy(operator);
                    ref.setUpdatedBy(operator);
                    codeRefMapper.insert(ref);
                    refCreated++;
                    changed = true;
                }

                String outcomeStatus = moduleCreated ? "CREATED" : (changed ? "UPDATED" : "UNCHANGED");
                return new ItemOutcome(outcomeStatus, moduleId,
                        new ImportCounts(assetCreated, assetUpdated, assetUnchanged),
                        new ImportCounts(refCreated, 0, refUnchanged));
            });
        }
    }

    private ItemPlan validateItem(ImportModuleItem item) {
        List<String> errors = new ArrayList<>();
        if (item == null) {
            errors.add("模块项不能为空");
            return new ItemPlan(null, null, null, null, List.of(), List.of(), errors);
        }
        String name = validate(errors, () -> support.requireLine(item.name(), "模块名称 name",
                BusinessContextSupport.MODULE_NAME_MAX));
        String summary = validate(errors, () -> support.optionalLine(item.summary(), "模块摘要 summary",
                BusinessContextSupport.MODULE_SUMMARY_MAX));
        String description = validate(errors, () -> support.optionalMulti(item.description(), "模块描述 description",
                BusinessContextSupport.MODULE_DESCRIPTION_MAX));
        String owner = validate(errors, () -> support.optionalLine(item.owner(), "负责人 owner",
                BusinessContextSupport.ACTOR_MAX));

        List<BusinessContextSupport.ValidatedAsset> assets = new ArrayList<>();
        Set<String> assetKeys = new HashSet<>();
        if (item.assets() != null) {
            if (item.assets().size() > MAX_ASSETS) {
                errors.add("assets 数量不能超过 " + MAX_ASSETS);
            } else {
                for (int i = 0; i < item.assets().size(); i++) {
                    ImportAssetItem asset = item.assets().get(i);
                    if (asset == null) {
                        errors.add("assets[" + i + "] 不能为空");
                        continue;
                    }
                    BusinessContextSupport.ValidatedAsset validated = validate(errors,
                            () -> support.validateAsset(asset.assetType(), asset.name(), asset.identifier(),
                                    asset.detail(), asset.url()));
                    if (validated != null) {
                        String key = (validated.assetType() + "\n" + validated.name()).toLowerCase(Locale.ROOT);
                        if (!assetKeys.add(key)) {
                            errors.add("assets[" + i + "] 与同一模块中的资产重复：" + validated.name());
                        } else {
                            assets.add(validated);
                        }
                    }
                }
            }
        }

        List<BusinessContextSupport.ValidatedCodeRef> codeRefs = new ArrayList<>();
        Set<String> refKeys = new HashSet<>();
        if (item.codeRefs() != null) {
            if (item.codeRefs().size() > MAX_CODE_REFS) {
                errors.add("codeRefs 数量不能超过 " + MAX_CODE_REFS);
            } else {
                for (int i = 0; i < item.codeRefs().size(); i++) {
                    ImportCodeRefItem codeRef = item.codeRefs().get(i);
                    if (codeRef == null) {
                        errors.add("codeRefs[" + i + "] 不能为空");
                        continue;
                    }
                    BusinessContextSupport.ValidatedCodeRef validated = validate(errors,
                            () -> support.validateCodeRef(codeRef.filePath(), codeRef.qualifiedName()));
                    if (validated != null) {
                        if (!refKeys.add(validated.refKey())) {
                            errors.add("codeRefs[" + i + "] 与同一模块中的代码关联重复：" + validated.filePath());
                        } else {
                            codeRefs.add(validated);
                        }
                    }
                }
            }
        }
        return new ItemPlan(name, summary, description, owner, assets, codeRefs, errors);
    }

    private static <T> T validate(List<String> errors, Supplier<T> supplier) {
        try {
            return supplier.get();
        } catch (BizException e) {
            errors.add(e.getMessage());
            return null;
        }
    }

    private static ImportItemResultView failedResult(int index, String name, List<String> errors) {
        return new ImportItemResultView(index, name == null ? "" : name, "FAILED", null,
                ImportCounts.zero(), ImportCounts.zero(), List.copyOf(errors));
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_PARAMETER, message);
    }

    private record ItemPlan(String name, String summary, String description, String owner,
                            List<BusinessContextSupport.ValidatedAsset> assets,
                            List<BusinessContextSupport.ValidatedCodeRef> codeRefs,
                            List<String> errors) {
    }

    private record ItemOutcome(String status, Long moduleId, ImportCounts assets, ImportCounts codeRefs) {
    }
}
