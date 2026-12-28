<template>
  <div class="source-viewer">
    <div class="source-toolbar">
      <span class="mono source-path" :title="path">{{ path }}</span>
      <div class="source-actions">
        <el-button size="small" :disabled="!hasPrev || loading" @click="goPrev">上一段</el-button>
        <el-button size="small" :disabled="!hasNext || loading" @click="goNext">下一段</el-button>
        <el-input-number
          v-model="jumpLine"
          :min="1"
          :controls="false"
          size="small"
          placeholder="行号"
          style="width: 88px"
          @keyup.enter="jump"
        />
        <el-button size="small" :loading="loading" @click="jump">跳转</el-button>
      </div>
    </div>

    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon />
    <template v-else-if="source">
      <div class="source-meta">
        第 {{ source.startLine }}–{{ source.endLine }} 行 / 共 {{ source.totalLines }} 行 · {{ source.language }} ·
        纯文本渲染（只读 Git blob，每段最多 200 行）
      </div>
      <div v-if="source.lines.length === 0" class="source-empty">（空文件）</div>
      <!-- Plain text only: every line is rendered with text interpolation, never v-html. -->
      <div v-else class="source-pre">
        <div
          v-for="line in source.lines"
          :key="line.line"
          class="source-line"
          :class="{ highlighted: highlightLine !== null && line.line === highlightLine }"
        >
          <span class="line-no">{{ line.line }}</span>
          <span class="line-text">{{ line.text === '' ? ' ' : line.text }}</span>
        </div>
      </div>
    </template>
    <div v-else-if="loading" class="source-loading" v-loading="true"></div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { getSource } from '../api/repositories'
import type { SourceView } from '../api/types'
import { errorText } from '../utils/format'

const props = withDefaults(
  defineProps<{
    snapshotId: number
    path: string
    startLine?: number
    highlightLine?: number | null
  }>(),
  { startLine: 1, highlightLine: null }
)

const source = ref<SourceView | null>(null)
const loading = ref(false)
const error = ref('')
const fromLine = ref(Math.max(1, props.startLine))
const jumpLine = ref<number | undefined>(undefined)
let requestSeq = 0

async function load() {
  if (!props.path) {
    source.value = null
    error.value = ''
    return
  }
  const seq = ++requestSeq
  loading.value = true
  error.value = ''
  source.value = null
  try {
    const data = await getSource(props.snapshotId, props.path, fromLine.value)
    if (seq !== requestSeq) {
      return
    }
    source.value = data
  } catch (e) {
    if (seq === requestSeq) {
      error.value = `加载源码失败：${errorText(e)}`
    }
  } finally {
    if (seq === requestSeq) {
      loading.value = false
    }
  }
}

watch(
  () => [props.snapshotId, props.path, props.startLine] as const,
  () => {
    fromLine.value = Math.max(1, props.startLine || 1)
    jumpLine.value = undefined
    load()
  },
  { immediate: true }
)

const hasPrev = computed(() => {
  const current = source.value
  return current !== null && current.totalLines > 0 && current.startLine > 1
})

const hasNext = computed(() => {
  const current = source.value
  return current !== null && current.endLine < current.totalLines
})

function goPrev() {
  const current = source.value
  if (!current) {
    return
  }
  fromLine.value = Math.max(1, current.startLine - 200)
  load()
}

function goNext() {
  const current = source.value
  if (!current) {
    return
  }
  fromLine.value = current.endLine + 1
  load()
}

function jump() {
  const target = Number(jumpLine.value)
  if (!Number.isInteger(target) || target < 1) {
    ElMessage.warning('请输入大于等于 1 的行号')
    return
  }
  fromLine.value = target
  load()
}
</script>

<style scoped>
.source-viewer {
  border: 1px solid var(--rp-border-strong);
  border-radius: var(--rp-radius-sm);
  overflow: hidden;
  background: var(--rp-surface);
}

.source-toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 10px;
  background: var(--rp-bg);
  border-bottom: 1px solid var(--rp-border-strong);
  flex-wrap: wrap;
}

.source-path {
  flex: 1;
  min-width: 180px;
  font-size: 13px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.source-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.source-meta {
  padding: 6px 10px;
  font-size: 12px;
  color: var(--rp-text-2);
  background: var(--rp-surface-2);
  border-bottom: 1px solid var(--rp-border);
}

.source-pre {
  font-family: Consolas, 'Courier New', monospace;
  font-size: 13px;
  line-height: 1.55;
  background: var(--rp-surface-2);
  color: var(--rp-text);
  overflow-x: auto;
  padding: 8px 0;
  max-height: 520px;
  overflow-y: auto;
}

.source-line {
  display: flex;
  min-width: max-content;
}

.source-line.highlighted {
  background: var(--rp-warning-bg);
}

.line-no {
  flex: none;
  width: 56px;
  padding-right: 12px;
  text-align: right;
  color: var(--rp-text-muted);
  user-select: none;
}

.line-text {
  white-space: pre;
  padding-right: 16px;
}

.source-empty,
.source-loading {
  padding: 24px;
  color: var(--rp-text-muted);
  font-size: 13px;
}

.source-loading {
  min-height: 120px;
}
</style>
