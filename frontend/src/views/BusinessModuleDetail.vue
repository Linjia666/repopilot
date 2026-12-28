<template>
  <div>
    <div class="toolbar">
      <el-button @click="goBackToList">返回模块列表</el-button>
      <h2 class="page-title" style="margin: 0">
        {{ module ? `业务模块 · ${module.name}` : '业务模块详情' }}
      </h2>
      <el-tag v-if="module" type="info">lockVersion {{ module.lockVersion }}</el-tag>
      <el-button :loading="loading" @click="load()">刷新</el-button>
      <el-button v-if="module" type="primary" plain @click="openEdit">编辑</el-button>
      <el-button v-if="module" type="danger" plain @click="handleDeleteModule">删除</el-button>
    </div>

    <el-alert
      v-if="loadError"
      type="error"
      show-icon
      :closable="false"
      style="margin-bottom: 12px"
    >
      <template #title>
        <span>{{ loadError }}</span>
        <el-button size="small" type="danger" plain style="margin-left: 12px" @click="load()">重试</el-button>
      </template>
    </el-alert>

    <el-card shadow="never" style="margin-bottom: 16px">
      <div class="operator-row">
        <span class="operator-label">本地操作者</span>
        <el-input
          v-model="operator"
          placeholder="填写本地操作者标识（如 taylor）"
          style="width: 240px"
          clearable
        />
        <span class="hint-inline">仅作为审计/记录中的受信本地标识，非登录认证身份</span>
      </div>
    </el-card>

    <template v-if="module">
      <el-card shadow="never" style="margin-bottom: 16px">
        <template #header>
          <div class="card-head">
            <span class="section-title">基本信息</span>
            <span class="hint-inline">业务上下文仅作展示，不注入调查提示词、不作为证据</span>
          </div>
        </template>
        <el-descriptions :column="2" border>
          <el-descriptions-item label="模块 ID">{{ module.id }}</el-descriptions-item>
          <el-descriptions-item label="仓库">{{ module.repositoryFullName ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="名称">{{ module.name }}</el-descriptions-item>
          <el-descriptions-item label="负责人">{{ module.owner ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="摘要" :span="2">{{ module.summary ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="当前校验基准（最新快照）" :span="2">
            <template v-if="module.currentSnapshotId">
              #{{ module.currentSnapshotId }} ·
              <span class="mono">{{ module.currentSnapshotCommitSha ?? '-' }}</span>
            </template>
            <template v-else>仓库尚无快照</template>
          </el-descriptions-item>
          <el-descriptions-item label="当前可用索引" :span="2">
            <template v-if="module.currentIndexJobId">
              索引任务 #{{ module.currentIndexJobId }}（SUCCESS）
            </template>
            <template v-else-if="module.currentSnapshotId">最新快照尚无可用 SUCCESS 索引</template>
            <template v-else>-</template>
          </el-descriptions-item>
          <el-descriptions-item label="资产数">{{ module.assetCount }}</el-descriptions-item>
          <el-descriptions-item label="代码关联数">{{ module.codeRefCount }}</el-descriptions-item>
          <el-descriptions-item label="校验结果" :span="2">
            <span class="count-chip ok">FOUND {{ module.foundCount }}</span>
            <span class="count-chip bad">NOT_FOUND {{ module.notFoundCount }}</span>
            <span class="count-chip warn">NO_INDEX {{ module.noIndexCount }}</span>
            <span class="count-chip mute">NO_SNAPSHOT {{ module.noSnapshotCount }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="关联工单数">{{ module.linkedTicketCount }}</el-descriptions-item>
          <el-descriptions-item label="更新时间">{{ module.updatedAt }}</el-descriptions-item>
          <el-descriptions-item v-if="module.description" label="描述" :span="2">
            <pre class="text-block">{{ module.description }}</pre>
          </el-descriptions-item>
        </el-descriptions>
      </el-card>

      <el-alert
        v-if="hasStaleCodeRef"
        type="warning"
        show-icon
        :closable="false"
        style="margin-bottom: 12px"
        title="存在校验基准早于当前最新快照/索引的代码关联（stale），建议点击「重新校验」刷新全部校验状态。"
      />

      <el-card shadow="never" style="margin-bottom: 16px">
        <template #header>
          <div class="card-head">
            <span class="section-title">业务资产（{{ module.assets.length }}）</span>
            <el-button size="small" type="primary" plain @click="openAssetDialog()">新增资产</el-button>
          </div>
        </template>
        <el-table :data="module.assets" border empty-text="尚未登记业务资产">
          <el-table-column prop="id" label="ID" width="70" />
          <el-table-column label="类型" width="120">
            <template #default="{ row }">
              <el-tag :type="assetTypeTag(row.assetType)" size="small">{{ assetTypeLabel(row.assetType) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="name" label="名称" min-width="160" />
          <el-table-column label="标识" min-width="170">
            <template #default="{ row }">
              <span class="mono">{{ row.identifier ?? '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="说明" min-width="220">
            <template #default="{ row }">{{ row.detail ?? '-' }}</template>
          </el-table-column>
          <el-table-column label="链接" min-width="180">
            <template #default="{ row }">
              <el-link v-if="row.url" type="primary" :href="row.url" target="_blank" rel="noopener noreferrer">
                {{ row.url }}
              </el-link>
              <span v-else>-</span>
            </template>
          </el-table-column>
          <el-table-column label="更新人 / 时间" width="170">
            <template #default="{ row }">
              <div>{{ row.updatedBy }}</div>
              <div class="sub-line">{{ row.updatedAt }}</div>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="150" fixed="right">
            <template #default="{ row }">
              <el-button size="small" @click="openAssetDialog(row)">编辑</el-button>
              <el-button size="small" type="danger" plain @click="handleDeleteAsset(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-card>

      <el-card shadow="never" style="margin-bottom: 16px">
        <template #header>
          <div class="card-head">
            <span class="section-title">代码关联（{{ module.codeRefs.length }}）</span>
            <div>
              <el-button size="small" :loading="revalidating" @click="handleRevalidate">重新校验</el-button>
              <el-button size="small" type="primary" plain @click="openCodeRefDialog()">新增代码关联</el-button>
            </div>
          </div>
        </template>
        <el-table :data="module.codeRefs" border empty-text="尚未登记代码关联">
          <el-table-column prop="id" label="ID" width="70" />
          <el-table-column label="文件路径" min-width="260">
            <template #default="{ row }">
              <span class="mono path-text">{{ row.filePath }}</span>
            </template>
          </el-table-column>
          <el-table-column label="全限定名" min-width="270">
            <template #default="{ row }">
              <span class="mono path-text">{{ row.qualifiedName }}</span>
            </template>
          </el-table-column>
          <el-table-column label="校验状态" width="190">
            <template #default="{ row }">
              <el-tag :type="validationStatusTag(row.validationStatus)" size="small">
                {{ validationStatusLabel(row.validationStatus) }}
              </el-tag>
              <el-tag v-if="row.stale" type="warning" size="small" effect="plain" style="margin-left: 4px">
                stale
              </el-tag>
              <div class="sub-line mono">{{ row.validationStatus }}</div>
            </template>
          </el-table-column>
          <el-table-column label="校验依据（快照 / 索引 / 时间）" min-width="220">
            <template #default="{ row }">
              <div class="sub-line">
                快照 {{ row.validatedSnapshotId ?? '-' }} / 索引 {{ row.validatedIndexJobId ?? '-' }}
              </div>
              <div class="sub-line">{{ row.validatedAt ?? '-' }}</div>
            </template>
          </el-table-column>
          <el-table-column label="更新人" width="90">
            <template #default="{ row }">{{ row.updatedBy }}</template>
          </el-table-column>
          <el-table-column label="操作" width="150" fixed="right">
            <template #default="{ row }">
              <el-button size="small" @click="openCodeRefDialog(row)">编辑</el-button>
              <el-button size="small" type="danger" plain @click="handleDeleteCodeRef(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-card>

      <el-card shadow="never" style="margin-bottom: 16px">
        <template #header>
          <div class="card-head">
            <span class="section-title">关联工单（{{ module.linkedTickets.length }}）</span>
            <span class="hint-inline">在工单详情页关联/解除，不改工单状态机</span>
          </div>
        </template>
        <el-table :data="module.linkedTickets" border empty-text="尚未有关联工单">
          <el-table-column label="工单号" width="180">
            <template #default="{ row }">
              <el-link type="primary" @click="router.push(`/tickets/${row.ticketId}`)">{{ row.ticketNo }}</el-link>
            </template>
          </el-table-column>
          <el-table-column prop="title" label="标题" min-width="220" />
          <el-table-column label="状态" width="140">
            <template #default="{ row }">
              <el-tag :type="ticketStatusType(row.status)" size="small">{{ row.status }}</el-tag>
              <el-tag v-if="row.deletedAt" type="danger" size="small" effect="plain" style="margin-left: 4px">
                已逻辑删除
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="priority" label="优先级" width="80" />
          <el-table-column prop="linkedBy" label="关联人" width="100" />
          <el-table-column prop="linkedAt" label="关联时间" width="180" />
        </el-table>
      </el-card>
    </template>

    <el-dialog v-model="editVisible" title="编辑业务模块" width="620px" :close-on-click-modal="false">
      <el-form label-width="88px">
        <el-form-item label="名称" required>
          <el-input v-model="editForm.name" maxlength="100" show-word-limit />
        </el-form-item>
        <el-form-item label="摘要">
          <el-input v-model="editForm.summary" maxlength="500" show-word-limit />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="editForm.description" type="textarea" :rows="4" maxlength="5000" show-word-limit />
        </el-form-item>
        <el-form-item label="负责人">
          <el-input v-model="editForm.owner" maxlength="64" />
        </el-form-item>
      </el-form>
      <div class="hint-inline">提交时携带打开表单时的 lockVersion，若期间被他人修改会返回 409 MODULE_CONFLICT。</div>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="actionBusy" @click="submitEdit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="assetVisible"
      :title="editingAssetId == null ? '新增业务资产' : `编辑业务资产 #${editingAssetId}`"
      width="600px"
      :close-on-click-modal="false"
    >
      <el-form label-width="88px">
        <el-form-item label="类型" required>
          <el-select v-model="assetForm.assetType" style="width: 100%" @change="handleAssetTypeChange">
            <el-option v-for="t in assetTypeOptions" :key="t.value" :label="t.label" :value="t.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input v-model="assetForm.name" maxlength="200" show-word-limit />
        </el-form-item>
        <el-form-item label="标识">
          <el-input v-model="assetForm.identifier" maxlength="500" placeholder="如 POST /api/pay/notify 或 pay_order" />
        </el-form-item>
        <el-form-item label="说明">
          <el-input v-model="assetForm.detail" type="textarea" :rows="3" maxlength="2000" show-word-limit />
        </el-form-item>
        <el-form-item v-if="assetForm.assetType === 'DOC_LINK'" label="链接" required>
          <el-input v-model="assetForm.url" maxlength="1000" placeholder="https://example.com/docs/..." />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="assetVisible = false">取消</el-button>
        <el-button type="primary" :loading="actionBusy" @click="submitAsset">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="codeRefVisible"
      :title="editingRefId == null ? '新增代码关联' : `编辑代码关联 #${editingRefId}`"
      width="680px"
      :close-on-click-modal="false"
    >
      <el-alert
        type="info"
        :closable="false"
        show-icon
        style="margin-bottom: 12px"
        title="仅保存文件路径 + 全限定名（不存 code_symbol.id）；保存时按仓库最新快照的最新 SUCCESS 索引校验并标记 FOUND / NOT_FOUND / NO_INDEX / NO_SNAPSHOT。"
      />
      <el-form label-width="96px">
        <el-form-item label="文件路径" required>
          <el-input
            v-model="codeRefForm.filePath"
            maxlength="500"
            placeholder="如 src/main/java/com/mall/pay/service/PayCallbackService.java"
          />
        </el-form-item>
        <el-form-item label="全限定名" required>
          <el-input
            v-model="codeRefForm.qualifiedName"
            maxlength="300"
            placeholder="如 com.mall.pay.service.PayCallbackService.handle"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="codeRefVisible = false">取消</el-button>
        <el-button type="primary" :loading="actionBusy" @click="submitCodeRef">保存并校验</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  addBusinessAsset,
  addBusinessCodeRef,
  deleteBusinessAsset,
  deleteBusinessCodeRef,
  deleteBusinessModule,
  getBusinessModule,
  revalidateBusinessModule,
  updateBusinessAsset,
  updateBusinessCodeRef,
  updateBusinessModule
} from '../api/businessModules'
import type {
  BusinessAssetType,
  BusinessAssetView,
  BusinessCodeRefView,
  BusinessModuleDetailView
} from '../api/types'
import { errorText } from '../utils/format'
import {
  assetTypeLabel,
  assetTypeOptions,
  assetTypeTag,
  validationStatusLabel,
  validationStatusTag
} from '../utils/business'
import { ticketStatusType } from '../utils/ticket'

const route = useRoute()
const router = useRouter()
const moduleId = computed(() => Number(route.params.id))

const module = ref<BusinessModuleDetailView | null>(null)
const loading = ref(false)
const actionBusy = ref(false)
const revalidating = ref(false)
const loadError = ref('')
const operator = ref(localStorage.getItem('repopilot.operator') ?? '')

const editVisible = ref(false)
const editForm = reactive({ name: '', summary: '', description: '', owner: '' })
let editBaseLockVersion = 0

const assetVisible = ref(false)
const editingAssetId = ref<number | null>(null)
const assetForm = reactive({
  assetType: 'API' as BusinessAssetType,
  name: '',
  identifier: '',
  detail: '',
  url: ''
})

const codeRefVisible = ref(false)
const editingRefId = ref<number | null>(null)
const codeRefForm = reactive({ filePath: '', qualifiedName: '' })

const hasStaleCodeRef = computed(() => module.value?.codeRefs.some((r) => r.stale) ?? false)

watch(operator, (value) => {
  localStorage.setItem('repopilot.operator', value)
})

function requireOperator(): string | null {
  const value = operator.value.trim()
  if (!value) {
    ElMessage.warning('请先填写本地操作者标识')
    return null
  }
  return value
}

async function load(silent = false) {
  const id = moduleId.value
  if (!silent) {
    loading.value = true
    loadError.value = ''
  }
  try {
    const detail = await getBusinessModule(id)
    if (id !== moduleId.value) return
    module.value = detail
    loadError.value = ''
  } catch (e) {
    loadError.value = `加载业务模块详情失败：${errorText(e)}`
  } finally {
    if (!silent) {
      loading.value = false
    }
  }
}

function goBackToList() {
  const repoId = module.value?.repositoryId ?? (Number(route.query.repositoryId) || null)
  if (repoId) {
    router.push(`/repositories/${repoId}/modules`)
  } else {
    router.push('/')
  }
}

async function handleRevalidate() {
  revalidating.value = true
  try {
    module.value = await revalidateBusinessModule(moduleId.value)
    ElMessage.success('已按当前最新快照/索引重新校验全部代码关联')
  } catch (e) {
    ElMessage.error(`重新校验失败：${errorText(e)}`)
  } finally {
    revalidating.value = false
  }
}

function openEdit() {
  if (!requireOperator() || !module.value) return
  editBaseLockVersion = module.value.lockVersion
  editForm.name = module.value.name
  editForm.summary = module.value.summary ?? ''
  editForm.description = module.value.description ?? ''
  editForm.owner = module.value.owner ?? ''
  editVisible.value = true
}

async function submitEdit() {
  const op = requireOperator()
  if (!op || !module.value) return
  if (!editForm.name.trim()) {
    ElMessage.warning('请填写模块名称')
    return
  }
  actionBusy.value = true
  try {
    module.value = await updateBusinessModule(moduleId.value, {
      name: editForm.name,
      summary: editForm.summary,
      description: editForm.description,
      owner: editForm.owner,
      operator: op,
      lockVersion: editBaseLockVersion
    })
    editVisible.value = false
    ElMessage.success('业务模块已更新')
  } catch (e) {
    ElMessage.error(`更新失败：${errorText(e)}`)
  } finally {
    actionBusy.value = false
  }
}

async function handleDeleteModule() {
  const op = requireOperator()
  if (!op || !module.value) return
  const repoId = module.value.repositoryId
  try {
    await ElMessageBox.confirm(
      `确认删除业务模块「${module.value.name}」及其资产与代码关联？存在关联工单时会被拒绝。`,
      '删除确认',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await deleteBusinessModule(moduleId.value, op)
    ElMessage.success('业务模块已删除')
    router.push(`/repositories/${repoId}/modules`)
  } catch (e) {
    ElMessage.error(`删除失败：${errorText(e)}`)
  }
}

function openAssetDialog(row?: BusinessAssetView) {
  if (!requireOperator()) return
  editingAssetId.value = row ? row.id : null
  assetForm.assetType = row ? row.assetType : 'API'
  assetForm.name = row?.name ?? ''
  assetForm.identifier = row?.identifier ?? ''
  assetForm.detail = row?.detail ?? ''
  assetForm.url = row?.url ?? ''
  assetVisible.value = true
}

function handleAssetTypeChange(value: BusinessAssetType) {
  if (value !== 'DOC_LINK') {
    assetForm.url = ''
  }
}

async function submitAsset() {
  const op = requireOperator()
  if (!op) return
  if (!assetForm.name.trim()) {
    ElMessage.warning('请填写资产名称')
    return
  }
  if (assetForm.assetType === 'DOC_LINK' && !assetForm.url.trim()) {
    ElMessage.warning('DOC_LINK 类型必须填写 http/https 链接')
    return
  }
  const payload = {
    assetType: assetForm.assetType,
    name: assetForm.name,
    identifier: assetForm.identifier,
    detail: assetForm.detail,
    url: assetForm.assetType === 'DOC_LINK' ? assetForm.url : '',
    operator: op
  }
  actionBusy.value = true
  try {
    if (editingAssetId.value == null) {
      await addBusinessAsset(moduleId.value, payload)
      ElMessage.success('业务资产已新增')
    } else {
      await updateBusinessAsset(moduleId.value, editingAssetId.value, payload)
      ElMessage.success('业务资产已更新')
    }
    assetVisible.value = false
    await load(true)
  } catch (e) {
    ElMessage.error(`保存资产失败：${errorText(e)}`)
  } finally {
    actionBusy.value = false
  }
}

async function handleDeleteAsset(row: BusinessAssetView) {
  const op = requireOperator()
  if (!op) return
  try {
    await ElMessageBox.confirm(`确认删除资产「${row.name}」？`, '删除确认', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await deleteBusinessAsset(moduleId.value, row.id, op)
    ElMessage.success('业务资产已删除')
    await load(true)
  } catch (e) {
    ElMessage.error(`删除资产失败：${errorText(e)}`)
  }
}

function openCodeRefDialog(row?: BusinessCodeRefView) {
  if (!requireOperator()) return
  editingRefId.value = row ? row.id : null
  codeRefForm.filePath = row?.filePath ?? ''
  codeRefForm.qualifiedName = row?.qualifiedName ?? ''
  codeRefVisible.value = true
}

async function submitCodeRef() {
  const op = requireOperator()
  if (!op) return
  if (!codeRefForm.filePath.trim() || !codeRefForm.qualifiedName.trim()) {
    ElMessage.warning('请填写文件路径与全限定名')
    return
  }
  actionBusy.value = true
  try {
    const payload = {
      filePath: codeRefForm.filePath,
      qualifiedName: codeRefForm.qualifiedName,
      operator: op
    }
    const saved = editingRefId.value == null
      ? await addBusinessCodeRef(moduleId.value, payload)
      : await updateBusinessCodeRef(moduleId.value, editingRefId.value, payload)
    codeRefVisible.value = false
    ElMessage.success(`代码关联已保存，校验状态：${saved.validationStatus}`)
    await load(true)
  } catch (e) {
    ElMessage.error(`保存代码关联失败：${errorText(e)}`)
  } finally {
    actionBusy.value = false
  }
}

async function handleDeleteCodeRef(row: BusinessCodeRefView) {
  const op = requireOperator()
  if (!op) return
  try {
    await ElMessageBox.confirm(`确认删除代码关联「${row.qualifiedName}」？`, '删除确认', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await deleteBusinessCodeRef(moduleId.value, row.id, op)
    ElMessage.success('代码关联已删除')
    await load(true)
  } catch (e) {
    ElMessage.error(`删除代码关联失败：${errorText(e)}`)
  }
}

watch(
  () => route.params.id,
  () => {
    if (route.name === 'business-module-detail') {
      module.value = null
      void load()
    }
  }
)

onMounted(() => load())
</script>

<style scoped>
.operator-row {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.operator-label {
  font-weight: 600;
  font-size: 14px;
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.section-title {
  font-weight: 600;
}

.hint-inline {
  color: var(--rp-text-muted);
  font-size: 12px;
}

.sub-line {
  color: var(--rp-text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.text-block {
  margin: 0;
  white-space: pre-wrap;
  word-break: break-word;
  font-family: Consolas, 'Courier New', monospace;
  font-size: 12px;
  line-height: 1.6;
}

.path-text {
  word-break: break-all;
  font-size: 12px;
}

.count-chip {
  display: inline-block;
  font-size: 12px;
  padding: 1px 6px;
  border-radius: 3px;
  margin: 0 6px 4px 0;
}

.count-chip.ok {
  background: var(--rp-success-bg);
  color: var(--rp-success);
}

.count-chip.bad {
  background: var(--rp-danger-bg);
  color: var(--rp-danger);
}

.count-chip.warn {
  background: var(--rp-warning-bg);
  color: var(--rp-warning);
}

.count-chip.mute {
  background: var(--rp-neutral-bg);
  color: var(--rp-text-muted);
}
</style>
