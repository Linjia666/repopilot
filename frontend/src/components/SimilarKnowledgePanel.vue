<template>
  <el-card shadow="never" style="margin-bottom: 16px" id="similar-knowledge-card">
    <template #header>
      <div class="card-head">
        <span class="section-title">相似历史知识（仅供参考，不作为本次调查证据）</span>
        <el-button size="small" :loading="loading" @click="load">刷新</el-button>
      </div>
    </template>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      style="margin-bottom: 12px"
      title="以下内容来自历史已解决工单沉淀并经人工确认的知识，仅供人工参考；不会注入调查上下文，也不能替代本次调查的代码证据。"
    />

    <el-alert v-if="error" type="error" show-icon :closable="false" style="margin-bottom: 8px">
      <template #title>
        <span>{{ error }}</span>
        <el-button size="small" type="danger" plain style="margin-left: 12px" @click="load">重试</el-button>
      </template>
    </el-alert>

    <div v-if="!error && data" v-loading="loading">
      <div class="query-meta">
        <span>查询指纹：</span>
        <span v-if="data.fingerprintPresent" class="mono">{{ shortFp(data.errorFingerprint) }}</span>
        <el-tag v-else size="small" type="info">未生成（NULL）</el-tag>
        <span class="meta-sep">关键词数：{{ data.keywordCount }}</span>
        <el-tag v-for="kw in data.keywords" :key="kw" size="small" type="info" class="kw-tag">{{ kw }}</el-tag>
      </div>

      <el-alert
        v-if="data.items.length === 0"
        type="warning"
        :closable="false"
        show-icon
        :title="emptyReason"
      />

      <div v-for="item in data.items" :key="item.id" class="similar-item">
        <div class="similar-head">
          <el-link type="primary" class="similar-title" @click="goKnowledge(item.id)">
            {{ item.title }}
          </el-link>
          <el-tag size="small" :type="matchTypeTag(item.matchType)">{{ matchTypeLabel(item.matchType) }}</el-tag>
          <el-tag
            v-for="kw in item.matchedKeywords"
            :key="kw"
            size="small"
            type="info"
          >
            命中：{{ kw }}
          </el-tag>
          <span class="score">关键词分：{{ item.keywordScore }}</span>
        </div>
        <div class="similar-meta">
          <span>来源工单：</span>
          <el-link type="primary" @click="goTicket(item.sourceTicketId)">
            {{ item.sourceTicketNo ?? `#${item.sourceTicketId}` }}
          </el-link>
          <span class="meta-sep">发布人：{{ item.publishedBy ?? '-' }}</span>
          <span class="meta-sep">发布时间：{{ item.publishedAt ?? '-' }}</span>
        </div>
        <div v-if="item.rootCauseExcerpt" class="excerpt">
          <span class="excerpt-label">根因参考：</span>{{ item.rootCauseExcerpt }}
        </div>
        <div v-if="item.fixSummaryExcerpt" class="excerpt">
          <span class="excerpt-label">修复摘要参考：</span>{{ item.fixSummaryExcerpt }}
        </div>
        <div v-if="item.verificationSummaryExcerpt" class="excerpt">
          <span class="excerpt-label">验证结论参考：</span>{{ item.verificationSummaryExcerpt }}
        </div>
        <div class="similar-actions">
          <el-button size="small" @click="goKnowledge(item.id)">查看知识详情</el-button>
        </div>
      </div>
    </div>
  </el-card>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { getSimilarKnowledge } from '../api/knowledge'
import type { SimilarKnowledgeView } from '../api/types'
import { errorText } from '../utils/format'
import { matchTypeLabel, matchTypeTag } from '../utils/knowledge'

const props = defineProps<{ ticketId: number }>()

const router = useRouter()
const data = ref<SimilarKnowledgeView | null>(null)
const loading = ref(false)
const error = ref('')
let requestSeq = 0

const emptyReason = computed(() => {
  const d = data.value
  if (!d) return ''
  if (!d.fingerprintPresent && d.keywordCount === 0) {
    return '当前工单未生成错误指纹且未提取到有效关键词，不做兜底推荐（不硬凑无关知识）。'
  }
  if (!d.fingerprintPresent) {
    return `当前工单未生成错误指纹，仅按 ${d.keywordCount} 个关键词匹配，暂无命中的已发布知识；不硬凑无关条目。`
  }
  if (d.keywordCount === 0) {
    return '未找到指纹精确匹配的已发布知识；当前工单未提取到有效关键词，不硬凑无关条目。'
  }
  return `未找到指纹或关键词匹配的已发布知识（已检索 ${d.keywordCount} 个关键词）；不展示无关条目。`
})

function shortFp(fp: string | null): string {
  if (!fp) return '-'
  return fp.length > 16 ? `${fp.slice(0, 16)}…` : fp
}

async function load() {
  const seq = ++requestSeq
  loading.value = true
  error.value = ''
  try {
    const result = await getSimilarKnowledge(props.ticketId, 5)
    if (seq !== requestSeq) return
    data.value = result
  } catch (e) {
    if (seq !== requestSeq) return
    data.value = null
    error.value = `加载相似知识失败：${errorText(e)}`
  } finally {
    if (seq === requestSeq) loading.value = false
  }
}

function goKnowledge(id: number) {
  router.push(`/knowledge/${id}`)
}

function goTicket(id: number) {
  router.push(`/tickets/${id}`)
}

onMounted(() => {
  void load()
})

watch(
  () => props.ticketId,
  (next, prev) => {
    if (prev !== undefined && next !== prev) {
      data.value = null
      error.value = ''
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

.mono {
  font-family: Consolas, 'Courier New', monospace;
  font-size: 12px;
}

.query-meta {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  font-size: 12px;
  color: var(--rp-text-2);
  margin-bottom: 10px;
}

.meta-sep {
  margin-left: 10px;
}

.kw-tag {
  margin-left: 2px;
}

.similar-item {
  border: 1px solid var(--rp-border);
  border-radius: var(--rp-radius-sm);
  padding: 10px 12px;
  margin-bottom: 10px;
  background: var(--rp-surface-2);
}

.similar-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 6px;
}

.similar-title {
  font-weight: 600;
  font-size: 14px;
}

.score {
  color: var(--rp-text-muted);
  font-size: 12px;
}

.similar-meta {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
  font-size: 12px;
  color: var(--rp-text-muted);
  margin-bottom: 6px;
}

.excerpt {
  font-size: 12px;
  line-height: 1.7;
  color: var(--rp-text);
  white-space: pre-wrap;
  word-break: break-word;
  margin-bottom: 4px;
}

.excerpt-label {
  font-weight: 600;
  color: var(--rp-text-2);
}

.similar-actions {
  margin-top: 6px;
}
</style>
