<template>
  <div>
    <div class="toolbar">
      <h2 class="page-title" style="margin: 0">事件详情 #{{ routeId }}</h2>
      <el-button :loading="loading" @click="load">刷新</el-button>
      <el-button @click="router.push('/events')">返回列表</el-button>
    </div>

    <el-alert v-if="loadError" type="error" show-icon :closable="false" style="margin-bottom: 12px">
      <template #title>
        <span>{{ loadError }}</span>
        <el-button size="small" type="danger" plain style="margin-left: 12px" @click="load">重试</el-button>
      </template>
    </el-alert>

    <div v-if="!loadError && event" v-loading="loading">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        style="margin-bottom: 12px"
        :title="`判定结果：${event.decisionReason ?? '-'}（确定性规则，零 LLM）`"
      />

      <el-card shadow="never" style="margin-bottom: 16px">
        <template #header>事件概况</template>
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="事件 ID">{{ event.eventId }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag :type="eventStatusTag(event.status)" size="small">
              {{ eventStatusLabel(event.status) }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="服务">{{ event.serviceName }}</el-descriptions-item>
          <el-descriptions-item label="级别 / 类型">
            {{ event.severity }} / {{ event.eventType }}
          </el-descriptions-item>
          <el-descriptions-item label="错误类型">{{ event.errorType ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="TraceId">{{ event.traceId ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="错误指纹">
            <span class="mono">{{ event.errorFingerprint ?? '-' }}</span>
            <el-tag size="small" style="margin-left: 6px">{{ event.fingerprintSource ?? '-' }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="合并键">
            <span class="mono">{{ event.mergeKey ?? '-' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="Payload 哈希">
            <span class="mono">{{ event.payloadHash }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="合并计数">{{ event.mergeCount }}</el-descriptions-item>
          <el-descriptions-item label="主事件">
            <el-link v-if="event.primaryEventId" type="primary" @click="goEvent(event.primaryEventId)">
              #{{ event.primaryEventId }}
            </el-link>
            <span v-else>自身为主事件</span>
          </el-descriptions-item>
          <el-descriptions-item label="关联工单">
            <el-link v-if="event.ticketId" type="primary" @click="goTicket(event.ticketId)">
              #{{ event.ticketId }}
            </el-link>
            <span v-else>无</span>
          </el-descriptions-item>
          <el-descriptions-item label="脱敏">
            <el-tag v-if="event.redactionApplied" type="warning" size="small">已脱敏</el-tag>
            <span v-else>未命中敏感规则</span>
          </el-descriptions-item>
          <el-descriptions-item label="重试次数">{{ event.retryCount }}</el-descriptions-item>
          <el-descriptions-item label="接收时间">{{ event.createdAt }}</el-descriptions-item>
          <el-descriptions-item label="发生时间">{{ event.occurredAt ?? '-' }}</el-descriptions-item>
        </el-descriptions>
        <div v-if="event.status === 'FAILED'" style="margin-top: 12px">
          <el-alert
            type="warning"
            :closable="false"
            show-icon
            :title="`失败原因：${event.lastErrorCode ?? '-'} ${event.lastErrorMessage ?? ''}`"
          />
          <el-button size="small" type="primary" style="margin-top: 10px" @click="retry">手动重试</el-button>
        </div>
      </el-card>

      <el-card shadow="never" style="margin-bottom: 16px">
        <template #header>脱敏后业务上下文与堆栈</template>
        <div style="font-size: 13px; margin-bottom: 8px"><strong>标题：</strong>{{ event.title }}</div>
        <div style="font-size: 13px; margin-bottom: 8px; white-space: pre-wrap"><strong>描述：</strong>{{ event.description }}</div>
        <div style="font-size: 13px; margin-bottom: 8px; white-space: pre-wrap">
          <strong>businessContext：</strong>{{ event.businessContextJson ?? '-' }}
        </div>
        <div v-if="event.stackLog" style="font-size: 12px; white-space: pre-wrap" class="mono">
          <strong>stack：</strong>{{ event.stackLog }}
        </div>
      </el-card>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { getEvent, retryEvent } from '../api/events'
import type { EventDetailView } from '../api/types'
import { errorText } from '../utils/format'
import { eventStatusLabel, eventStatusTag } from '../utils/event'

const route = useRoute()
const router = useRouter()
const event = ref<EventDetailView | null>(null)
const loading = ref(false)
const loadError = ref('')
const routeId = Number(route.params.id)

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    event.value = await getEvent(routeId)
  } catch (e) {
    event.value = null
    loadError.value = `加载事件详情失败：${errorText(e)}`
  } finally {
    loading.value = false
  }
}

async function retry() {
  try {
    event.value = await retryEvent(routeId)
    ElMessage.success('已触发重试')
  } catch (e) {
    ElMessage.error(`重试失败：${errorText(e)}`)
  }
}

function goEvent(id: number) {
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
}
</style>
