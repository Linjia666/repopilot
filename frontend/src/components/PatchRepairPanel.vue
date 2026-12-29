<template>
  <el-card shadow="never" style="margin-bottom: 16px" id="patch-repair-card">
    <template #header>
      <div class="card-head">
        <div class="rp-repair-title">
          <span class="section-title">补丁自动修复轨迹</span>
          <span class="hint-inline">
            沙箱失败反馈 → 模型重生成 → 最多 {{ data?.maxRounds ?? '…' }} 轮；仅 COMPILE_FAILED / TEST_FAILED /
            NO_VALID_EDITS / PATCH_INVALID 可重试；不自动推进 G2/G3
          </span>
        </div>
        <el-button size="small" :loading="loading" @click="load(false)">刷新</el-button>
      </div>
    </template>

    <el-alert v-if="error" type="error" show-icon :closable="false" style="margin-bottom: 8px">
      <template #title>
        <span>加载/启动自动修复失败：{{ error }}</span>
        <el-button size="small" type="danger" plain style="margin-left: 12px" @click="load(false)">
          重试
        </el-button>
      </template>
    </el-alert>

    <div v-if="loading && !data" class="rp-skeleton">
      <div class="rp-skeleton-bar" style="width: 38%" />
      <div class="rp-skeleton-bar" style="width: 72%" />
      <div class="rp-skeleton-bar" style="width: 56%" />
    </div>

    <template v-else-if="data">
      <div class="rp-repair-summary">
        <span class="rp-tag rp-tag--neutral">工单 {{ data.ticketStatus }}</span>
        <span class="hint-inline">
          最新任务
          <template v-if="data.latestInvestigationTaskId != null">#{{ data.latestInvestigationTaskId }}</template>
          <template v-else>（未关联）</template>
          · 最新补丁
          <template v-if="data.latestPatchSuggestionId != null">
            #{{ data.latestPatchSuggestionId }} v{{ data.latestPatchVersion }}
          </template>
          <template v-else>（无）</template>
          · 验证
          <template v-if="data.latestValidationId != null">
            #{{ data.latestValidationId }}（{{ data.latestValidationStatus ?? '-' }}）
          </template>
          <template v-else>（无）</template>
        </span>
        <el-tag
          v-if="data.latestPatchModelName"
          size="small"
          :type="patchSourceTag(data.latestPatchModelName)"
        >
          {{ patchSourceLabel(data.latestPatchModelName) }}
        </el-tag>
      </div>

      <div class="rp-repair-actions">
        <el-button
          type="primary"
          :loading="starting"
          :disabled="!data.canStart || starting"
          @click="handleStart"
        >
          启动自动修复（最多 {{ data.maxRounds }} 轮）
        </el-button>
        <span v-if="data.startBlockReason" class="rp-repair-block-reason">
          不可启动原因：{{ data.startBlockReason }}
        </span>
      </div>
      <div class="hint-inline" style="margin-bottom: 8px">
        自动修复循环只写入修复轨迹表，不改变工单状态与乐观锁，不写审计日志，不调用 G2/G3；最终 PASSED 后仍须人工在「补丁审核与交付」中走 G2。
        沙箱不可用时直接停止（0 次 LLM 调用），绝不在宿主机执行目标代码；manual-* 补丁拒绝进入自动修复。
      </div>

      <el-alert
        v-if="!data.loop"
        type="info"
        show-icon
        :closable="false"
        title="尚未启动自动修复循环。"
      >
        <template #default>
          当前最新补丁/验证状态：{{ data.latestPatchStatus ?? '-' }} / {{ data.latestValidationStatus ?? '-' }}。
          <template v-if="data.startBlockReason">不可启动原因：{{ data.startBlockReason }}。</template>
        </template>
      </el-alert>

      <template v-else>
        <div class="rp-repair-loop">
          <div class="rp-repair-loop-head">
            <el-tag :type="repairLoopStatusTag(data.loop.status)" size="small">
              {{ repairLoopStatusLabel(data.loop.status) }}（{{ data.loop.status }}）
            </el-tag>
            <span class="mono">循环 #{{ data.loop.id }}</span>
            <span>初始补丁 v{{ data.loop.initialPatchVersion }}</span>
            <span>轮次 {{ data.loop.roundsUsed }} / {{ data.loop.maxRounds }}</span>
            <span v-if="data.loop.finalPatchVersion != null" class="mono">
              最终补丁 v{{ data.loop.finalPatchVersion }}
            </span>
            <span v-if="data.loop.finalValidationId != null" class="mono">
              最终验证 #{{ data.loop.finalValidationId }}
            </span>
          </div>
          <div v-if="data.loop.errorCode || data.loop.errorMessage" class="rp-repair-loop-error">
            <span class="mono">{{ data.loop.errorCode ?? '-' }}</span>
            <span>{{ data.loop.errorMessage ?? '' }}</span>
          </div>
          <el-alert
            v-if="data.loop.status === 'PASSED'"
            type="success"
            show-icon
            :closable="false"
            style="margin-top: 6px"
            title="自动修复已通过最终沙箱验证（PASSED）。循环不会自动批准；请人工走 G2 审核（批准/驳回/返工），无豁免通道。"
          />
          <el-alert
            v-else-if="data.loop.status === 'EXHAUSTED'"
            type="warning"
            show-icon
            :closable="false"
            style="margin-top: 6px"
            title="已达最大自动修复轮次（EXHAUSTED），不会继续自动重试；最新验证仍非 PASSED，不可批准。"
          />
          <el-alert
            v-else-if="data.loop.status === 'FAILED'"
            type="error"
            show-icon
            :closable="false"
            style="margin-top: 6px"
            :title="`自动修复已停止（${data.loop.errorCode ?? 'FAILED'}）：${data.loop.errorMessage ?? '非可修复失败或环境不可用'}`"
          />
          <el-alert
            v-else
            type="info"
            show-icon
            :closable="false"
            style="margin-top: 6px"
            :title="`自动修复运行中，页面每 2 秒自动刷新直至终态；每轮最多 2 次 chat()，循环上限 ${data.maxRounds} 轮。`"
          />
        </div>

        <div v-if="data.rounds.length === 0" class="rp-empty">
          循环已创建，尚未产生修复轮次（等待执行，或启动前沙箱预检失败导致 0 次 LLM 调用）。
        </div>
        <el-timeline v-else class="rp-repair-timeline">
          <el-timeline-item
            v-for="round in data.rounds"
            :key="round.id"
            :timestamp="round.finishedAt || round.createdAt || ''"
            placement="top"
          >
            <div class="rp-repair-round">
              <div class="rp-repair-round-head">
                <strong>第 {{ round.roundNo }} 轮</strong>
                <el-tag :type="repairRoundStatusTag(round.status)" size="small">
                  {{ repairRoundStatusLabel(round.status) }}
                </el-tag>
                <span class="mono">源补丁 v{{ round.sourcePatchVersion }}</span>
                <template v-if="round.generatedPatchVersion != null">
                  <span>→</span>
                  <span class="mono">生成补丁 v{{ round.generatedPatchVersion }}</span>
                </template>
                <el-tag
                  v-if="round.patchModelName"
                  size="small"
                  :type="patchSourceTag(round.patchModelName)"
                >
                  {{ patchSourceLabel(round.patchModelName) }}
                </el-tag>
                <span class="rp-repair-calls">LLM 调用 {{ round.llmCallCount }} 次 chat()</span>
              </div>

              <div v-if="round.feedbackSummary" class="rp-repair-line">
                <span class="rp-repair-label">失败反馈摘要：</span>{{ round.feedbackSummary }}
              </div>
              <div v-if="round.failureStage" class="rp-repair-line">
                <span class="rp-repair-label">失败阶段：</span>{{ repairStageLabel(round.failureStage) }}
              </div>

              <el-collapse v-if="round.feedback" class="rp-repair-collapse">
                <el-collapse-item :title="`查看失败反馈（编译错误 ${round.feedback.compileErrors.length} / 失败用例 ${round.feedback.failedTests.length}）`" :name="`feedback-${round.id}`">
                  <div class="rp-repair-kv">
                    <span>沙箱状态：</span><span class="mono">{{ round.feedback.sandboxStatus ?? '-' }}</span>
                    <span>错误码：</span><span class="mono">{{ round.feedback.errorCode ?? '-' }}</span>
                  </div>
                  <div v-if="round.feedback.errorMessage" class="rp-repair-line">
                    {{ round.feedback.errorMessage }}
                  </div>
                  <div v-if="round.feedback.compileErrors.length" class="rp-repair-sub">
                    <div class="rp-repair-subhead">编译错误</div>
                    <ul class="rp-repair-list">
                      <li v-for="(err, i) in round.feedback.compileErrors" :key="`ce-${i}`">
                        <span class="mono">{{ err.file ?? '-' }}<template v-if="err.line != null">:{{ err.line }}</template></span>
                        {{ err.message }}
                      </li>
                    </ul>
                  </div>
                  <div v-if="round.feedback.failedTests.length" class="rp-repair-sub">
                    <div class="rp-repair-subhead">失败用例</div>
                    <ul class="rp-repair-list">
                      <li v-for="(t, i) in round.feedback.failedTests" :key="`ft-${i}`">
                        <span class="mono">{{ t.classname ?? '-' }}#{{ t.testName ?? '-' }}</span>
                        <span class="rp-tag rp-tag--danger">{{ t.status }}</span>
                        {{ t.message ?? '' }}
                      </li>
                    </ul>
                  </div>
                  <div v-if="round.feedback.baselineCompare" class="rp-repair-sub">
                    <div class="rp-repair-subhead">基线对比</div>
                    <div class="rp-repair-kv">
                      <span>基线验证：</span>
                      <span class="mono">{{ round.feedback.baselineCompare.baselineValidationId ?? '-' }}</span>
                      <span>对比状态：</span><span class="mono">{{ round.feedback.baselineCompare.compareStatus ?? '-' }}</span>
                      <span>新增失败：</span><span>{{ round.feedback.baselineCompare.newFailureCount ?? '-' }}</span>
                      <span>修复失败：</span><span>{{ round.feedback.baselineCompare.fixedFailureCount ?? '-' }}</span>
                      <span>持续失败：</span><span>{{ round.feedback.baselineCompare.unchangedFailureCount ?? '-' }}</span>
                    </div>
                    <div v-if="round.feedback.baselineCompare.compareNote" class="hint-inline">
                      {{ round.feedback.baselineCompare.compareNote }}
                    </div>
                  </div>
                  <div v-if="round.feedback.editRejections.length" class="rp-repair-sub">
                    <div class="rp-repair-subhead">生成阶段被拦截的编辑</div>
                    <ul class="rp-repair-list">
                      <li v-for="(r, i) in round.feedback.editRejections" :key="`er-${i}`">{{ r }}</li>
                    </ul>
                  </div>
                  <div v-if="round.feedback.logExcerpt" class="rp-repair-sub">
                    <div class="rp-repair-subhead">日志摘录（已脱敏、有界）</div>
                    <pre class="rp-code rp-repair-pre">{{ round.feedback.logExcerpt }}</pre>
                  </div>
                </el-collapse-item>
              </el-collapse>

              <el-collapse v-if="round.generatedPatchDiff" class="rp-repair-collapse">
                <el-collapse-item :title="`查看本轮补丁 diff（v${round.generatedPatchVersion}）`" :name="`diff-${round.id}`">
                  <pre class="rp-code rp-repair-pre">{{ round.generatedPatchDiff }}</pre>
                </el-collapse-item>
              </el-collapse>
              <div v-else-if="round.generatedPatchErrorCode" class="rp-repair-line">
                <span class="rp-repair-label">生成失败：</span>
                <span class="mono">{{ round.generatedPatchErrorCode }}</span>
                {{ round.generatedPatchErrorMessage ?? '' }}
              </div>

              <div v-if="round.validationId != null" class="rp-repair-validation">
                <div class="rp-repair-line">
                  <span class="rp-repair-label">沙箱验证：</span>
                  <span class="mono">#{{ round.validationId }}</span>
                  <el-tag size="small" :type="sandboxStatusTag(round.validationStatus)">
                    {{ round.validationStatus ?? '-' }}
                  </el-tag>
                  <span v-if="round.validationErrorCode" class="mono">{{ round.validationErrorCode }}</span>
                  <span v-if="round.validationErrorMessage">{{ round.validationErrorMessage }}</span>
                </div>
                <div v-if="round.testQuality" class="rp-repair-quality">
                  <span class="rp-repair-label">测试质量：</span>
                  <el-tag size="small" :type="round.testQuality.reportStatus === 'AVAILABLE' ? 'success' : 'info'">
                    {{ round.testQuality.reportStatus ?? 'NOT_AVAILABLE' }}
                  </el-tag>
                  <span>{{ round.testQuality.testVerdict ?? 'NOT_AVAILABLE' }}</span>
                  <span>总 {{ round.testQuality.totalCount ?? '-' }}</span>
                  <span>通过 {{ round.testQuality.passedCount ?? '-' }}</span>
                  <span class="rp-repair-fail">失败 {{ round.testQuality.failedCount ?? '-' }}</span>
                  <span>错误 {{ round.testQuality.errorCount ?? '-' }}</span>
                  <span>跳过 {{ round.testQuality.skippedCount ?? '-' }}</span>
                  <template v-if="round.testQuality.compareStatus === 'COMPARED'">
                    <span>基线 #{{ round.testQuality.baselineValidationId ?? '-' }}</span>
                    <span>新增失败 {{ round.testQuality.newFailureCount ?? '-' }}</span>
                    <span>修复失败 {{ round.testQuality.fixedFailureCount ?? '-' }}</span>
                    <span>持续失败 {{ round.testQuality.unchangedFailureCount ?? '-' }}</span>
                  </template>
                </div>
              </div>
              <div v-if="round.errorCode || round.errorMessage" class="rp-repair-line rp-repair-error">
                <span class="mono">{{ round.errorCode ?? '-' }}</span>
                {{ round.errorMessage ?? '' }}
              </div>
            </div>
          </el-timeline-item>
        </el-timeline>
      </template>
    </template>
  </el-card>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { getPatchRepair, startPatchRepair } from '../api/patchRepair'
import type { PatchRepairTrajectoryView } from '../api/types'
import {
  patchSourceLabel,
  patchSourceTag,
  repairLoopStatusLabel,
  repairLoopStatusTag,
  repairRoundStatusLabel,
  repairRoundStatusTag,
  repairStageLabel
} from '../utils/patchRepair'
import { sandboxStatusTag } from '../utils/patchReview'

const props = defineProps<{ ticketId: number }>()

const data = ref<PatchRepairTrajectoryView | null>(null)
const loading = ref(false)
const starting = ref(false)
const error = ref('')
let pollTimer: ReturnType<typeof setInterval> | undefined
let requestSeq = 0

function stopPoll(): void {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = undefined
  }
}

function managePoll(): void {
  const status = data.value?.loop?.status
  if (status === 'PENDING' || status === 'RUNNING') {
    if (!pollTimer) {
      pollTimer = setInterval(() => {
        void load(true)
      }, 2000)
    }
  } else {
    stopPoll()
  }
}

async function load(silent: boolean): Promise<void> {
  const seq = ++requestSeq
  if (!silent) {
    loading.value = true
  }
  try {
    const result = await getPatchRepair(props.ticketId)
    if (seq !== requestSeq) return
    data.value = result
    error.value = ''
    managePoll()
  } catch (e) {
    if (seq !== requestSeq) return
    error.value = e instanceof Error ? e.message : '自动修复轨迹加载失败'
    stopPoll()
  } finally {
    if (seq === requestSeq && !silent) {
      loading.value = false
    }
  }
}

async function handleStart(): Promise<void> {
  if (!data.value?.canStart || starting.value) return
  starting.value = true
  error.value = ''
  try {
    data.value = await startPatchRepair(props.ticketId)
    ElMessage.success('已启动自动修复循环（最多 ' + data.value.maxRounds + ' 轮）')
    managePoll()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '启动自动修复失败'
    stopPoll()
  } finally {
    starting.value = false
  }
}

onMounted(() => {
  void load(false)
})

watch(
  () => props.ticketId,
  () => {
    stopPoll()
    void load(false)
  }
)

onBeforeUnmount(stopPoll)
</script>

<style scoped>
.rp-repair-title { display: flex; align-items: baseline; gap: var(--rp-space-2); flex-wrap: wrap; }
.rp-repair-summary { display: flex; align-items: center; gap: var(--rp-space-2); flex-wrap: wrap; margin-bottom: var(--rp-space-2); }
.rp-repair-actions { display: flex; align-items: center; gap: var(--rp-space-3); flex-wrap: wrap; margin-bottom: var(--rp-space-2); }
.rp-repair-block-reason { color: var(--rp-warning); font-size: var(--rp-fs-xs); }
.rp-repair-loop { border: 1px solid var(--rp-border); border-radius: var(--rp-radius-sm); background: var(--rp-surface-2); padding: var(--rp-space-3); margin-bottom: var(--rp-space-3); }
.rp-repair-loop-head { display: flex; align-items: center; gap: var(--rp-space-2); flex-wrap: wrap; font-size: var(--rp-fs-xs); }
.rp-repair-loop-error { margin-top: var(--rp-space-1); color: var(--rp-danger); font-size: var(--rp-fs-xs); display: flex; gap: var(--rp-space-2); flex-wrap: wrap; }
.rp-repair-timeline { padding-left: var(--rp-space-1); }
.rp-repair-round { border: 1px solid var(--rp-border); border-radius: var(--rp-radius-sm); background: var(--rp-surface); padding: var(--rp-space-3); }
.rp-repair-round-head { display: flex; align-items: center; gap: var(--rp-space-2); flex-wrap: wrap; font-size: var(--rp-fs-xs); margin-bottom: var(--rp-space-2); }
.rp-repair-calls { margin-left: auto; color: var(--rp-text-muted); }
.rp-repair-line { font-size: var(--rp-fs-xs); line-height: 1.6; margin-bottom: var(--rp-space-1); overflow-wrap: anywhere; }
.rp-repair-label { color: var(--rp-text-2); font-weight: 600; }
.rp-repair-collapse { margin: var(--rp-space-1) 0; }
.rp-repair-sub { margin-top: var(--rp-space-2); }
.rp-repair-subhead { font-size: 12px; font-weight: 600; color: var(--rp-text-2); margin-bottom: var(--rp-space-1); }
.rp-repair-list { margin: 0; padding-left: 18px; font-size: var(--rp-fs-xs); line-height: 1.6; }
.rp-repair-list li { margin-bottom: 2px; overflow-wrap: anywhere; }
.rp-repair-kv { display: flex; gap: var(--rp-space-2); flex-wrap: wrap; font-size: var(--rp-fs-xs); margin-bottom: var(--rp-space-1); }
.rp-repair-pre { max-height: 280px; overflow: auto; }
.rp-repair-validation { margin-top: var(--rp-space-2); padding-top: var(--rp-space-2); border-top: 1px dashed var(--rp-border); }
.rp-repair-quality { display: flex; align-items: center; gap: var(--rp-space-2); flex-wrap: wrap; font-size: var(--rp-fs-xs); }
.rp-repair-fail { color: var(--rp-danger); }
.rp-repair-error { color: var(--rp-danger); }
</style>
