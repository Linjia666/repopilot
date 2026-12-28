<template>
  <div class="tqp-root">
    <div class="tqp-head">
      <span class="tqp-title">测试质量（Surefire 实测）</span>
      <el-button size="small" :loading="loading" @click="load(false)">刷新测试质量</el-button>
      <span class="tqp-hint">
        结论仅来自沙箱实际执行结果与 Surefire XML 报告，LLM 不参与通过/失败判定
      </span>
    </div>

    <el-alert v-if="error" type="error" show-icon :closable="false" class="tqp-block">
      <template #title>
        <span>加载测试质量失败：{{ error }}</span>
        <el-button size="small" type="danger" plain style="margin-left: 12px" @click="load(false)">
          重试
        </el-button>
      </template>
    </el-alert>

    <div v-else-if="loading && !data" class="tqp-hint tqp-block">正在加载测试质量…</div>
    <div v-else-if="!data" class="tqp-hint tqp-block">尚未加载测试质量，请点击「刷新测试质量」。</div>

    <template v-else>
      <div class="tqp-tags tqp-block">
        <el-tag :type="reportStatusTag(data.reportStatus)" size="small">
          {{ reportStatusLabel(data.reportStatus) }}
        </el-tag>
        <el-tag :type="testVerdictTag(data.testVerdict)" size="small">
          {{ testVerdictLabel(data.testVerdict) }}
        </el-tag>
        <span class="tqp-hint">沙箱状态 {{ data.validationStatus }}</span>
        <el-tag v-if="data.coverageStatus === 'NOT_AVAILABLE'" type="info" size="small">
          覆盖率 NOT_AVAILABLE（未采集，不估算）
        </el-tag>
        <el-tag v-else type="success" size="small">
          覆盖率 行 {{ data.lineCoveragePct ?? '-' }}% / 分支 {{ data.branchCoveragePct ?? '-' }}%
        </el-tag>
      </div>

      <el-descriptions :column="4" border size="small" class="tqp-block">
        <el-descriptions-item label="总用例">{{ fmt(data.totalCount) }}</el-descriptions-item>
        <el-descriptions-item label="通过">
          <span class="tqp-pass">{{ fmt(data.passedCount) }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="失败">
          <span class="tqp-fail">{{ fmt(data.failedCount) }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="错误 / 跳过">
          <span class="tqp-fail">{{ fmt(data.errorCount) }}</span>
          /
          <span class="tqp-muted">{{ fmt(data.skippedCount) }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="用例耗时合计" :span="2">
          {{ data.caseDurationMs != null ? `${data.caseDurationMs} ms` : '-' }}
        </el-descriptions-item>
        <el-descriptions-item label="报告文件数">{{ fmt(data.reportFileCount) }}</el-descriptions-item>
        <el-descriptions-item label="关联验证">#{{ data.patchValidationId }}</el-descriptions-item>
      </el-descriptions>

      <el-alert
        v-if="data.reportStatus !== 'AVAILABLE'"
        type="warning"
        show-icon
        :closable="false"
        class="tqp-block"
        :title="`测试质量报告不可用（NOT_AVAILABLE，计数不做 0 填充、不作通过）：${data.reasonCode ?? '-'}`"
        :description="data.reason ?? '未采集到可完整解析的 Surefire 报告。'"
      />
      <el-alert
        v-if="data.parseNote"
        type="info"
        show-icon
        :closable="false"
        class="tqp-block"
        :title="`报告解析说明：${data.parseNote}`"
      />
      <el-alert
        v-if="data.casesTruncated"
        type="warning"
        show-icon
        :closable="false"
        class="tqp-block"
        title="用例明细超出有界落库上限（仅保留前 2000 条明细，上方计数仍按完整解析结果统计；为防漏判不做基线差集）"
      />

      <!-- 基线对比 -->
      <div class="tqp-compare tqp-block">
        <div class="tqp-compare-head">
          <span class="tqp-sub-title">基线对比</span>
          <el-tag :type="data.compareStatus === 'COMPARED' ? 'success' : 'info'" size="small">
            {{ data.compareStatus === 'COMPARED' ? '已对比' : '未对比' }}
          </el-tag>
          <span class="tqp-hint">
            基线验证：
            <template v-if="data.baselineValidationId != null">#{{ data.baselineValidationId }}</template>
            <template v-else>无（未找到自动基线）</template>
          </span>
        </div>
        <div class="tqp-compare-metrics">
          <span>
            新增失败：
            <strong class="tqp-fail">
              {{ data.compareStatus === 'COMPARED' ? fmt(data.newFailureCount) : '-' }}
            </strong>
          </span>
          <span>
            修复失败：
            <strong class="tqp-pass">
              {{ data.compareStatus === 'COMPARED' ? fmt(data.fixedFailureCount) : '-' }}
            </strong>
          </span>
          <span>
            持续失败：
            <strong class="tqp-warn">
              {{ data.compareStatus === 'COMPARED' ? fmt(data.unchangedFailureCount) : '-' }}
            </strong>
          </span>
        </div>
        <div v-if="data.compareNote" class="tqp-hint" style="margin: 4px 0">{{ data.compareNote }}</div>
        <div class="tqp-baseline-form">
          <el-input
            v-model="baselineInput"
            size="small"
            clearable
            placeholder="输入基线验证 ID（留空自动取上一补丁版本）"
            style="width: 300px"
          />
          <el-button size="small" type="primary" plain :loading="baselineBusy" @click="applyBaseline(false)">
            应用基线对比
          </el-button>
          <el-button size="small" text :loading="baselineBusy" @click="applyBaseline(true)">
            恢复自动基线
          </el-button>
        </div>
        <el-alert
          v-if="baselineError"
          type="error"
          show-icon
          :closable="false"
          class="tqp-block"
          style="margin-top: 6px"
          :title="`基线对比失败：${baselineError}`"
        />
      </div>

      <!-- 用例明细 -->
      <template v-if="data.reportStatus === 'AVAILABLE'">
        <div class="tqp-case-bar">
          <el-radio-group v-model="filterMode" size="small">
            <el-radio-button value="ALL">全部（{{ data.cases.length }}）</el-radio-button>
            <el-radio-button value="FAIL">仅失败/错误</el-radio-button>
            <el-radio-button value="NEW">新增失败</el-radio-button>
            <el-radio-button value="FIXED">修复失败</el-radio-button>
          </el-radio-group>
          <span v-if="data.caseListTruncated || data.cases.length >= 500" class="tqp-hint">
            页面最多内嵌展示前 500 条用例
          </span>
        </div>
        <el-table
          v-if="filteredCases.length > 0"
          :data="filteredCases"
          row-key="id"
          border
          size="small"
          class="tqp-table"
        >
          <el-table-column type="expand" width="42">
            <template #default="{ row }">
              <div class="tqp-expand">
                <div v-if="row.failureMessage"><strong>失败摘要：</strong>{{ row.failureMessage }}</div>
                <pre v-if="row.failureDetail" class="tqp-detail">{{ row.failureDetail }}</pre>
                <div v-if="!row.failureMessage && !row.failureDetail" class="tqp-hint">
                  该用例无失败/错误堆栈信息
                </div>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="结果" width="80">
            <template #default="{ row }">
              <el-tag :type="testCaseStatusTag(row.status)" size="small">
                {{ testCaseStatusLabel(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="用例（类名#方法名）" min-width="300">
            <template #default="{ row }">
              <span class="tqp-mono">{{ row.classname ?? row.suiteName ?? '-' }}#{{ row.testName }}</span>
            </template>
          </el-table-column>
          <el-table-column label="耗时" width="90">
            <template #default="{ row }">
              {{ row.durationMs != null ? `${row.durationMs} ms` : '-' }}
            </template>
          </el-table-column>
          <el-table-column label="基线对比标记" width="110">
            <template #default="{ row }">
              <el-tag v-if="row.compareTag && row.compareTag !== 'NONE'" :type="compareTagType(row.compareTag)" size="small">
                {{ compareTagLabel(row.compareTag) }}
              </el-tag>
              <span v-else class="tqp-muted">-</span>
            </template>
          </el-table-column>
          <el-table-column label="失败摘要" min-width="240" show-overflow-tooltip>
            <template #default="{ row }">{{ row.failureMessage ?? '-' }}</template>
          </el-table-column>
        </el-table>
        <div v-else class="tqp-hint tqp-block">当前过滤条件下没有用例记录。</div>
      </template>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  getPatchValidationTestQuality,
  updatePatchValidationBaseline
} from '../api/testQuality'
import type { TestCaseResultView, TestQualitySummaryView } from '../api/types'
import { errorText } from '../utils/format'
import {
  compareTagLabel,
  compareTagType,
  reportStatusLabel,
  reportStatusTag,
  testCaseStatusLabel,
  testCaseStatusTag,
  testVerdictLabel,
  testVerdictTag
} from '../utils/testQuality'

const props = withDefaults(
  defineProps<{
    validationId: number | null
    validationStatus?: string | null
  }>(),
  { validationStatus: null }
)

const loading = ref(false)
const error = ref('')
const data = ref<TestQualitySummaryView | null>(null)
const filterMode = ref<'ALL' | 'FAIL' | 'NEW' | 'FIXED'>('ALL')
const baselineInput = ref('')
const baselineBusy = ref(false)
const baselineError = ref('')
const MAX_SUMMARY_RETRIES = 4
const SUMMARY_RETRY_MS = 2500
let summaryRetryTimer: number | null = null
let summaryRetryCount = 0

function clearSummaryRetry(resetCount = false) {
  if (summaryRetryTimer !== null) {
    window.clearTimeout(summaryRetryTimer)
    summaryRetryTimer = null
  }
  if (resetCount) summaryRetryCount = 0
}

onBeforeUnmount(() => clearSummaryRetry(true))

const filteredCases = computed<TestCaseResultView[]>(() => {
  const rows = data.value?.cases ?? []
  switch (filterMode.value) {
    case 'FAIL':
      return rows.filter((r) => r.status === 'FAILED' || r.status === 'ERROR')
    case 'NEW':
      return rows.filter((r) => r.compareTag === 'NEW_FAILURE')
    case 'FIXED':
      return rows.filter((r) => r.compareTag === 'FIXED_FAILURE')
    default:
      return rows
  }
})

function fmt(v: number | null | undefined): string {
  return v === null || v === undefined ? '-' : String(v)
}

async function load(silent = false) {
  const vid = props.validationId
  if (!silent) clearSummaryRetry()
  if (vid === null) {
    data.value = null
    error.value = ''
    return
  }
  if (!silent) loading.value = true
  try {
    const result = await getPatchValidationTestQuality(vid)
    if (props.validationId !== vid) return
    data.value = result
    error.value = ''
    // Sandbox terminal state is committed before the summary row; id==null means summary not
    // persisted yet. Retry a bounded number of times so a transient gap never sticks forever.
    if (result.id === null && summaryRetryCount < MAX_SUMMARY_RETRIES) {
      summaryRetryCount += 1
      summaryRetryTimer = window.setTimeout(() => {
        summaryRetryTimer = null
        void load(true)
      }, SUMMARY_RETRY_MS)
    } else if (result.id !== null) {
      summaryRetryCount = 0
    }
  } catch (e) {
    if (props.validationId !== vid) return
    data.value = null
    error.value = errorText(e)
  } finally {
    if (!silent && props.validationId === vid) loading.value = false
  }
}

async function applyBaseline(useAuto: boolean) {
  const vid = props.validationId
  if (vid === null || baselineBusy.value) return
  let target: number | null = null
  if (!useAuto) {
    const raw = baselineInput.value.trim()
    if (raw !== '') {
      if (!/^[1-9]\d*$/.test(raw)) {
        baselineError.value = '基线验证 ID 必须为正整数（留空表示自动基线）'
        return
      }
      target = Number(raw)
    }
  }
  baselineBusy.value = true
  baselineError.value = ''
  try {
    const updated = await updatePatchValidationBaseline(vid, target)
    if (props.validationId !== vid) return
    data.value = updated
    baselineInput.value = target !== null ? String(target) : ''
    filterMode.value = 'ALL'
    ElMessage.success('基线对比已更新（基于已存 Surefire 明细，未重跑沙箱）')
  } catch (e) {
    baselineError.value = errorText(e)
    ElMessage.error(`基线对比失败：${errorText(e)}`)
  } finally {
    baselineBusy.value = false
  }
}

watch(
  () => [props.validationId, props.validationStatus] as const,
  (next, prev) => {
    filterMode.value = 'ALL'
    baselineError.value = ''
    clearSummaryRetry(true)
    if (!prev || next[0] !== prev[0]) {
      data.value = null
      baselineInput.value = ''
      baselineBusy.value = false
    }
    void load(false)
  },
  { immediate: true }
)
</script>

<style scoped>
.tqp-root {
  margin-top: 8px;
}
.tqp-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 8px;
}
.tqp-title {
  font-weight: 600;
  font-size: 14px;
}
.tqp-hint {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.tqp-block {
  margin-bottom: 8px;
}
.tqp-tags {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.tqp-pass {
  color: var(--el-color-success);
  font-weight: 600;
}
.tqp-fail {
  color: var(--el-color-danger);
  font-weight: 600;
}
.tqp-warn {
  color: var(--el-color-warning);
  font-weight: 600;
}
.tqp-muted {
  color: var(--el-text-color-secondary);
}
.tqp-compare {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: var(--rp-radius-sm);
  padding: 8px 10px;
  margin-bottom: 10px;
}
.tqp-compare-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 4px;
}
.tqp-sub-title {
  font-weight: 600;
  font-size: 13px;
}
.tqp-compare-metrics {
  display: flex;
  flex-wrap: wrap;
  gap: 20px;
  font-size: 13px;
  margin: 4px 0;
}
.tqp-baseline-form {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 6px;
}
.tqp-case-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  margin-bottom: 6px;
}
.tqp-mono,
.tqp-detail {
  font-family: Consolas, Monaco, monospace;
}
.tqp-detail {
  background: var(--el-fill-color-light);
  padding: 8px;
  border-radius: var(--rp-radius-sm);
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 280px;
  overflow: auto;
  font-size: 12px;
}
</style>
