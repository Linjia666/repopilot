<template>
  <section class="rp-section rp-runtime-panel">
    <div class="rp-section-head">
      <div class="rp-runtime-title">
        <strong>运行时证据</strong>
        <span class="rp-runtime-sub">日志时间线 · 业务记录 · 引用校验（只读，绝不直连业务库）</span>
      </div>
      <div class="rp-runtime-actions">
        <el-tag v-if="bundle?.traceId" size="small" class="mono">{{ bundle.traceId }}</el-tag>
        <span v-if="bundle" class="rp-runtime-meta">查询时间 {{ bundle.queriedAt }}</span>
        <el-button size="small" :loading="loading" @click="load">刷新</el-button>
      </div>
    </div>

    <div class="rp-section-body">
      <el-alert
        v-if="loadError"
        type="error"
        show-icon
        :closable="false"
      >
        <template #title>
          <span>{{ loadError }}</span>
          <el-button size="small" type="danger" plain style="margin-left: var(--rp-space-3)" @click="load">重试</el-button>
        </template>
      </el-alert>

      <div v-else-if="loading" class="rp-skeleton">
        <div class="rp-skeleton-bar" style="width: 42%" />
        <div class="rp-skeleton-bar" style="width: 78%" />
        <div class="rp-skeleton-bar" style="width: 64%" />
      </div>

      <template v-else-if="bundle">
        <div class="rp-runtime-status">
          <span class="rp-tag rp-tag--success">有效引用 {{ bundle.accepted.length }}</span>
          <span class="rp-tag rp-tag--danger">被拒引用 {{ bundle.rejected.length }}</span>
          <span class="rp-tag rp-tag--neutral">日志 {{ bundle.logs.length }}</span>
          <span class="rp-tag rp-tag--neutral">业务记录 {{ bundle.records.length }}</span>
        </div>

        <div v-if="bundle.rejected.length > 0" class="rp-runtime-rejected">
          <div class="rp-runtime-subhead">被拒引用（查不到的来源不进入结论）</div>
          <div v-for="item in bundle.rejected" :key="'r-' + item.id" class="rp-runtime-reject-row">
            <span class="rp-tag rp-tag--danger">{{ item.citationType }}</span>
            <code class="mono">{{ item.sourceId }}</code>
            <span>{{ item.rejectReason }}</span>
          </div>
        </div>

        <div v-if="bundle.logs.length > 0" class="rp-runtime-block">
          <div class="rp-runtime-subhead">日志时间线（source=runtime_log_entry）</div>
          <div class="rp-runtime-logs">
            <div v-for="entry in bundle.logs" :key="entry.logId" class="rp-runtime-log-row">
              <span class="rp-runtime-log-time mono">{{ entry.occurredAt || entry.receivedAt }}</span>
              <span class="rp-tag" :class="levelClass(entry.level)">{{ entry.level }}</span>
              <span class="rp-runtime-log-event mono">{{ entry.eventName || '-' }}</span>
              <span class="rp-runtime-log-message mono">{{ entry.message }}</span>
              <span v-if="entry.redactionApplied" class="rp-tag rp-tag--warning">已脱敏</span>
              <span class="rp-runtime-log-id mono">{{ entry.logId }}</span>
            </div>
          </div>
        </div>

        <div v-if="bundle.records.length > 0" class="rp-runtime-block">
          <div class="rp-runtime-subhead">业务记录卡片（只读白名单快照）</div>
          <div class="rp-runtime-records">
            <div v-for="rec in bundle.records" :key="'rec-' + rec.id" class="rp-runtime-record">
              <div class="rp-runtime-record-head">
                <span class="rp-tag rp-tag--info">{{ rec.recordType }}</span>
                <code class="mono">{{ rec.recordKey }}</code>
                <span class="rp-runtime-meta">traceId={{ rec.traceId || '-' }}</span>
                <span v-if="rec.redactionApplied" class="rp-tag rp-tag--warning">已脱敏</span>
              </div>
              <pre class="rp-code rp-runtime-record-data">{{ pretty(rec.dataJson) }}</pre>
            </div>
          </div>
        </div>

        <div v-if="!bundle.logs.length && !bundle.records.length && !bundle.accepted.length && !bundle.rejected.length" class="rp-empty">
          暂无已验证的运行时证据；本次结论仅基于代码证据，知识内容不作为证据。
        </div>
      </template>
    </div>
  </section>
</template>

<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { getInvestigationRuntimeEvidence, getTicketRuntimeEvidence } from '../api/runtime'
import type { RuntimeEvidenceBundleView } from '../api/types'

const props = defineProps<{
  taskId?: number | null
  ticketId?: number | null
}>()

const bundle = ref<RuntimeEvidenceBundleView | null>(null)
const loading = ref(false)
const loadError = ref('')

function levelClass(level: string): string {
  if (level === 'ERROR' || level === 'FATAL') return 'rp-tag--danger'
  if (level === 'WARN') return 'rp-tag--warning'
  return 'rp-tag--neutral'
}

function pretty(json: string): string {
  try {
    return JSON.stringify(JSON.parse(json), null, 2)
  } catch {
    return json
  }
}

async function load(): Promise<void> {
  loadError.value = ''
  bundle.value = null
  if (!props.taskId && !props.ticketId) {
    return
  }
  loading.value = true
  try {
    bundle.value = props.taskId
      ? await getInvestigationRuntimeEvidence(props.taskId)
      : await getTicketRuntimeEvidence(props.ticketId as number)
  } catch (e) {
    loadError.value = e instanceof Error ? e.message : '运行时证据加载失败'
  } finally {
    loading.value = false
  }
}

onMounted(load)
watch(() => [props.taskId, props.ticketId], load)
</script>

<style scoped>
.rp-runtime-title { display: flex; align-items: baseline; gap: var(--rp-space-2); flex-wrap: wrap; }
.rp-runtime-sub { color: var(--rp-text-muted); font-size: 12px; }
.rp-runtime-actions { display: flex; align-items: center; gap: var(--rp-space-2); flex-wrap: wrap; }
.rp-runtime-meta { color: var(--rp-text-muted); font-size: 12px; }
.rp-runtime-status { display: flex; gap: var(--rp-space-1); flex-wrap: wrap; margin-bottom: var(--rp-space-3); }
.rp-runtime-block { margin-bottom: var(--rp-space-3); }
.rp-runtime-subhead { font-size: 12px; font-weight: 600; color: var(--rp-text-2); margin-bottom: var(--rp-space-1); }
.rp-runtime-rejected { margin-bottom: var(--rp-space-3); padding: var(--rp-space-2) var(--rp-space-3); border: 1px solid var(--rp-danger-border); background: var(--rp-danger-bg); }
.rp-runtime-reject-row { display: flex; align-items: center; gap: var(--rp-space-2); flex-wrap: wrap; font-size: 12px; margin-top: var(--rp-space-1); }
.rp-runtime-logs { border: 1px solid var(--rp-border); border-radius: var(--rp-radius-sm); background: var(--rp-surface-2); }
.rp-runtime-log-row {
  display: flex; align-items: baseline; gap: var(--rp-space-2); flex-wrap: wrap;
  padding: var(--rp-space-1) var(--rp-space-2); border-bottom: 1px solid var(--rp-border); font-size: 12px;
}
.rp-runtime-log-row:last-child { border-bottom: none; }
.rp-runtime-log-time { color: var(--rp-text-muted); white-space: nowrap; }
.rp-runtime-log-event { color: var(--rp-info); font-weight: 600; }
.rp-runtime-log-message { color: var(--rp-text); overflow-wrap: anywhere; }
.rp-runtime-log-id { margin-left: auto; color: var(--rp-text-muted); font-size: 11px; }
.rp-runtime-records { display: grid; gap: var(--rp-space-2); }
.rp-runtime-record { border: 1px solid var(--rp-border); border-radius: var(--rp-radius-sm); background: var(--rp-surface-2); }
.rp-runtime-record-head { display: flex; align-items: center; gap: var(--rp-space-2); flex-wrap: wrap; padding: var(--rp-space-1) var(--rp-space-2); border-bottom: 1px solid var(--rp-border); font-size: 12px; }
.rp-runtime-record-data { margin: 0; padding: var(--rp-space-2); max-height: 220px; }
</style>
