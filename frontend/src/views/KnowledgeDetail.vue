<template>
  <div>
    <div class="toolbar">
      <el-button @click="router.push('/knowledge')">返回知识库</el-button>
      <h2 class="page-title" style="margin: 0">
        {{ entry ? `知识 #${entry.id} · ${entry.title}` : '知识详情' }}
      </h2>
      <el-tag v-if="entry" :type="knowledgeStatusTag(entry.status)" size="small">
        {{ knowledgeStatusLabel(entry.status) }}
      </el-tag>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </div>

    <el-alert v-if="loadError" type="error" show-icon :closable="false" style="margin-bottom: 12px">
      <template #title>
        <span>{{ loadError }}</span>
        <el-button size="small" type="danger" plain style="margin-left: 12px" @click="load">重试</el-button>
      </template>
    </el-alert>

    <template v-if="!loadError && entry">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        style="margin-bottom: 12px"
        title="知识仅作历史参考，不会注入调查上下文，也不能替代本次调查的代码证据。操作人/编辑人/发布人为本地标识，并非登录认证身份。"
      />
      <el-alert
        v-if="entry.redactionApplied"
        type="warning"
        :closable="false"
        show-icon
        style="margin-bottom: 12px"
        title="该条目在生成或编辑时检测到敏感凭证并已脱敏处理（原文未保存）；发布前请人工复核内容。"
      />

      <el-card shadow="never" style="margin-bottom: 16px">
        <template #header>
          <span class="section-title">来源与关联对象</span>
        </template>
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="来源工单">
            <el-link type="primary" @click="router.push(`/tickets/${entry.sourceTicketId}`)">
              {{ entry.sourceTicketNo ?? `#${entry.sourceTicketId}` }}
            </el-link>
          </el-descriptions-item>
          <el-descriptions-item label="仓库">{{ entry.repositoryFullName ?? `#${entry.repositoryId}` }}</el-descriptions-item>
          <el-descriptions-item label="错误指纹">
            <span class="mono">{{ entry.errorFingerprint ?? '未生成（NULL）' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="来源调查任务">{{ entry.sourceTaskId ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="关联补丁建议">{{ entry.patchSuggestionId ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="关联沙箱验证">{{ entry.patchValidationId ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="编辑人（本地标识）">{{ entry.editedBy ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="发布人（本地标识）">{{ entry.publishedBy ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="发布时间">{{ entry.publishedAt ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="版本 / 时间">
            v{{ entry.lockVersion }} · 更新 {{ entry.updatedAt }}
          </el-descriptions-item>
        </el-descriptions>

        <div class="section-title" style="margin: 12px 0 6px">
          关联引用（knowledge_ref，共 {{ entry.refs.length }} 条）
        </div>
        <el-table v-if="entry.refs.length > 0" :data="entry.refs" border size="small">
          <el-table-column label="类型" width="180">
            <template #default="{ row }">{{ refTypeLabel(row.refType) }}（{{ row.refType }}）</template>
          </el-table-column>
          <el-table-column prop="refId" label="引用 ID" width="110" />
          <el-table-column prop="refLabel" label="快照说明（已脱敏）" min-width="260" show-overflow-tooltip />
          <el-table-column prop="sortOrder" label="排序" width="80" />
        </el-table>
        <div v-else class="hint-inline">暂无关联引用</div>
      </el-card>

      <el-card shadow="never" style="margin-bottom: 16px">
        <template #header>
          <div class="card-head">
            <span class="section-title">知识内容</span>
            <span v-if="entry.status === 'PUBLISHED'" class="hint-inline">已发布知识只读，不可再直接编辑</span>
          </div>
        </template>

        <div v-if="entry.status === 'DRAFT'" class="operator-row">
          <span class="operator-label">本地操作者标识</span>
          <el-input
            v-model="operator"
            placeholder="填写本地操作者标识（如 taylor），非登录认证"
            style="width: 280px"
            maxlength="64"
          />
        </div>
        <div v-else class="operator-row">
          <span class="operator-label">本地操作者标识</span>
          <span class="hint-inline">发布后只读；当前发布人：{{ entry.publishedBy ?? '-' }}</span>
        </div>

        <el-form label-width="110px" style="margin-top: 12px">
          <el-form-item label="标题" required>
            <el-input
              v-model="form.title"
              maxlength="200"
              show-word-limit
              :disabled="entry.status !== 'DRAFT'"
              placeholder="知识标题（最多 200 字符，入库前脱敏）"
            />
          </el-form-item>
          <el-form-item label="根因摘要" required>
            <el-input
              v-model="form.rootCause"
              type="textarea"
              :rows="5"
              maxlength="4000"
              show-word-limit
              :disabled="entry.status !== 'DRAFT'"
              placeholder="根因摘要（最多 4000 字符，入库前脱敏；不要粘贴未脱敏密钥或完整敏感堆栈）"
            />
          </el-form-item>
          <el-form-item label="修复摘要" required>
            <el-input
              v-model="form.fixSummary"
              type="textarea"
              :rows="5"
              maxlength="4000"
              show-word-limit
              :disabled="entry.status !== 'DRAFT'"
              placeholder="修复摘要（最多 4000 字符，入库前脱敏）"
            />
          </el-form-item>
          <el-form-item label="验证结论" required>
            <el-input
              v-model="form.verificationSummary"
              type="textarea"
              :rows="5"
              maxlength="4000"
              show-word-limit
              :disabled="entry.status !== 'DRAFT'"
              placeholder="验证结论（最多 4000 字符，入库前脱敏）"
            />
          </el-form-item>
        </el-form>

        <div v-if="entry.status === 'DRAFT'" class="toolbar" style="margin-bottom: 0">
          <el-button type="primary" :loading="saving" @click="saveDraft">保存草稿</el-button>
          <el-button type="success" :loading="publishing" @click="publish">发布知识</el-button>
          <span class="hint-inline">发布后该条知识才会出现在相似推荐与公开检索中；仅作参考，不作为调查证据。</span>
        </div>
      </el-card>
    </template>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  getKnowledgeEntry,
  publishKnowledgeEntry,
  updateKnowledgeEntry
} from '../api/knowledge'
import type { KnowledgeEntryView } from '../api/types'
import { errorText } from '../utils/format'
import { knowledgeStatusLabel, knowledgeStatusTag, refTypeLabel } from '../utils/knowledge'

const route = useRoute()
const router = useRouter()

const entry = ref<KnowledgeEntryView | null>(null)
const loading = ref(false)
const loadError = ref('')
const saving = ref(false)
const publishing = ref(false)
const operator = ref(localStorage.getItem('repopilot.operator') ?? '')
const form = reactive({
  title: '',
  rootCause: '',
  fixSummary: '',
  verificationSummary: ''
})

function fillForm(e: KnowledgeEntryView) {
  form.title = e.title
  form.rootCause = e.rootCause
  form.fixSummary = e.fixSummary
  form.verificationSummary = e.verificationSummary
}

async function load() {
  const id = Number(route.params.id)
  if (!Number.isFinite(id) || id <= 0) {
    loadError.value = '知识条目 ID 不合法'
    entry.value = null
    return
  }
  loading.value = true
  loadError.value = ''
  try {
    const result = await getKnowledgeEntry(id)
    if (id !== Number(route.params.id)) return
    entry.value = result
    fillForm(result)
  } catch (e) {
    entry.value = null
    loadError.value = `加载知识详情失败：${errorText(e)}`
  } finally {
    loading.value = false
  }
}

function requireOperator(): string | null {
  const value = operator.value.trim()
  if (!value) {
    ElMessage.warning('请先填写本地操作者标识')
    return null
  }
  localStorage.setItem('repopilot.operator', value)
  return value
}

async function saveDraft() {
  if (!entry.value) return
  const actor = requireOperator()
  if (!actor) return
  saving.value = true
  try {
    const updated = await updateKnowledgeEntry(entry.value.id, {
      title: form.title,
      rootCause: form.rootCause,
      fixSummary: form.fixSummary,
      verificationSummary: form.verificationSummary,
      editedBy: actor,
      lockVersion: entry.value.lockVersion
    })
    entry.value = updated
    fillForm(updated)
    ElMessage.success('草稿已保存')
  } catch (e) {
    ElMessage.error(`保存失败：${errorText(e)}`)
  } finally {
    saving.value = false
  }
}

function hasUnsavedEdits(): boolean {
  if (!entry.value) return false
  return (
    form.title !== entry.value.title ||
    form.rootCause !== entry.value.rootCause ||
    form.fixSummary !== entry.value.fixSummary ||
    form.verificationSummary !== entry.value.verificationSummary
  )
}

async function publish() {
  if (!entry.value) return
  const actor = requireOperator()
  if (!actor) return
  const dirty = hasUnsavedEdits()
  try {
    await ElMessageBox.confirm(
      (dirty ? '当前有未保存的修改，发布前会先自动保存草稿，再以修改后的内容发布。' : '') +
        `发布后该知识将出现在相似推荐与公开检索中，且不可再直接编辑；发布人记为本地标识「${actor}」（非登录认证），知识仅作参考，不作为调查证据。确认发布？`,
      '确认发布知识',
      { type: 'warning', confirmButtonText: '确认发布', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  publishing.value = true
  try {
    let current = entry.value
    if (dirty) {
      try {
        current = await updateKnowledgeEntry(current.id, {
          title: form.title,
          rootCause: form.rootCause,
          fixSummary: form.fixSummary,
          verificationSummary: form.verificationSummary,
          editedBy: actor,
          lockVersion: current.lockVersion
        })
      } catch (e) {
        ElMessage.error(`保存草稿失败，未发布：${errorText(e)}`)
        return
      }
      entry.value = current
      fillForm(current)
    }
    const updated = await publishKnowledgeEntry(current.id, {
      operator: actor,
      lockVersion: current.lockVersion
    })
    entry.value = updated
    fillForm(updated)
    ElMessage.success('知识已发布')
  } catch (e) {
    ElMessage.error(`发布失败：${errorText(e)}`)
  } finally {
    publishing.value = false
  }
}

onMounted(() => {
  void load()
})

watch(
  () => route.params.id,
  (next, prev) => {
    if (next !== prev) {
      entry.value = null
      loadError.value = ''
      void load()
    }
  }
)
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
  font-weight: 600;
}

.hint-inline {
  color: var(--rp-text-muted);
  font-size: 12px;
}

.mono {
  font-family: Consolas, 'Courier New', monospace;
  font-size: 12px;
  word-break: break-all;
}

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
</style>
