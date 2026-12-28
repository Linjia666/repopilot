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
      <el-button type="primary" plain @click="goModules">业务模块</el-button>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </div>

    <el-table v-loading="loading" :data="snapshots" border>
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
      <el-table-column label="密钥扫描" width="170">
        <template #default="{ row }">
          <template v-if="row.secretFindings">
            <template v-if="row.secretFindings.scanned">
              <el-tag :type="row.secretFindings.findingCount > 0 ? 'danger' : 'success'" size="small">
                {{ row.secretFindings.findingCount > 0 ? `命中 ${row.secretFindings.findingCount}` : '0 命中' }}
              </el-tag>
              <el-button size="small" text type="primary" style="margin-left: 4px" @click="openSecretDialog(row)">
                查看
              </el-button>
              <div v-if="row.secretFindings.truncated" class="index-sub">结果已截断</div>
            </template>
            <template v-else>
              <el-tag type="info" size="small">未扫描</el-tag>
              <div class="index-sub">旧索引无扫描记录，重新索引后生成</div>
            </template>
          </template>
          <span v-else-if="row.secretState === 'not-ready'" title="该快照尚未建立可用索引">未索引</span>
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

    <el-dialog
      v-model="secretDialogVisible"
      :title="`密钥扫描结果 · 快照 #${secretDialogRow?.id ?? ''}`"
      width="900px"
    >
      <template v-if="secretDialogRow?.secretFindings">
        <el-descriptions :column="2" border size="small" style="margin-bottom: 12px">
          <el-descriptions-item label="快照 ID">{{ secretDialogRow.id }}</el-descriptions-item>
          <el-descriptions-item label="索引任务 ID">#{{ secretDialogRow.secretFindings.indexJobId }}</el-descriptions-item>
          <el-descriptions-item label="扫描文件数">{{ secretDialogRow.secretFindings.filesScanned }}</el-descriptions-item>
          <el-descriptions-item label="跳过敏感文件数">
            {{ secretDialogRow.secretFindings.filesSkippedSensitive }}
          </el-descriptions-item>
          <el-descriptions-item label="命中数">{{ secretDialogRow.secretFindings.findingCount }}</el-descriptions-item>
          <el-descriptions-item label="结果截断">
            <el-tag :type="secretDialogRow.secretFindings.truncated ? 'warning' : 'success'" size="small">
              {{ secretDialogRow.secretFindings.truncated ? '已截断（超过上限）' : '未截断' }}
            </el-tag>
          </el-descriptions-item>
        </el-descriptions>
        <div class="hint-inline" style="margin-bottom: 8px">
          仅保存 文件:行号、类型 与脱敏片段（前后各保留 2 字符）；完整密钥不落库、不回显。敏感文件（如 .env、私钥文件）不读取内容，
          仅统计跳过数量。扫描 Java 文件与常见配置文件。
        </div>
        <el-table
          v-if="secretDialogRow.secretFindings.findings.length > 0"
          :data="secretDialogRow.secretFindings.findings"
          border
          size="small"
          max-height="420"
        >
          <el-table-column label="文件" min-width="260">
            <template #default="{ row }">
              <span class="mono">{{ row.path }}</span>
            </template>
          </el-table-column>
          <el-table-column prop="line" label="行号" width="80" />
          <el-table-column label="类型" width="130">
            <template #default="{ row }">
              <el-tag type="danger" size="small">{{ row.type }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="脱敏片段" min-width="220">
            <template #default="{ row }">
              <span class="mono">{{ row.maskedSnippet }}</span>
            </template>
          </el-table-column>
        </el-table>
        <div v-else class="hint-inline">该快照未发现硬编码密钥模式命中。</div>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  getCloneJob,
  getRepository,
  getSecretFindings,
  getSnapshotIndex,
  listSnapshots,
  syncRepository,
  waitForJob
} from '../api/repositories'
import { ApiError } from '../api/http'
import type {
  CloneJobView,
  IndexJobView,
  RepositoryView,
  SecretFindingsView,
  SnapshotView
} from '../api/types'
import { errorText, formatBytes, formatKb, statusType } from '../utils/format'

interface SnapshotRow extends SnapshotView {
  indexJob: IndexJobView | null
  secretFindings: SecretFindingsView | null
  secretState: 'loaded' | 'not-ready' | 'error' | 'idle'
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
const secretDialogVisible = ref(false)
const secretDialogRow = ref<SnapshotRow | null>(null)

function openSecretDialog(row: SnapshotRow) {
  secretDialogRow.value = row
  secretDialogVisible.value = true
}

async function load() {
  loading.value = true
  try {
    repo.value = await getRepository(repoId)
    const list = await listSnapshots(repoId)
    snapshots.value = list.map((snapshot) => ({
      ...snapshot,
      indexJob: null,
      secretFindings: null,
      secretState: 'idle' as const
    }))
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
        try {
          row.secretFindings = await getSecretFindings(row.id)
          row.secretState = 'loaded'
        } catch (e) {
          row.secretFindings = null
          row.secretState = e instanceof ApiError && e.code === 'INDEX_NOT_READY' ? 'not-ready' : 'error'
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

function goModules() {
  router.push(`/repositories/${repoId}/modules`)
}

onMounted(load)
</script>

<style scoped>
.index-sub {
  margin-top: 3px;
  font-size: 12px;
  color: var(--rp-text-muted);
}
</style>
