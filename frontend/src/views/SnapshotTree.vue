<template>
  <div>
    <div class="toolbar">
      <el-button @click="goBack">返回仓库详情</el-button>
      <h2 class="page-title" style="margin: 0">文件树 · 快照 #{{ snapshotId }}</h2>
      <el-button type="primary" plain @click="goIndex">代码索引</el-button>
      <el-button type="warning" plain @click="goInvestigation">缺陷调查</el-button>
    </div>

    <el-alert
      v-if="commitSha"
      type="info"
      :closable="false"
      show-icon
      style="margin-bottom: 12px"
      :title="`Commit SHA: ${commitSha}（文件树来自该提交的 Git Tree，不读取工作区文件系统）`"
    />

    <el-table
      v-loading="loading"
      :data="rows"
      row-key="path"
      lazy
      :load="loadChildren"
      :tree-props="{ children: 'children', hasChildren: 'hasChildren' }"
      border
    >
      <el-table-column label="名称" min-width="260">
        <template #default="{ row }">
          <el-link
            v-if="row.type === 'FILE' && !row.sensitive"
            type="primary"
            @click="openSource(row.path)"
          >
            {{ row.name }}
          </el-link>
          <span v-else>{{ row.name }}</span>
        </template>
      </el-table-column>
      <el-table-column label="类型" width="120">
        <template #default="{ row }">
          <el-tag :type="typeTag(row.type)">{{ typeLabel(row.type) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="大小" width="110">
        <template #default="{ row }">{{ formatBytes(row.size) }}</template>
      </el-table-column>
      <el-table-column label="Blob ID / Gitlink SHA" min-width="330">
        <template #default="{ row }">
          <span class="mono">{{ row.blobId ?? '-' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="敏感" width="90">
        <template #default="{ row }">
          <el-tag v-if="row.sensitive" type="danger" effect="dark">敏感</el-tag>
          <span v-else>-</span>
        </template>
      </el-table-column>
    </el-table>

    <el-drawer
      v-model="drawerVisible"
      size="72%"
      :title="`源码预览 · ${sourcePath}`"
      destroy-on-close
    >
      <SourceViewer v-if="drawerVisible && sourcePath" :snapshot-id="snapshotId" :path="sourcePath" />
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { getTree } from '../api/repositories'
import type { TreeEntry, TreeEntryType } from '../api/types'
import { errorText, formatBytes } from '../utils/format'
import SourceViewer from '../components/SourceViewer.vue'

interface TreeRow extends TreeEntry {
  children?: TreeRow[]
}

const route = useRoute()
const router = useRouter()
const snapshotId = Number(route.params.id)
const rows = ref<TreeRow[]>([])
const commitSha = ref('')
const loading = ref(false)
const drawerVisible = ref(false)
const sourcePath = ref('')

function toRow(entry: TreeEntry): TreeRow {
  return { ...entry }
}

async function loadRoot() {
  loading.value = true
  try {
    const view = await getTree(snapshotId)
    commitSha.value = view.commitSha
    rows.value = view.entries.map(toRow)
  } catch (e) {
    ElMessage.error(`加载文件树失败：${errorText(e)}`)
  } finally {
    loading.value = false
  }
}

function loadChildren(row: TreeRow, _treeNode: unknown, resolve: (data: TreeRow[]) => void) {
  if (row.type !== 'DIR') {
    resolve([])
    return
  }
  getTree(snapshotId, row.path)
    .then((view) => resolve(view.entries.map(toRow)))
    .catch((e) => {
      ElMessage.error(`加载目录失败：${errorText(e)}`)
      resolve([])
    })
}

function typeLabel(type: TreeEntryType): string {
  switch (type) {
    case 'DIR':
      return '目录'
    case 'SYMLINK':
      return '符号链接'
    case 'SUBMODULE':
      return '子模块'
    default:
      return '文件'
  }
}

function typeTag(type: TreeEntryType): 'primary' | 'warning' | 'danger' | 'info' {
  switch (type) {
    case 'DIR':
      return 'primary'
    case 'SYMLINK':
      return 'warning'
    case 'SUBMODULE':
      return 'danger'
    default:
      return 'info'
  }
}

function goBack() {
  if (window.history.length > 1) {
    router.back()
  } else {
    router.push('/')
  }
}

function goIndex() {
  router.push(`/snapshots/${snapshotId}/index`)
}

function goInvestigation() {
  router.push(`/snapshots/${snapshotId}/investigations`)
}

function openSource(path: string) {
  sourcePath.value = path
  drawerVisible.value = true
}

onMounted(loadRoot)
</script>
