<template>
  <div>
    <div class="toolbar">
      <el-button @click="router.push(`/repositories/${repositoryId}`)">返回仓库</el-button>
      <h2 class="page-title" style="margin: 0">
        业务模块{{ repositoryName ? ` · ${repositoryName}` : ` · 仓库 #${repositoryId}` }}
      </h2>
      <el-button type="primary" @click="openCreate">新建模块</el-button>
      <el-button type="success" plain @click="openImport">导入 JSON</el-button>
      <el-button :loading="loading" @click="load">刷新</el-button>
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
        <el-button size="small" type="danger" plain style="margin-left: 12px" @click="load">重试</el-button>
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

    <el-card shadow="never" style="margin-bottom: 16px">
      <div class="toolbar" style="margin-bottom: 0">
        <el-input
          v-model="keyword"
          placeholder="搜索名称 / 摘要 / 负责人"
          clearable
          style="width: 260px"
          @keyup.enter="search"
        />
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="resetFilters">重置</el-button>
        <span class="hint-inline">业务上下文只做人工维护与展示，不注入调查提示词、不作为证据。</span>
      </div>
    </el-card>

    <template v-if="!loadError || modules.length > 0">
      <el-table v-loading="loading" :data="modules" border empty-text="该仓库暂无业务模块">
        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column label="名称" min-width="190">
          <template #default="{ row }">
            <el-link type="primary" @click="goDetail(row.id)">{{ row.name }}</el-link>
            <div class="sub-line">{{ row.summary || '（无摘要）' }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="owner" label="负责人" width="120">
          <template #default="{ row }">{{ row.owner ?? '-' }}</template>
        </el-table-column>
        <el-table-column prop="assetCount" label="资产" width="70" />
        <el-table-column label="代码关联校验" min-width="250">
          <template #default="{ row }">
            <span class="count-chip ok">已找到 {{ row.foundCount }}</span>
            <span class="count-chip bad">未找到 {{ row.notFoundCount }}</span>
            <span class="count-chip warn">无索引 {{ row.noIndexCount }}</span>
            <span class="count-chip mute">无快照 {{ row.noSnapshotCount }}</span>
            <div class="sub-line">共 {{ row.codeRefCount }} 条（FOUND/NOT_FOUND/NO_INDEX/NO_SNAPSHOT）</div>
          </template>
        </el-table-column>
        <el-table-column prop="linkedTicketCount" label="关联工单" width="90" />
        <el-table-column prop="lockVersion" label="版本" width="70" />
        <el-table-column prop="updatedAt" label="更新时间" width="170" />
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <el-button size="small" @click="goDetail(row.id)">详情</el-button>
            <el-button size="small" type="danger" plain @click="handleDelete(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="pager">
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="size"
          :total="total"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next"
          @current-change="load"
          @size-change="handleSizeChange"
        />
      </div>
    </template>

    <el-dialog v-model="createVisible" title="新建业务模块" width="620px" :close-on-click-modal="false">
      <el-form label-width="88px">
        <el-form-item label="名称" required>
          <el-input v-model="createForm.name" maxlength="100" show-word-limit placeholder="如：支付回调" />
        </el-form-item>
        <el-form-item label="摘要">
          <el-input v-model="createForm.summary" maxlength="500" show-word-limit />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="createForm.description" type="textarea" :rows="4" maxlength="5000" show-word-limit />
        </el-form-item>
        <el-form-item label="负责人">
          <el-input v-model="createForm.owner" maxlength="64" placeholder="可选" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="actionBusy" @click="submitCreate">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="importVisible" title="结构化导入业务模块（JSON）" width="860px" :close-on-click-modal="false">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        style="margin-bottom: 10px"
        title="按模块名合并式幂等：相同内容为 UNCHANGED，差异为 UPDATED（不删除未列出的资产/代码关联）；每个模块项独立事务，失败项不写入。文本入库前清理控制字符并脱敏，超长拒绝。"
      />
      <el-input
        v-model="importText"
        type="textarea"
        :rows="12"
        placeholder="粘贴 JSON：{&quot;operator&quot;:&quot;taylor&quot;,&quot;modules&quot;:[{&quot;name&quot;:&quot;支付回调&quot;,&quot;summary&quot;:&quot;...&quot;,&quot;assets&quot;:[...],&quot;codeRefs&quot;:[{&quot;filePath&quot;:&quot;...&quot;,&quot;qualifiedName&quot;:&quot;...&quot;}]}]}"
      />
      <el-alert
        v-if="importError"
        type="error"
        :closable="false"
        show-icon
        :title="importError"
        style="margin-top: 10px"
      />
      <template v-if="importReport">
        <el-divider content-position="left">
          导入报告（共 {{ importReport.total }} 项：创建 {{ importReport.created }} / 更新 {{ importReport.updated }} /
          未变 {{ importReport.unchanged }} / 失败 {{ importReport.failed }}）
        </el-divider>
        <el-table :data="importReport.items" border size="small" max-height="300">
          <el-table-column prop="index" label="#" width="50" />
          <el-table-column prop="name" label="模块名" width="140" />
          <el-table-column label="结果" width="110">
            <template #default="{ row }">
              <el-tag :type="importStatusTag(row.status)" size="small">{{ row.status }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="资产（新/改/同）" width="140">
            <template #default="{ row }">
              {{ row.assets.created }}/{{ row.assets.updated }}/{{ row.assets.unchanged }}
            </template>
          </el-table-column>
          <el-table-column label="代码关联（新/改/同）" width="160">
            <template #default="{ row }">
              {{ row.codeRefs.created }}/{{ row.codeRefs.updated }}/{{ row.codeRefs.unchanged }}
            </template>
          </el-table-column>
          <el-table-column label="错误" min-width="220">
            <template #default="{ row }">
              <span v-if="row.errors.length === 0">-</span>
              <div v-for="(err, i) in row.errors" :key="i" class="error-line">{{ err }}</div>
            </template>
          </el-table-column>
        </el-table>
      </template>
      <template #footer>
        <el-button @click="importVisible = false">关闭</el-button>
        <el-button type="primary" :loading="actionBusy" @click="submitImport">执行导入</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createBusinessModule,
  deleteBusinessModule,
  importBusinessModules,
  listBusinessModules
} from '../api/businessModules'
import { getRepository } from '../api/repositories'
import type {
  BusinessModuleImportReportView,
  BusinessModuleSummaryView
} from '../api/types'
import { errorText } from '../utils/format'

const route = useRoute()
const router = useRouter()
const repositoryId = computed(() => Number(route.params.id))

const modules = ref<BusinessModuleSummaryView[]>([])
const repositoryName = ref('')
const loading = ref(false)
const loadError = ref('')
const actionBusy = ref(false)
const keyword = ref('')
const page = ref(1)
const size = ref(20)
const total = ref(0)
const operator = ref(localStorage.getItem('repopilot.operator') ?? '')

const createVisible = ref(false)
const createForm = reactive({ name: '', summary: '', description: '', owner: '' })

const importVisible = ref(false)
const importText = ref('')
const importError = ref('')
const importReport = ref<BusinessModuleImportReportView | null>(null)

watch(operator, (value) => {
  localStorage.setItem('repopilot.operator', value)
})

function importStatusTag(status: string): 'success' | 'primary' | 'info' | 'danger' {
  switch (status) {
    case 'CREATED':
      return 'success'
    case 'UPDATED':
      return 'primary'
    case 'UNCHANGED':
      return 'info'
    default:
      return 'danger'
  }
}

async function load() {
  const id = repositoryId.value
  loading.value = true
  loadError.value = ''
  try {
    const [repo, result] = await Promise.all([
      getRepository(id),
      listBusinessModules(id, { keyword: keyword.value.trim() || undefined, page: page.value, size: size.value })
    ])
    repositoryName.value = repo.fullName
    modules.value = result.items
    total.value = result.total
  } catch (e) {
    loadError.value = `加载业务模块列表失败：${errorText(e)}`
  } finally {
    loading.value = false
  }
}

function search() {
  page.value = 1
  void load()
}

function resetFilters() {
  keyword.value = ''
  page.value = 1
  void load()
}

function handleSizeChange() {
  page.value = 1
  void load()
}

function goDetail(id: number) {
  router.push(`/modules/${id}`)
}

function requireOperator(): string | null {
  const value = operator.value.trim()
  if (!value) {
    ElMessage.warning('请先填写本地操作者标识')
    return null
  }
  return value
}

function openCreate() {
  if (!requireOperator()) return
  createForm.name = ''
  createForm.summary = ''
  createForm.description = ''
  createForm.owner = ''
  createVisible.value = true
}

async function submitCreate() {
  const op = requireOperator()
  if (!op) return
  if (!createForm.name.trim()) {
    ElMessage.warning('请填写模块名称')
    return
  }
  actionBusy.value = true
  try {
    await createBusinessModule(repositoryId.value, {
      name: createForm.name,
      summary: createForm.summary,
      description: createForm.description,
      owner: createForm.owner,
      operator: op
    })
    createVisible.value = false
    ElMessage.success('业务模块已创建')
    await load()
  } catch (e) {
    ElMessage.error(`创建失败：${errorText(e)}`)
  } finally {
    actionBusy.value = false
  }
}

function openImport() {
  if (!requireOperator()) return
  importError.value = ''
  importReport.value = null
  importVisible.value = true
}

function parseImportPayload(): Record<string, unknown> | null {
  let parsed: unknown
  try {
    parsed = JSON.parse(importText.value)
  } catch (e) {
    importError.value = `JSON 解析失败：${e instanceof Error ? e.message : String(e)}`
    return null
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    importError.value = '导入载荷必须是 JSON 对象，包含 operator 与 modules 数组'
    return null
  }
  return parsed as Record<string, unknown>
}

async function submitImport() {
  const op = requireOperator()
  if (!op) return
  importError.value = ''
  importReport.value = null
  if (!importText.value.trim()) {
    importError.value = '请粘贴 JSON 载荷'
    return
  }
  const parsed = parseImportPayload()
  if (!parsed) return
  parsed.operator = op
  actionBusy.value = true
  try {
    importReport.value = await importBusinessModules(repositoryId.value, parsed as never)
    ElMessage.success('导入执行完成，请查看逐条报告')
    await load()
  } catch (e) {
    importError.value = `导入失败：${errorText(e)}`
  } finally {
    actionBusy.value = false
  }
}

async function handleDelete(row: BusinessModuleSummaryView) {
  const op = requireOperator()
  if (!op) return
  try {
    await ElMessageBox.confirm(`确认删除业务模块「${row.name}」？关联工单存在时会被拒绝。`, '删除确认', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await deleteBusinessModule(row.id, op)
    ElMessage.success('业务模块已删除')
    await load()
  } catch (e) {
    ElMessage.error(`删除失败：${errorText(e)}`)
  }
}

watch(
  () => route.params.id,
  () => {
    if (route.name === 'business-module-list') {
      page.value = 1
      modules.value = []
      void load()
    }
  }
)

onMounted(load)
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

.hint-inline {
  color: var(--rp-text-muted);
  font-size: 12px;
}

.sub-line {
  color: var(--rp-text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.count-chip {
  display: inline-block;
  font-size: 12px;
  padding: 1px 6px;
  border-radius: 3px;
  margin: 0 4px 4px 0;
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

.error-line {
  color: var(--rp-danger);
  font-size: 12px;
  line-height: 1.5;
}

.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}
</style>
