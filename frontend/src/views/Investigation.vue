<template>
  <div>
    <div class="toolbar">
      <el-button @click="goBack">返回</el-button>
      <h2 class="page-title" style="margin: 0">缺陷调查 · 快照 #{{ snapshotId }}</h2>
      <el-button type="primary" plain @click="goTree">查看文件树</el-button>
      <el-button type="primary" plain @click="goIndex">代码索引</el-button>
    </div>

    <el-alert
      v-if="indexError"
      :title="indexError"
      type="error"
      show-icon
      :closable="false"
      style="margin-bottom: 12px"
    >
      <template #default>
        <el-button size="small" style="margin-top: 6px" @click="loadIndexInfo">重试</el-button>
      </template>
    </el-alert>

    <el-alert
      v-if="!indexLoading && index && index.latestSuccessJobId == null"
      type="warning"
      show-icon
      :closable="false"
      style="margin-bottom: 12px"
      title="该快照尚未建立可用索引，无法创建调查任务。"
    >
      <template #default>
        <div style="margin-top: 6px">
          <el-button size="small" type="primary" @click="goIndex">去建立索引</el-button>
        </div>
      </template>
    </el-alert>

    <el-card shadow="never" style="margin-bottom: 16px">
      <template #header>
        <div class="card-head">
          <span class="section-title">创建调查任务</span>
          <span v-if="index && index.latestSuccessJobId != null" class="hint-inline">
            当前可用索引版本 #{{ index.latestSuccessJobId }}
          </span>
        </div>
      </template>

      <el-alert
        v-if="createError"
        :title="createError"
        type="error"
        show-icon
        :closable="false"
        style="margin-bottom: 12px"
      />

      <el-input
        v-model="question"
        type="textarea"
        :rows="4"
        maxlength="2000"
        show-word-limit
        placeholder="描述要调查的缺陷或问题（最多 2000 字符）。例如：为什么私有仓库和不存在的仓库都返回 NOT_FOUND？"
        :disabled="creating || !hasUsableIndex"
      />
      <div class="create-row">
        <el-button
          type="primary"
          :loading="creating"
          :disabled="!hasUsableIndex || creating"
          @click="handleCreate"
        >
          开始调查
        </el-button>
        <span class="hint-inline">
          Agent 只读调用索引与源码工具，受最大思考轮数与总时长预算约束（创建后见任务详情）；不生成 Patch、不执行命令。
        </span>
      </div>
    </el-card>

    <el-card shadow="never" style="margin-bottom: 16px">
      <template #header>
        <div class="card-head">
          <span class="section-title">任务列表</span>
          <el-button size="small" :loading="tasksLoading" @click="loadTasks">刷新列表</el-button>
        </div>
      </template>

      <el-alert
        v-if="tasksError"
        :title="tasksError"
        type="error"
        show-icon
        :closable="false"
        style="margin-bottom: 12px"
      >
        <template #default>
          <el-button size="small" style="margin-top: 6px" @click="loadTasks">重试</el-button>
        </template>
      </el-alert>

      <el-table
        v-loading="tasksLoading"
        :data="tasks"
        border
        stripe
        :row-class-name="rowClassName"
        @row-click="handleRowClick"
      >
        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column label="状态" width="150">
          <template #default="{ row }">
            <el-tag :type="statusType(row.status)" size="small">{{ row.status }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="question" label="问题" min-width="260" show-overflow-tooltip />
        <el-table-column label="轮数 / 步数" width="110">
          <template #default="{ row }">{{ row.llmRounds }} / {{ row.stepCount }}</template>
        </el-table-column>
        <el-table-column label="工具 / 重复拦截" width="130">
          <template #default="{ row }">{{ row.toolCallCount }} / {{ row.duplicateCallCount }}</template>
        </el-table-column>
        <el-table-column label="耗时" width="130">
          <template #default="{ row }">{{ formatDuration(row.durationMs) }}</template>
        </el-table-column>
        <el-table-column prop="modelName" label="模型" width="120" />
        <el-table-column prop="createdAt" label="创建时间" width="170" />
        <el-table-column label="错误" min-width="200" show-overflow-tooltip>
          <template #default="{ row }">
            <span v-if="row.errorCode" class="mono">{{ row.errorCode }} - {{ row.errorMessage }}</span>
            <span v-else>-</span>
          </template>
        </el-table-column>
      </el-table>
      <div v-if="!tasksLoading && tasks.length === 0" class="empty-hint">暂无调查任务</div>
    </el-card>

    <el-alert
      v-if="detailError"
      :title="detailError"
      type="error"
      show-icon
      :closable="false"
      style="margin-bottom: 12px"
    >
      <template #default>
        <el-button size="small" style="margin-top: 6px" @click="retryDetail">重试</el-button>
      </template>
    </el-alert>

    <template v-if="taskDetail">
      <el-card shadow="never" style="margin-bottom: 16px">
        <template #header>
          <div class="card-head">
            <span class="section-title">
              任务 #{{ taskDetail.id }}
              <el-tag :type="statusType(taskDetail.status)" style="margin-left: 8px">
                {{ taskDetail.status }}
              </el-tag>
              <span v-if="isActive(taskDetail.status)" class="polling-hint">轮询中…</span>
            </span>
            <el-button size="small" :loading="pollingRequest" @click="pollOnce">立即刷新</el-button>
          </div>
        </template>

        <el-alert
          v-if="taskDetail.status === 'FAILED' || taskDetail.status === 'BUDGET_EXCEEDED'"
          type="error"
          show-icon
          :closable="false"
          style="margin-bottom: 12px"
          :title="`${taskDetail.status}：${taskDetail.errorCode ?? ''} - ${taskDetail.errorMessage ?? ''}`"
          :description="taskDetail.status === 'BUDGET_EXCEEDED'
            ? '预算耗尽后保留已记录的步骤与证据，不生成结论报告。'
            : '任务未生成结论报告，已记录的步骤仍保留可查。'"
        />

        <el-descriptions :column="4" border size="small">
          <el-descriptions-item label="任务 ID">{{ taskDetail.id }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag :type="statusType(taskDetail.status)">{{ taskDetail.status }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="模型">{{ taskDetail.modelName }}</el-descriptions-item>
          <el-descriptions-item label="索引版本">
            {{ taskDetail.indexJobId != null ? '#' + taskDetail.indexJobId : '-' }}
          </el-descriptions-item>

          <el-descriptions-item label="LLM 轮数 / 步数">
            {{ taskDetail.llmRounds }} / {{ taskDetail.stepCount }}
          </el-descriptions-item>
          <el-descriptions-item label="工具调用 / 重复拦截">
            {{ taskDetail.toolCallCount }} / {{ taskDetail.duplicateCallCount }}
          </el-descriptions-item>
          <el-descriptions-item label="耗时">{{ formatDuration(taskDetail.durationMs) }}</el-descriptions-item>
          <el-descriptions-item label="预算">
            {{ taskDetail.maxSteps }} 轮 / {{ taskDetail.maxDurationSeconds }} 秒
          </el-descriptions-item>

          <el-descriptions-item label="开始时间">{{ taskDetail.startedAt ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="结束时间">{{ taskDetail.finishedAt ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="错误码">{{ taskDetail.errorCode ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="错误信息">{{ taskDetail.errorMessage ?? '-' }}</el-descriptions-item>

          <el-descriptions-item label="问题描述" :span="4">
            <span class="pre-wrap">{{ taskDetail.question }}</span>
          </el-descriptions-item>
        </el-descriptions>
      </el-card>

      <el-card shadow="never" style="margin-bottom: 16px">
        <template #header>
          <div class="card-head">
            <span class="section-title">步骤时间线（{{ steps.length }}）</span>
          </div>
        </template>

        <div v-if="steps.length === 0" class="empty-hint">
          {{ isActive(taskDetail.status) ? '任务排队或执行中，等待步骤…' : '暂无步骤记录' }}
        </div>

        <el-timeline v-else>
          <el-timeline-item
            v-for="step in steps"
            :key="step.seq"
            :timestamp="`#${step.seq} · ${step.createdAt ?? ''}`"
            placement="top"
            :type="timelineType(step.stepType)"
          >
            <div class="step-card">
              <div class="step-head">
                <el-tag :type="stepTypeTag(step.stepType)" size="small">
                  {{ stepTypeLabel(step.stepType) }}
                </el-tag>
                <span v-if="step.toolName" class="mono step-tool" :title="step.toolName">
                  {{ toolDisplayName(step.toolName) }}
                </span>
                <el-tag v-if="step.resultStatus" :type="resultStatusTag(step.resultStatus)" size="small">
                  {{ step.resultStatus }}
                </el-tag>
                <span v-if="step.durationMs != null" class="step-duration">
                  {{ formatDuration(step.durationMs) }}
                </span>
              </div>

              <pre v-if="step.toolArgs" class="mono step-block">{{ prettyJson(step.toolArgs) }}</pre>
              <div v-if="step.resultSummary" class="step-summary">{{ step.resultSummary }}</div>

              <div v-if="step.evidenceRefs && step.evidenceRefs.length > 0" class="evidence-links">
                <span class="evidence-label">证据引用：</span>
                <el-button
                  v-for="(ref, idx) in step.evidenceRefs"
                  :key="idx"
                  size="small"
                  text
                  type="primary"
                  @click="openEvidence(ref.file, ref.startLine ?? 1, ref.endLine)"
                >
                  {{ ref.file }}:{{ ref.startLine ?? '?' }}-{{ ref.endLine ?? '?' }}
                  <span v-if="ref.resolutionStatus === 'UNRESOLVED'" class="unresolved-inline">
                    （UNRESOLVED 未解析）
                  </span>
                </el-button>
              </div>
            </div>
          </el-timeline-item>
        </el-timeline>
      </el-card>

      <el-card v-if="taskDetail.report" shadow="never" style="margin-bottom: 16px">
        <template #header>
          <div class="card-head">
            <span class="section-title">诊断报告</span>
            <span class="report-meta">
              置信度
              <el-tag :type="confidenceTag(taskDetail.report.confidence)" style="margin-left: 4px">
                {{ taskDetail.report.confidence }}
              </el-tag>
              <span class="hint-inline" style="margin-left: 12px">
                证据校验：提交 {{ taskDetail.report.evidenceSummary.submitted }}，有效
                {{ taskDetail.report.evidenceSummary.valid }}，剔除
                {{ taskDetail.report.evidenceSummary.rejected }}；未解析调用边证据
                {{ taskDetail.report.unresolvedEvidenceCount }} 条
              </span>
            </span>
          </div>
        </template>

        <el-alert
          v-if="taskDetail.report.confidenceAdjusted"
          type="warning"
          show-icon
          :closable="false"
          style="margin-bottom: 12px"
          title="有效证据为 0，置信度已由代码强制降为 LOW（含根因假设置信度）。"
        />

        <el-alert
          v-for="(warning, idx) in taskDetail.report.warnings"
          :key="idx"
          type="warning"
          show-icon
          :closable="false"
          style="margin-bottom: 8px"
          :title="warning"
        />

        <h3 class="report-h">问题复述</h3>
        <div class="report-text">{{ taskDetail.report.problemRestatement }}</div>

        <h3 class="report-h">根因假设</h3>
        <ul class="report-list">
          <li v-for="(hyp, idx) in taskDetail.report.rootCauseHypotheses" :key="idx">
            <el-tag :type="confidenceTag(hyp.confidence)" size="small" style="margin-right: 6px">
              {{ hyp.confidence }}
            </el-tag>
            <span class="report-text">{{ hyp.hypothesis }}</span>
          </li>
        </ul>

        <h3 class="report-h">证据列表（{{ taskDetail.report.evidence.length }}）</h3>
        <el-alert
          v-if="taskDetail.report.evidence.length === 0"
          type="info"
          show-icon
          :closable="false"
          title="没有通过校验的有效证据。"
        />
        <div
          v-for="(item, idx) in taskDetail.report.evidence"
          :key="idx"
          class="report-evidence"
        >
          <div class="evidence-head">
            <el-button size="small" type="primary" plain
              @click="openEvidence(item.file, item.startLine, item.endLine)">
              {{ item.file }}:{{ item.startLine }}-{{ item.endLine }}
            </el-button>
            <el-tag v-if="item.unresolved || (item.unresolvedCallEdges && item.unresolvedCallEdges.length > 0)"
              type="warning" size="small">
              含未解析调用边（UNRESOLVED），不能作为确定调用关系
            </el-tag>
          </div>
          <div class="report-text evidence-note">{{ item.note }}</div>
          <div v-if="item.callEdge" class="evidence-edge">
            引用的调用边：第 {{ item.callEdge.callLine }} 行
            <span class="mono">{{ item.callEdge.caller ?? '?' }} → {{ item.callEdge.callee }}</span>
            · 解析状态
            <el-tag
              :type="item.callEdge.resolution === 'RESOLVED' ? 'success' : 'warning'"
              size="small"
              style="margin-left: 4px"
            >
              {{ item.callEdge.resolution ?? '未声明' }}
            </el-tag>
            <span v-if="item.callEdge.resolution !== 'RESOLVED'" class="unresolved-inline">
              未解析，不得视为确定调用关系
            </span>
          </div>
          <div
            v-if="item.unresolvedCallEdges && item.unresolvedCallEdges.length > 0"
            class="evidence-edge unresolved-block"
          >
            行范围内未解析调用边：
            <span v-for="(edge, eIdx) in item.unresolvedCallEdges" :key="eIdx" class="unresolved-item">
              第 {{ edge.callLine }} 行 {{ edge.calleeName }}（UNRESOLVED）
            </span>
          </div>
        </div>

        <h3 class="report-h">影响范围</h3>
        <div class="report-text">{{ taskDetail.report.impactScope }}</div>

        <h3 class="report-h">修复方向建议</h3>
        <ul class="report-list">
          <li v-for="(suggestion, idx) in taskDetail.report.fixSuggestions" :key="idx">
            <span class="report-text">{{ suggestion }}</span>
          </li>
        </ul>

        <h3 class="report-h">不确定性说明</h3>
        <ul v-if="taskDetail.report.uncertainties.length > 0" class="report-list">
          <li v-for="(uncertainty, idx) in taskDetail.report.uncertainties" :key="idx">
            <span class="report-text">{{ uncertainty }}</span>
          </li>
        </ul>
        <div v-else class="report-text">-</div>

        <template v-if="taskDetail.report.rejectedEvidence.length > 0">
          <h3 class="report-h">被剔除的证据（{{ taskDetail.report.rejectedEvidence.length }}）</h3>
          <div
            v-for="(item, idx) in taskDetail.report.rejectedEvidence"
            :key="idx"
            class="report-evidence rejected"
          >
            <div class="mono">
              {{ item.file ?? '（无文件名）' }}:{{ item.startLine ?? '?' }}-{{ item.endLine ?? '?' }}
            </div>
            <div v-if="item.note" class="report-text evidence-note">{{ item.note }}</div>
            <div v-for="(reason, rIdx) in item.reasons" :key="rIdx" class="reject-reason">
              {{ reason }}
            </div>
          </div>
        </template>
      </el-card>
    </template>

    <el-drawer
      v-model="sourceVisible"
      size="72%"
      :title="`源码证据 · ${sourcePath}${sourceEndLine ? ':' + sourceStartLine + '-' + sourceEndLine : ''}`"
      destroy-on-close
    >
      <SourceViewer
        v-if="sourceVisible && sourcePath"
        :snapshot-id="snapshotId"
        :path="sourcePath"
        :start-line="sourceStartLine"
        :highlight-line="sourceHighlightLine"
      />
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  createInvestigation,
  getInvestigation,
  getInvestigationSteps,
  listInvestigations
} from '../api/investigations'
import { getSnapshotIndex } from '../api/repositories'
import type {
  IndexJobView,
  InvestigationStepType,
  InvestigationStepView,
  InvestigationSummaryView,
  InvestigationTaskView
} from '../api/types'
import { errorText, formatDuration, statusType } from '../utils/format'
import SourceViewer from '../components/SourceViewer.vue'

const route = useRoute()
const router = useRouter()
const snapshotId = Number(route.params.id)

const index = ref<IndexJobView | null>(null)
const indexLoading = ref(false)
const indexError = ref('')

const question = ref('')
const creating = ref(false)
const createError = ref('')

const tasks = ref<InvestigationSummaryView[]>([])
const tasksLoading = ref(false)
const tasksError = ref('')

const selectedTaskId = ref<number | null>(null)
const taskDetail = ref<InvestigationTaskView | null>(null)
const steps = ref<InvestigationStepView[]>([])
const detailError = ref('')
const pollingRequest = ref(false)
let pollTimer: number | null = null

const sourceVisible = ref(false)
const sourcePath = ref('')
const sourceStartLine = ref(1)
const sourceHighlightLine = ref<number | null>(null)
const sourceEndLine = ref<number | null>(null)

const hasUsableIndex = computed(() => index.value !== null && index.value.latestSuccessJobId != null)

function isActive(status: string | null | undefined): boolean {
  return status === 'PENDING' || status === 'INVESTIGATING'
}

async function loadIndexInfo() {
  indexLoading.value = true
  indexError.value = ''
  try {
    index.value = await getSnapshotIndex(snapshotId)
  } catch (e) {
    indexError.value = `加载快照索引状态失败：${errorText(e)}`
  } finally {
    indexLoading.value = false
  }
}

async function loadTasks() {
  tasksLoading.value = true
  tasksError.value = ''
  try {
    tasks.value = await listInvestigations(snapshotId)
  } catch (e) {
    tasksError.value = `加载调查任务列表失败：${errorText(e)}`
  } finally {
    tasksLoading.value = false
  }
}

async function refreshTaskSummaryOnly() {
  try {
    tasks.value = await listInvestigations(snapshotId)
  } catch {
    // keep the previously loaded list; the detail panel still shows the terminal state
  }
}

async function handleCreate() {
  const trimmed = question.value.trim()
  if (!trimmed) {
    ElMessage.warning('请输入问题描述')
    return
  }
  if (trimmed.length > 2000) {
    ElMessage.warning('问题描述不能超过 2000 字符')
    return
  }
  creating.value = true
  createError.value = ''
  try {
    const created = await createInvestigation(snapshotId, trimmed)
    question.value = ''
    await loadTasks()
    await selectTask(created.id)
  } catch (e) {
    createError.value = `创建调查任务失败：${errorText(e)}`
    ElMessage.error(createError.value)
  } finally {
    creating.value = false
  }
}

function handleRowClick(row: InvestigationSummaryView) {
  void selectTask(row.id)
}

function rowClassName({ row }: { row: InvestigationSummaryView }) {
  return row.id === selectedTaskId.value ? 'selected-row' : ''
}

async function selectTask(taskId: number) {
  stopPolling()
  selectedTaskId.value = taskId
  detailError.value = ''
  taskDetail.value = null
  steps.value = []
  pollingRequest.value = false
  try {
    const detail = await getInvestigation(taskId)
    if (selectedTaskId.value !== taskId) {
      return
    }
    taskDetail.value = detail
    const initialSteps = await getInvestigationSteps(taskId, 0)
    if (selectedTaskId.value !== taskId) {
      return
    }
    steps.value = mergeSteps([], initialSteps)
    if (isActive(detail.status)) {
      startPolling()
    }
  } catch (e) {
    if (selectedTaskId.value === taskId) {
      detailError.value = `加载调查任务失败：${errorText(e)}`
    }
  }
}

function mergeSteps(current: InvestigationStepView[], incoming: InvestigationStepView[]): InvestigationStepView[] {
  if (incoming.length === 0) {
    return current
  }
  const seen = new Set(current.map((s) => s.seq))
  const merged = [...current]
  for (const step of incoming) {
    if (!seen.has(step.seq)) {
      seen.add(step.seq)
      merged.push(step)
    }
  }
  merged.sort((a, b) => a.seq - b.seq)
  return merged
}

function startPolling() {
  stopPolling()
  pollTimer = window.setInterval(() => {
    void pollOnce()
  }, 1000)
}

function stopPolling() {
  if (pollTimer !== null) {
    window.clearInterval(pollTimer)
    pollTimer = null
  }
}

async function pollOnce() {
  const taskId = selectedTaskId.value
  if (taskId === null || pollingRequest.value) {
    return
  }
  pollingRequest.value = true
  try {
    const detail = await getInvestigation(taskId)
    if (selectedTaskId.value !== taskId) {
      return
    }
    taskDetail.value = detail
    const afterSeq = steps.value.length > 0 ? steps.value[steps.value.length - 1].seq : 0
    const newSteps = await getInvestigationSteps(taskId, afterSeq)
    if (selectedTaskId.value !== taskId) {
      return
    }
    steps.value = mergeSteps(steps.value, newSteps)
    detailError.value = ''
    if (!isActive(detail.status)) {
      stopPolling()
      await refreshTaskSummaryOnly()
      if (detail.status === 'CONCLUDED') {
        ElMessage.success('调查任务已完成')
      } else if (detail.status === 'BUDGET_EXCEEDED') {
        ElMessage.warning('调查任务触发预算上限，未生成结论')
      } else if (detail.status === 'FAILED') {
        ElMessage.error(`调查任务失败：${detail.errorCode ?? ''} - ${detail.errorMessage ?? ''}`)
      }
    }
  } catch (e) {
    if (selectedTaskId.value === taskId) {
      detailError.value = `轮询调查任务失败：${errorText(e)}`
    }
  } finally {
    pollingRequest.value = false
  }
}

function retryDetail() {
  if (selectedTaskId.value !== null) {
    void selectTask(selectedTaskId.value)
  }
}

function openEvidence(file: string, startLine: number, endLine?: number | null) {
  sourcePath.value = file
  sourceStartLine.value = Math.max(1, startLine)
  sourceHighlightLine.value = Math.max(1, startLine)
  sourceEndLine.value = endLine ?? null
  sourceVisible.value = true
}

function prettyJson(text: string | null): string {
  if (!text) {
    return ''
  }
  try {
    return JSON.stringify(JSON.parse(text), null, 2)
  } catch {
    return text
  }
}

function toolDisplayName(name: string): string {
  const labels: Record<string, string> = {
    search_code_content: '源码内容搜索',
    search_keyword: '关键词搜索',
    find_symbol_definitions: '符号定义',
    get_source: '读取源码',
    get_callers: '调用方',
    get_callees: '被调用方',
    list_files: '文件列表'
  }
  return labels[name] ? `${labels[name]} · ${name}` : name
}

function stepTypeLabel(type: InvestigationStepType): string {
  switch (type) {
    case 'THOUGHT':
      return 'LLM 思考'
    case 'TOOL_CALL':
      return '工具调用'
    case 'TOOL_RESULT':
      return '工具结果'
    case 'CONCLUSION':
      return '结论'
    default:
      return type
  }
}

function stepTypeTag(type: InvestigationStepType): 'info' | 'primary' | 'success' | 'warning' {
  switch (type) {
    case 'THOUGHT':
      return 'info'
    case 'TOOL_CALL':
      return 'primary'
    case 'TOOL_RESULT':
      return 'warning'
    case 'CONCLUSION':
      return 'success'
    default:
      return 'info'
  }
}

function timelineType(type: InvestigationStepType): 'primary' | 'success' | 'warning' | 'info' {
  switch (type) {
    case 'CONCLUSION':
      return 'success'
    case 'TOOL_CALL':
      return 'primary'
    case 'TOOL_RESULT':
      return 'warning'
    default:
      return 'info'
  }
}

function resultStatusTag(status: string): 'success' | 'danger' | 'warning' | 'info' {
  switch (status) {
    case 'OK':
      return 'success'
    case 'ERROR':
      return 'danger'
    case 'DUPLICATE_CALL':
    case 'TOO_MANY_TOOL_CALLS':
      return 'warning'
    default:
      return 'info'
  }
}

function confidenceTag(confidence: string): 'success' | 'warning' | 'danger' {
  switch (confidence) {
    case 'HIGH':
      return 'success'
    case 'MEDIUM':
      return 'warning'
    default:
      return 'danger'
  }
}

function goBack() {
  if (window.history.length > 1) {
    router.back()
  } else {
    router.push('/')
  }
}

function goTree() {
  router.push(`/snapshots/${snapshotId}/tree`)
}

function goIndex() {
  router.push(`/snapshots/${snapshotId}/index`)
}

onMounted(async () => {
  await Promise.all([loadIndexInfo(), loadTasks()])
  if (selectedTaskId.value === null && tasks.value.length > 0) {
    await selectTask(tasks.value[0].id)
  }
})

onBeforeUnmount(() => {
  stopPolling()
})
</script>

<style scoped>
.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.section-title {
  font-size: 15px;
  font-weight: 600;
}

.hint-inline {
  font-size: 12px;
  color: #909399;
}

.create-row {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 10px;
  flex-wrap: wrap;
}

.empty-hint {
  color: #909399;
  font-size: 13px;
  padding: 8px 0;
}

.preview-json {
  margin: 0;
}

.step-card {
  border: 1px solid #ebeef5;
  border-radius: 6px;
  padding: 10px 12px;
  background: #fff;
}

.step-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 6px;
}

.step-tool {
  font-weight: 600;
}

.step-duration {
  font-size: 12px;
  color: #909399;
}

.step-block {
  margin: 6px 0;
  padding: 8px;
  background: #f5f7fa;
  border-radius: 4px;
  font-size: 12px;
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 220px;
  overflow: auto;
}

.step-summary {
  font-size: 13px;
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.5;
  max-height: 260px;
  overflow: auto;
}

.evidence-links {
  margin-top: 8px;
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.evidence-label {
  font-size: 12px;
  color: #909399;
}

.unresolved-inline {
  color: #e6a23c;
  font-size: 12px;
}

.polling-hint {
  font-size: 12px;
  color: #e6a23c;
  margin-left: 8px;
  font-weight: normal;
}

.report-h {
  margin: 16px 0 8px;
  font-size: 14px;
  font-weight: 600;
}

.report-text {
  font-size: 13px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
}

.report-list {
  margin: 0;
  padding-left: 20px;
  font-size: 13px;
  line-height: 1.7;
}

.report-evidence {
  border: 1px solid #ebeef5;
  border-radius: 6px;
  padding: 10px;
  margin-bottom: 8px;
}

.report-evidence.rejected {
  border-color: #f3d19e;
  background: #fdf6ec;
}

.evidence-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.evidence-note {
  margin-top: 6px;
}

.evidence-edge {
  margin-top: 6px;
  font-size: 12px;
  color: #606266;
}

.unresolved-block {
  color: #b88230;
}

.unresolved-item {
  margin-right: 10px;
}

.reject-reason {
  margin-top: 4px;
  font-size: 12px;
  color: #b88230;
}

.report-meta {
  font-size: 12px;
  color: #606266;
}

:deep(.selected-row) {
  background-color: #eef5ff !important;
}
</style>
