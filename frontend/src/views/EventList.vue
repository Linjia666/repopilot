<template>
  <div>
    <div class="toolbar">
      <h2 class="page-title" style="margin: 0">事件接入中心</h2>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </div>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      style="margin-bottom: 12px"
      title="业务服务异常事件由确定性规则判定是否自动建单（零 LLM）；同 event_id 幂等去重，5 分钟窗口同服务同指纹合并计数。自动工单为 OPEN，调查需显式发起；接入鉴权使用进程注入的 X-Ingest-Token。"
    />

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

    <el-card v-if="!loadError" shadow="never" style="margin-bottom: 16px">
      <div class="toolbar" style="margin-bottom: 0">
        <el-select v-model="filters.status" placeholder="事件状态" clearable style="width: 180px">
          <el-option v-for="s in statuses" :key="s" :label="eventStatusLabel(s)" :value="s" />
        </el-select>
        <el-select v-model="filters.severity" placeholder="级别" clearable style="width: 120px">
          <el-option label="FATAL" value="FATAL" />
          <el-option label="ERROR" value="ERROR" />
          <el-option label="WARN" value="WARN" />
          <el-option label="INFO" value="INFO" />
        </el-select>
        <el-input v-model="filters.serviceName" placeholder="服务名" clearable style="width: 160px" />
        <el-input
          v-model="filters.keyword"
          placeholder="事件 ID / TraceId / 标题"
          clearable
          style="width: 240px"
          @keyup.enter="search"
        />
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="resetFilters">重置</el-button>
      </div>
    </el-card>

    <div v-if="!loadError" v-loading="loading">
      <div v-if="loading && events.length === 0" class="rp-skeleton" aria-label="加载中">
        <div class="rp-skeleton-bar" style="width: 100%"></div>
        <div class="rp-skeleton-bar" style="width: 90%"></div>
        <div class="rp-skeleton-bar" style="width: 82%"></div>
      </div>
      <el-table v-if="events.length > 0" :data="events" border>
        <el-table-column prop="id" label="ID" width="60" />
        <el-table-column label="事件 ID" min-width="200">
          <template #default="{ row }">
            <el-link type="primary" @click="goDetail(row.id)">{{ row.eventId }}</el-link>
          </template>
        </el-table-column>
        <el-table-column prop="serviceName" label="服务" width="110" />
        <el-table-column label="级别" width="85">
          <template #default="{ row }">
            <el-tag :type="severityTag(row.severity)" size="small">{{ row.severity }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="errorType" label="错误类型" min-width="170" />
        <el-table-column label="状态" width="140">
          <template #default="{ row }">
            <el-tag :type="eventStatusTag(row.status)" size="small">{{ eventStatusLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="合并计数" width="90">
          <template #default="{ row }">{{ row.mergeCount }}</template>
        </el-table-column>
        <el-table-column label="关联工单" width="150">
          <template #default="{ row }">
            <el-link v-if="row.ticketId" type="primary" @click="goTicket(row.ticketId)">
              #{{ row.ticketId }}
            </el-link>
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column label="指纹" width="110">
          <template #default="{ row }">
            <span v-if="row.errorFingerprint" class="mono" :title="row.errorFingerprint">
              {{ row.errorFingerprint.slice(0, 10) }}…
            </span>
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column label="脱敏" width="80">
          <template #default="{ row }">
            <el-tag v-if="row.redactionApplied" type="warning" size="small">已脱敏</el-tag>
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column prop="createdAt" label="接收时间" width="170" />
      </el-table>
      <el-empty v-else-if="!loading" description="暂无事件" />
    </div>

    <div v-if="!loadError && events.length > 0" class="pager">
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
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { listEvents } from '../api/events'
import type { EventSummaryView } from '../api/types'
import { errorText } from '../utils/format'
import { eventStatusLabel, eventStatusTag, severityTag } from '../utils/event'

const router = useRouter()
const events = ref<EventSummaryView[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(false)
const loadError = ref('')
const statuses = ['RECEIVED', 'TICKET_CREATED', 'MERGED', 'NO_TICKET_NOISE', 'NO_TICKET_UNMAPPED', 'FAILED']
const filters = reactive({
  status: '',
  severity: '',
  serviceName: '',
  keyword: ''
})

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const result = await listEvents({
      status: filters.status || undefined,
      severity: filters.severity || undefined,
      serviceName: filters.serviceName.trim() || undefined,
      keyword: filters.keyword.trim() || undefined,
      page: page.value,
      size: size.value
    })
    events.value = result.items
    total.value = result.total
  } catch (e) {
    events.value = []
    total.value = 0
    loadError.value = `加载事件列表失败：${errorText(e)}`
  } finally {
    loading.value = false
  }
}

function search() {
  page.value = 1
  void load()
}

function resetFilters() {
  filters.status = ''
  filters.severity = ''
  filters.serviceName = ''
  filters.keyword = ''
  page.value = 1
  void load()
}

function handleSizeChange() {
  page.value = 1
  void load()
}

function goDetail(id: number) {
  router.push(`/events/${id}`)
}

function goTicket(id: number) {
  router.push(`/tickets/${id}`)
}

onMounted(load)
</script>

<style scoped>
.mono {
  font-family: Consolas, 'Courier New', monospace;
  font-size: 12px;
}
</style>
