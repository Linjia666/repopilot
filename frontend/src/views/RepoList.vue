<template>
  <div>
    <h2 class="page-title">仓库列表</h2>
    <div class="toolbar">
      <el-input
        v-model="newUrl"
        placeholder="https://github.com/{owner}/{repo}"
        style="max-width: 460px"
        clearable
        @keyup.enter="handleAdd"
      />
      <el-button type="primary" :loading="adding" @click="handleAdd">添加仓库</el-button>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </div>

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

    <el-alert
      v-if="banner"
      :title="banner"
      :type="bannerType"
      show-icon
      :closable="false"
      style="margin-bottom: 12px"
    />

    <el-table v-loading="loading" :data="repositories" border stripe>
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column label="仓库" min-width="230">
        <template #default="{ row }">
          <el-link type="primary" @click="goDetail(row.id)">{{ row.fullName }}</el-link>
        </template>
      </el-table-column>
      <el-table-column prop="defaultBranch" label="默认分支" width="110" />
      <el-table-column label="体积" width="100">
        <template #default="{ row }">{{ formatKb(row.sizeKb) }}</template>
      </el-table-column>
      <el-table-column prop="snapshotCount" label="快照数" width="80" />
      <el-table-column label="最近任务" width="120">
        <template #default="{ row }">
          <el-tag v-if="row.latestJobStatus" :type="statusType(row.latestJobStatus)">
            {{ row.latestJobStatus }}
          </el-tag>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column prop="createdAt" label="创建时间" width="170" />
      <el-table-column label="操作" width="270" fixed="right">
        <template #default="{ row }">
          <el-button size="small" @click="goDetail(row.id)">详情</el-button>
          <el-button size="small" type="primary" plain @click="goModules(row.id)">业务模块</el-button>
          <el-button size="small" type="danger" plain @click="handleDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { addRepository, deleteRepository, listRepositories, waitForJob } from '../api/repositories'
import type { RepositoryView } from '../api/types'
import { errorText, formatKb, statusType } from '../utils/format'

const router = useRouter()
const repositories = ref<RepositoryView[]>([])
const loading = ref(false)
const adding = ref(false)
const newUrl = ref('')
const banner = ref('')
const bannerType = ref<'success' | 'info' | 'warning' | 'error'>('info')
const loadError = ref('')

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    repositories.value = await listRepositories()
  } catch (e) {
    loadError.value = `加载仓库列表失败：${errorText(e)}`
  } finally {
    loading.value = false
  }
}

async function handleAdd() {
  const url = newUrl.value.trim()
  if (!url) {
    ElMessage.warning('请输入 GitHub 仓库地址')
    return
  }
  adding.value = true
  banner.value = ''
  try {
    const created = await addRepository(url)
    bannerType.value = 'info'
    banner.value = `已提交克隆任务 #${created.cloneJobId}（仓库 #${created.repositoryId}），状态：${created.status}，正在轮询…`
    await load()
    const job = await waitForJob(created.cloneJobId)
    if (job.status === 'SUCCESS') {
      bannerType.value = 'success'
      banner.value = `仓库 #${created.repositoryId} 克隆成功（任务 #${job.id}，快照 #${job.snapshotId}）`
      newUrl.value = ''
    } else {
      bannerType.value = 'error'
      banner.value = `克隆失败（任务 #${job.id}）：${job.errorCode} - ${job.errorMessage}`
    }
  } catch (e) {
    bannerType.value = 'error'
    banner.value = `操作失败：${errorText(e)}`
    ElMessage.error(banner.value)
  } finally {
    adding.value = false
    await load()
  }
}

async function handleDelete(row: RepositoryView) {
  try {
    await ElMessageBox.confirm(`确认删除仓库 ${row.fullName} 及其全部快照与工作区？`, '删除确认', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await deleteRepository(row.id)
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    ElMessage.error(`删除失败：${errorText(e)}`)
  }
}

function goDetail(id: number) {
  router.push(`/repositories/${id}`)
}

function goModules(id: number) {
  router.push(`/repositories/${id}/modules`)
}

onMounted(load)
</script>
