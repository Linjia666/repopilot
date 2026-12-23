<template>
  <div>
    <div class="toolbar">
      <el-button @click="router.push('/')">返回列表</el-button>
      <h2 class="page-title" style="margin: 0">仓库详情</h2>
    </div>

    <el-alert
      v-if="banner"
      :title="banner"
      :type="bannerType"
      show-icon
      :closable="false"
      style="margin-bottom: 12px"
    />

    <el-card v-if="repo" shadow="never" style="margin-bottom: 16px">
      <el-descriptions :column="2" border>
        <el-descriptions-item label="仓库">{{ repo.fullName }}</el-descriptions-item>
        <el-descriptions-item label="默认分支">{{ repo.defaultBranch }}</el-descriptions-item>
        <el-descriptions-item label="体积">{{ formatKb(repo.sizeKb) }}</el-descriptions-item>
        <el-descriptions-item label="快照数">{{ repo.snapshotCount }}</el-descriptions-item>
        <el-descriptions-item label="最近任务状态">
          <el-tag v-if="repo.latestJobStatus" :type="statusType(repo.latestJobStatus)">
            {{ repo.latestJobStatus }}
          </el-tag>
          <span v-else>-</span>
        </el-descriptions-item>
        <el-descriptions-item label="最近任务 ID">{{ repo.latestJobId ?? '-' }}</el-descriptions-item>
        <el-descriptions-item label="仓库地址" :span="2">{{ repo.htmlUrl }}</el-descriptions-item>
        <el-descriptions-item label="最近任务错误" :span="2">
          <span v-if="latestJob && latestJob.status === 'FAILED'" class="mono">
            {{ latestJob.errorCode }} - {{ latestJob.errorMessage }}
          </span>
          <span v-else>-</span>
        </el-descriptions-item>
      </el-descriptions>
    </el-card>

    <div class="toolbar">
      <el-button type="primary" :loading="syncing" @click="handleSync">同步最新提交</el-button>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </div>

    <el-table v-loading="loading" :data="snapshots" border stripe>
      <el-table-column prop="id" label="快照 ID" width="90" />
      <el-table-column label="Commit SHA" min-width="300">
        <template #default="{ row }">
          <span class="mono" :title="row.commitSha">{{ row.commitSha }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="branch" label="分支" width="110" />
      <el-table-column prop="fileCount" label="文件数" width="90" />
      <el-table-column label="总大小" width="110">
        <template #default="{ row }">{{ formatBytes(row.totalBytes) }}</template>
      </el-table-column>
      <el-table-column prop="createdAt" label="创建时间" width="170" />
      <el-table-column label="索引" width="150">
        <template #default="{ row }">
          <template v-if="row.indexJob">
            <el-tag :type="statusType(row.indexJob.status)" size="small">{{ row.indexJob.status }}</el-tag>
            <div v-if="row.indexJob.latestSuccessJobId != null" class="index-sub">
              可用版本 #{{ row.indexJob.latestSuccessJobId }}
            </div>
          </template>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="330" fixed="right">
        <template #default="{ row }">
          <el-button size="small" type="primary" plain @click="goTree(row.id)">文件树</el-button>
          <el-button size="small" type="primary" @click="goIndex(row.id)">代码索引</el-button>
          <el-button size="small" type="warning" plain @click="goInvestigation(row.id)">缺陷调查</el-button>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { getCloneJob, getRepository, getSnapshotIndex, listSnapshots, syncRepository, waitForJob } from '../api/repositories'
import type { CloneJobView, IndexJobView, RepositoryView, SnapshotView } from '../api/types'
import { errorText, formatBytes, formatKb, statusType } from '../utils/format'

interface SnapshotRow extends SnapshotView {
  indexJob: IndexJobView | null
}

const route = useRoute()
const router = useRouter()
const repoId = Number(route.params.id)
const repo = ref<RepositoryView | null>(null)
const snapshots = ref<SnapshotRow[]>([])
const latestJob = ref<CloneJobView | null>(null)
const loading = ref(false)
const syncing = ref(false)
const banner = ref('')
const bannerType = ref<'success' | 'info' | 'warning' | 'error'>('info')

async function load() {
  loading.value = true
  try {
    repo.value = await getRepository(repoId)
    const list = await listSnapshots(repoId)
    snapshots.value = list.map((snapshot) => ({ ...snapshot, indexJob: null }))
    if (repo.value.latestJobId) {
      latestJob.value = await getCloneJob(repo.value.latestJobId)
    } else {
      latestJob.value = null
    }
    await Promise.all(
      snapshots.value.map(async (row) => {
        try {
          row.indexJob = await getSnapshotIndex(row.id)
        } catch {
          row.indexJob = null
        }
      })
    )
  } catch (e) {
    ElMessage.error(`加载失败：${errorText(e)}`)
  } finally {
    loading.value = false
  }
}

async function handleSync() {
  syncing.value = true
  banner.value = ''
  try {
    const created = await syncRepository(repoId)
    bannerType.value = 'info'
    banner.value = `已提交同步任务 #${created.cloneJobId}，状态：${created.status}，正在轮询…`
    await load()
    const job = await waitForJob(created.cloneJobId)
    if (job.status === 'SUCCESS') {
      bannerType.value = 'success'
      banner.value = `同步完成（任务 #${job.id}，快照 #${job.snapshotId}）`
    } else {
      bannerType.value = 'error'
      banner.value = `同步失败（任务 #${job.id}）：${job.errorCode} - ${job.errorMessage}`
    }
  } catch (e) {
    bannerType.value = 'error'
    banner.value = `同步失败：${errorText(e)}`
    ElMessage.error(banner.value)
  } finally {
    syncing.value = false
    await load()
  }
}

function goTree(snapshotId: number) {
  router.push(`/snapshots/${snapshotId}/tree`)
}

function goIndex(snapshotId: number) {
  router.push(`/snapshots/${snapshotId}/index`)
}

function goInvestigation(snapshotId: number) {
  router.push(`/snapshots/${snapshotId}/investigations`)
}

onMounted(load)
</script>

<style scoped>
.index-sub {
  margin-top: 3px;
  font-size: 12px;
  color: #909399;
}
</style>
