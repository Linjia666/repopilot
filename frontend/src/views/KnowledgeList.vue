<template>
  <div>
    <div class="toolbar">
      <h2 class="page-title" style="margin: 0">知识库</h2>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </div>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      style="margin-bottom: 12px"
      title="知识仅作历史参考，不会注入调查上下文，也不能替代本次调查的证据。管理列表可查看草稿（DRAFT）以便人工编辑发布；相似推荐与公开检索只展示已发布（PUBLISHED）知识。操作人/编辑人/发布人均为本地标识，非登录认证身份。"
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
        <el-select v-model="filters.status" placeholder="状态（管理列表可含草稿）" clearable style="width: 220px">
          <el-option label="草稿（DRAFT）" value="DRAFT" />
          <el-option label="已发布（PUBLISHED）" value="PUBLISHED" />
        </el-select>
        <el-select v-model="filters.repositoryId" placeholder="仓库" clearable style="width: 220px">
          <el-option v-for="r in repositories" :key="r.id" :label="r.fullName" :value="r.id" />
        </el-select>
        <el-input
          v-model="filters.keyword"
          placeholder="标题 / 根因 / 修复摘要 / 验证结论"
          clearable
          style="width: 260px"
          @keyup.enter="search"
        />
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="resetFilters">重置</el-button>
      </div>
    </el-card>

    <div v-if="!loadError" v-loading="loading">
      <el-table v-if="entries.length > 0" :data="entries" border stripe>
        <el-table-column prop="id" label="ID" width="60" />
        <el-table-column label="标题" min-width="230">
          <template #default="{ row }">
            <el-link type="primary" @click="goDetail(row.id)">{{ row.title }}</el-link>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="150">
          <template #default="{ row }">
            <el-tag :type="knowledgeStatusTag(row.status)" size="small">{{ knowledgeStatusLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="仓库" min-width="140">
          <template #default="{ row }">{{ row.repositoryFullName ?? `#${row.repositoryId}` }}</template>
        </el-table-column>
        <el-table-column label="错误指纹" width="120">
          <template #default="{ row }">
            <span v-if="row.errorFingerprint" class="mono" :title="row.errorFingerprint">
              {{ row.errorFingerprint.slice(0, 12) }}…
            </span>
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column label="来源工单" width="150">
          <template #default="{ row }">
            <el-link type="primary" @click="goTicket(row.sourceTicketId)">
              {{ row.sourceTicketNo ?? `#${row.sourceTicketId}` }}
            </el-link>
          </template>
        </el-table-column>
        <el-table-column label="脱敏" width="80">
          <template #default="{ row }">
            <el-tag v-if="row.redactionApplied" type="warning" size="small">已脱敏</el-tag>
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column label="发布 / 编辑" width="190">
          <template #default="{ row }">
            <div v-if="row.status === 'PUBLISHED'">
              {{ row.publishedBy ?? '-' }} · {{ row.publishedAt ?? '-' }}
            </div>
            <div v-else>编辑人：{{ row.editedBy ?? '-' }} · 更新 {{ row.updatedAt }}</div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80">
          <template #default="{ row }">
            <el-button size="small" @click="goDetail(row.id)">
              {{ row.status === 'DRAFT' ? '编辑' : '查看' }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-else-if="!loading" description="暂无知识条目" />
    </div>

    <div v-if="!loadError && entries.length > 0" class="pager">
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
import { ElMessage } from 'element-plus'
import { listKnowledgeEntries } from '../api/knowledge'
import { listRepositories } from '../api/repositories'
import type { KnowledgeEntryView, RepositoryView } from '../api/types'
import { errorText } from '../utils/format'
import { knowledgeStatusLabel, knowledgeStatusTag } from '../utils/knowledge'

const router = useRouter()
const entries = ref<KnowledgeEntryView[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(false)
const loadError = ref('')
const repositories = ref<RepositoryView[]>([])
const filters = reactive({
  status: '',
  repositoryId: null as number | null,
  keyword: ''
})

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const result = await listKnowledgeEntries({
      status: filters.status || undefined,
      repositoryId: filters.repositoryId ?? undefined,
      keyword: filters.keyword.trim() || undefined,
      page: page.value,
      size: size.value
    })
    entries.value = result.items
    total.value = result.total
  } catch (e) {
    entries.value = []
    total.value = 0
    loadError.value = `加载知识列表失败：${errorText(e)}`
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
  filters.repositoryId = null
  filters.keyword = ''
  page.value = 1
  void load()
}

function handleSizeChange() {
  page.value = 1
  void load()
}

async function loadRepositories() {
  try {
    repositories.value = await listRepositories()
  } catch (e) {
    ElMessage.error(`加载仓库失败：${errorText(e)}`)
  }
}

function goDetail(id: number) {
  router.push(`/knowledge/${id}`)
}

function goTicket(id: number) {
  router.push(`/tickets/${id}`)
}

onMounted(async () => {
  await Promise.all([load(), loadRepositories()])
})
</script>

<style scoped>
.mono {
  font-family: Consolas, 'Courier New', monospace;
  font-size: 12px;
}
</style>
