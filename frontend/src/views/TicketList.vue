<template>
  <div>
    <div class="toolbar">
      <h2 class="page-title" style="margin: 0">缺陷工单</h2>
      <el-button type="primary" @click="openCreate">新建工单</el-button>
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
      <div class="toolbar" style="margin-bottom: 0">
        <el-select v-model="filters.status" placeholder="状态" clearable style="width: 160px">
          <el-option v-for="s in statusOptions" :key="s" :label="s" :value="s" />
        </el-select>
        <el-select v-model="filters.priority" placeholder="优先级" clearable style="width: 120px">
          <el-option v-for="p in priorityOptions" :key="p" :label="p" :value="p" />
        </el-select>
        <el-select v-model="filters.bugType" placeholder="类型" clearable style="width: 160px">
          <el-option v-for="t in bugTypeOptions" :key="t.value" :label="t.label" :value="t.value" />
        </el-select>
        <el-select v-model="filters.repositoryId" placeholder="仓库" clearable style="width: 220px">
          <el-option v-for="r in repositories" :key="r.id" :label="r.fullName" :value="r.id" />
        </el-select>
        <el-input
          v-model="filters.keyword"
          placeholder="工单号 / 标题 / TraceId"
          clearable
          style="width: 240px"
          @keyup.enter="search"
        />
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="resetFilters">重置</el-button>
      </div>
    </el-card>

    <div v-if="loading && tickets.length === 0" class="rp-skeleton" aria-label="加载中">
      <div class="rp-skeleton-bar" style="width: 100%"></div>
      <div class="rp-skeleton-bar" style="width: 86%"></div>
      <div class="rp-skeleton-bar" style="width: 92%"></div>
      <div class="rp-skeleton-bar" style="width: 78%"></div>
    </div>
    <el-table v-loading="loading" :data="tickets" border>
      <el-table-column prop="ticketNo" label="工单号" width="170" />
      <el-table-column label="标题" min-width="260">
        <template #default="{ row }">
          <el-link type="primary" @click="goDetail(row.id)">{{ row.title }}</el-link>
        </template>
      </el-table-column>
      <el-table-column prop="priority" label="优先级" width="80" />
      <el-table-column label="类型" width="120">
        <template #default="{ row }">{{ bugTypeLabel(row.bugType) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="150">
        <template #default="{ row }">
          <el-tag :type="ticketStatusType(row.status)" size="small">{{ row.status }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="仓库" min-width="180">
        <template #default="{ row }">{{ row.repositoryFullName ?? '-' }}</template>
      </el-table-column>
      <el-table-column prop="traceId" label="TraceId" width="150" show-overflow-tooltip />
      <el-table-column prop="reporter" label="提交人" width="100" />
      <el-table-column prop="createdAt" label="创建时间" width="180" />
      <el-table-column label="操作" width="100" fixed="right">
        <template #default="{ row }">
          <el-button size="small" @click="goDetail(row.id)">详情</el-button>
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

    <el-dialog v-model="createVisible" title="新建缺陷工单" width="760px" :close-on-click-modal="false">
      <el-alert
        title="堆栈日志、描述等文本按不可信数据处理：入库前会清理控制字符并对密钥脱敏；操作者为本地受信标识，并非登录认证身份。"
        type="info"
        :closable="false"
        show-icon
        style="margin-bottom: 12px"
      />
      <el-form label-width="96px">
        <el-form-item label="仓库" required>
          <el-select
            v-model="form.repositoryId"
            placeholder="选择仓库"
            style="width: 100%"
            @change="handleRepositoryChange"
          >
            <el-option v-for="r in repositories" :key="r.id" :label="r.fullName" :value="r.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="快照">
          <el-select
            v-model="form.snapshotId"
            placeholder="可选：选择快照（优先于 Commit 前缀）"
            clearable
            style="width: 100%"
            :disabled="form.repositoryId == null"
          >
            <el-option
              v-for="s in snapshots"
              :key="s.id"
              :label="`#${s.id} · ${s.commitSha.slice(0, 12)} · ${s.branch}`"
              :value="s.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="Commit">
          <el-input
            v-model="form.commitSha"
            placeholder="可选：7-40 位十六进制 Commit 前缀（唯一匹配快照时自动关联）"
            :disabled="form.snapshotId != null"
          />
        </el-form-item>
        <el-form-item label="标题" required>
          <el-input v-model="form.title" maxlength="200" show-word-limit placeholder="例如：支付回调重复通知导致重复入账" />
        </el-form-item>
        <el-form-item label="优先级 / 类型" required>
          <el-select v-model="form.priority" style="width: 120px; margin-right: 12px">
            <el-option v-for="p in priorityOptions" :key="p" :label="p" :value="p" />
          </el-select>
          <el-select v-model="form.bugType" style="width: 180px">
            <el-option v-for="t in bugTypeOptions" :key="t.value" :label="t.label" :value="t.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="描述" required>
          <el-input
            v-model="form.description"
            type="textarea"
            :rows="4"
            maxlength="10000"
            show-word-limit
            placeholder="复现步骤、接口、期望与实际结果（最多 10000 字符）"
          />
        </el-form-item>
        <el-form-item label="堆栈日志">
          <el-input
            v-model="form.stackLog"
            type="textarea"
            :rows="5"
            maxlength="20000"
            show-word-limit
            placeholder="可选：异常堆栈或日志摘要（最多 20000 字符，入库前脱敏）"
          />
        </el-form-item>
        <el-form-item label="TraceId / 环境">
          <el-input v-model="form.traceId" placeholder="TraceId" style="width: 48%; margin-right: 12px" />
          <el-input v-model="form.environment" placeholder="环境，如 prod / gray" style="width: 48%" />
        </el-form-item>
        <el-form-item label="提交人" required>
          <el-input v-model="form.reporter" placeholder="本地操作者标识（非登录认证）" style="width: 260px" />
        </el-form-item>
        <el-form-item label="负责人">
          <el-input v-model="form.assignee" placeholder="可选" style="width: 260px" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="submitCreate">创建</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { listRepositories, listSnapshots } from '../api/repositories'
import { createTicket, listTickets } from '../api/tickets'
import type {
  RepositoryView,
  SnapshotView,
  TicketBugType,
  TicketPriority,
  TicketSummaryView
} from '../api/types'
import { errorText } from '../utils/format'
import { bugTypeLabel, bugTypeOptions, priorityOptions, ticketStatusOptions, ticketStatusType } from '../utils/ticket'

const router = useRouter()
const repositories = ref<RepositoryView[]>([])
const snapshots = ref<SnapshotView[]>([])
const tickets = ref<TicketSummaryView[]>([])
const loading = ref(false)
const creating = ref(false)
const loadError = ref('')
const createVisible = ref(false)
const page = ref(1)
const size = ref(20)
const total = ref(0)

const statusOptions = ticketStatusOptions

const filters = reactive<{
  status: string
  priority: string
  bugType: string
  repositoryId: number | null
  keyword: string
}>({
  status: '',
  priority: '',
  bugType: '',
  repositoryId: null,
  keyword: ''
})

const form = reactive({
  repositoryId: null as number | null,
  snapshotId: null as number | null,
  commitSha: '',
  title: '',
  description: '',
  priority: 'P1' as TicketPriority,
  bugType: 'FUNCTIONAL' as TicketBugType,
  stackLog: '',
  traceId: '',
  environment: '',
  reporter: '',
  assignee: ''
})

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const result = await listTickets({
      status: filters.status || undefined,
      priority: filters.priority || undefined,
      bugType: filters.bugType || undefined,
      repositoryId: filters.repositoryId ?? undefined,
      keyword: filters.keyword.trim() || undefined,
      page: page.value,
      size: size.value
    })
    tickets.value = result.items
    total.value = result.total
  } catch (e) {
    loadError.value = `加载工单列表失败：${errorText(e)}`
  } finally {
    loading.value = false
  }
}

function search() {
  page.value = 1
  load()
}

function resetFilters() {
  filters.status = ''
  filters.priority = ''
  filters.bugType = ''
  filters.repositoryId = null
  filters.keyword = ''
  search()
}

function handleSizeChange() {
  page.value = 1
  load()
}

async function loadRepositories() {
  try {
    repositories.value = await listRepositories()
  } catch (e) {
    ElMessage.error(`加载仓库失败：${errorText(e)}`)
  }
}

async function handleRepositoryChange(repositoryId: number | null) {
  form.snapshotId = null
  snapshots.value = []
  if (repositoryId == null) {
    return
  }
  try {
    snapshots.value = await listSnapshots(repositoryId)
  } catch (e) {
    ElMessage.error(`加载快照失败：${errorText(e)}`)
  }
}

function openCreate() {
  form.repositoryId = null
  form.snapshotId = null
  form.commitSha = ''
  form.title = ''
  form.description = ''
  form.priority = 'P1'
  form.bugType = 'FUNCTIONAL'
  form.stackLog = ''
  form.traceId = ''
  form.environment = ''
  form.reporter = localStorage.getItem('repopilot.operator') ?? ''
  form.assignee = ''
  snapshots.value = []
  createVisible.value = true
}

async function submitCreate() {
  if (form.repositoryId == null) {
    ElMessage.warning('请选择仓库')
    return
  }
  if (!form.title.trim() || !form.description.trim() || !form.reporter.trim()) {
    ElMessage.warning('请填写标题、描述与提交人')
    return
  }
  creating.value = true
  try {
    const created = await createTicket({
      repositoryId: form.repositoryId,
      snapshotId: form.snapshotId,
      commitSha: form.commitSha.trim(),
      title: form.title,
      description: form.description,
      priority: form.priority,
      bugType: form.bugType,
      stackLog: form.stackLog,
      traceId: form.traceId,
      environment: form.environment,
      reporter: form.reporter,
      assignee: form.assignee
    })
    localStorage.setItem('repopilot.operator', form.reporter.trim())
    createVisible.value = false
    ElMessage.success(`工单 ${created.ticketNo} 已创建`)
    router.push(`/tickets/${created.id}`)
  } catch (e) {
    ElMessage.error(`创建失败：${errorText(e)}`)
  } finally {
    creating.value = false
  }
}

function goDetail(id: number) {
  router.push(`/tickets/${id}`)
}

onMounted(async () => {
  await loadRepositories()
  await load()
})
</script>

<style scoped>
.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 14px;
}
</style>
