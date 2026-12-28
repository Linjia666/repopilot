<template>
  <div>
    <div class="toolbar">
      <el-button @click="goBack">返回</el-button>
      <h2 class="page-title" style="margin: 0">代码索引 · 快照 #{{ snapshotId }}</h2>
      <el-button @click="goTree">查看文件树</el-button>
      <el-button type="warning" plain @click="goInvestigation">缺陷调查</el-button>
    </div>

    <el-alert
      v-if="jobError"
      :title="jobError"
      type="error"
      show-icon
      :closable="false"
      style="margin-bottom: 12px"
    />

    <el-card shadow="never" style="margin-bottom: 16px">
      <template #header>
        <div class="card-head">
          <span class="section-title">
            索引任务
            <el-tag v-if="job" :type="statusType(job.status)" style="margin-left: 8px">{{ job.status }}</el-tag>
            <span v-if="job" class="job-id">#{{ job.id }}</span>
          </span>
          <div>
            <el-button
              type="primary"
              :loading="starting"
              :disabled="isActive || loadingJob"
              @click="handleStart"
            >
              {{ job ? '重新建立索引' : '建立索引' }}
            </el-button>
            <el-button :loading="loadingJob" @click="refreshIndex">刷新状态</el-button>
          </div>
        </div>
      </template>

      <el-alert
        v-if="!job && !loadingJob"
        type="info"
        :closable="false"
        show-icon
        title="该快照尚未建立索引。建立索引后可查询符号定义、调用关系与源码。"
      />

      <template v-if="job">
        <el-alert
          v-if="job.status === 'FAILED'"
          type="error"
          :closable="false"
          show-icon
          style="margin-bottom: 12px"
          :title="`索引失败：${job.errorCode ?? ''} - ${job.errorMessage ?? ''}`"
          description="失败任务保留记录；如果此前存在成功索引版本，旧版本仍会保留并继续用于查询。"
        />
        <el-alert
          v-if="job.latestSuccessJobId != null && job.status !== 'SUCCESS'"
          type="info"
          :closable="false"
          show-icon
          style="margin-bottom: 12px"
          :title="`当前可用索引版本 #${job.latestSuccessJobId}（最近一次任务${job.status === 'FAILED' ? '失败' : '进行中'}不影响旧索引查询）`"
        />

        <div v-if="isActive" style="margin-bottom: 12px">
          <el-progress :percentage="progress" :stroke-width="14" />
          <div class="progress-text">
            已处理 {{ job.processedFiles }} / {{ job.totalFiles }} 个文件（{{ job.status === 'PENDING' ? '排队中' : '解析中' }}）
          </div>
        </div>

        <el-descriptions :column="4" border size="small">
          <el-descriptions-item label="任务状态">
            <el-tag :type="statusType(job.status)">{{ job.status }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="可用索引版本">
            {{ job.latestSuccessJobId != null ? '#' + job.latestSuccessJobId : '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="耗时">{{ formatDuration(job.durationMs) }}</el-descriptions-item>
          <el-descriptions-item label="符号总数">{{ job.symbolCount }}</el-descriptions-item>

          <el-descriptions-item label="文件总数">{{ job.totalFiles }}</el-descriptions-item>
          <el-descriptions-item label="已解析 Java">{{ job.parsed }}</el-descriptions-item>
          <el-descriptions-item label="解析失败">{{ job.parseFailed }}</el-descriptions-item>
          <el-descriptions-item label="解析成功率">{{ percent(job.parseSuccessRate) }}</el-descriptions-item>

          <el-descriptions-item label="跳过（非 Java/链接/子模块）">{{ job.skipped }}</el-descriptions-item>
          <el-descriptions-item label="敏感跳过">{{ job.skippedSensitive }}</el-descriptions-item>
          <el-descriptions-item label="调用边总数">{{ job.callEdgeCount }}</el-descriptions-item>
          <el-descriptions-item label="调用边解析率">{{ percent(job.callResolutionRate) }}</el-descriptions-item>

          <el-descriptions-item label="已解析调用">{{ job.resolved }}</el-descriptions-item>
          <el-descriptions-item label="未解析调用">{{ job.unresolved }}</el-descriptions-item>
          <el-descriptions-item label="开始时间">{{ job.startedAt ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="结束时间">{{ job.finishedAt ?? '-' }}</el-descriptions-item>

          <el-descriptions-item label="错误" :span="4">
            <span v-if="job.errorCode" class="mono">{{ job.errorCode }} - {{ job.errorMessage }}</span>
            <span v-else>-</span>
          </el-descriptions-item>
        </el-descriptions>
        <div class="hint">
          解析成功率 = 已解析 Java /（已解析 Java + 解析失败）；调用边解析率 = RESOLVED / 调用边总数（分母为 0 时显示
          -）。只读最新 SUCCESS 版本，失败任务不会覆盖旧索引。
        </div>
      </template>
    </el-card>

    <el-card shadow="never" style="margin-bottom: 16px">
      <el-tabs v-model="activeTab">
        <el-tab-pane label="符号定义" name="definitions">
          <div class="toolbar">
            <el-input
              v-model="defForm.name"
              placeholder="简单名称（默认不区分大小写子串；勾选精确匹配后区分大小写）"
              style="width: 360px"
              clearable
              :disabled="!hasUsableIndex"
              @keyup.enter="loadDefinitions(1)"
            />
            <el-checkbox v-model="defForm.exact" :disabled="!hasUsableIndex">精确匹配</el-checkbox>
            <el-select v-model="defForm.kind" placeholder="全部类型" clearable style="width: 150px" :disabled="!hasUsableIndex">
              <el-option v-for="kind in kinds" :key="kind" :label="kind" :value="kind" />
            </el-select>
            <el-button type="primary" :loading="defLoading" :disabled="!hasUsableIndex" @click="loadDefinitions(1)">
              查询
            </el-button>
            <el-button :disabled="!hasUsableIndex" @click="resetDefinitions">重置</el-button>
          </div>

          <el-alert
            v-if="!hasUsableIndex"
            type="info"
            :closable="false"
            show-icon
            title="尚无成功的索引版本，请先点击上方“建立索引”。"
          />
          <template v-else>
            <el-alert v-if="defError" :title="defError" type="error" :closable="false" show-icon style="margin-bottom: 10px" />
            <el-table
              v-loading="defLoading"
              :data="defPage.items"
              border
              stripe
              row-class-name="clickable-row"
              empty-text="没有匹配的符号"
              @row-click="selectSymbol"
            >
              <el-table-column label="类型" width="110">
                <template #default="{ row }">
                  <el-tag :type="kindTag(row.kind)" size="small">{{ row.kind }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column prop="name" label="名称" min-width="150" />
              <el-table-column prop="signature" label="签名" min-width="240">
                <template #default="{ row }"><span class="mono">{{ row.signature }}</span></template>
              </el-table-column>
              <el-table-column prop="qualifiedName" label="限定名" min-width="240">
                <template #default="{ row }"><span class="mono">{{ row.qualifiedName }}</span></template>
              </el-table-column>
              <el-table-column prop="filePath" label="文件" min-width="220">
                <template #default="{ row }"><span class="mono">{{ row.filePath }}</span></template>
              </el-table-column>
              <el-table-column label="行" width="90">
                <template #default="{ row }">{{ row.startLine }}–{{ row.endLine }}</template>
              </el-table-column>
              <el-table-column prop="visibility" label="可见性" width="90" />
            </el-table>
            <div class="pager">
              <el-pagination
                background
                layout="total, prev, pager, next"
                :total="defPage.total"
                :page-size="defPage.size"
                :current-page="defPage.page"
                @current-change="loadDefinitions"
              />
            </div>
          </template>
        </el-tab-pane>

        <el-tab-pane label="关键词搜索" name="search">
          <div class="toolbar">
            <el-input
              v-model="searchForm.q"
              placeholder="按文件路径或符号名称/限定名搜索"
              style="width: 360px"
              clearable
              :disabled="!hasUsableIndex"
              @keyup.enter="handleSearch"
            />
            <el-button type="primary" :loading="searchLoading" :disabled="!hasUsableIndex" @click="handleSearch">
              搜索
            </el-button>
          </div>
          <el-alert
            v-if="!hasUsableIndex"
            type="info"
            :closable="false"
            show-icon
            title="尚无成功的索引版本，请先点击上方“建立索引”。"
          />
          <template v-else>
            <el-alert v-if="searchError" :title="searchError" type="error" :closable="false" show-icon style="margin-bottom: 10px" />
            <div v-if="searchResult" class="search-summary">
              关键词 “{{ searchResult.query }}”：文件命中 {{ searchResult.filesTotal }} 个（最多显示 50 个），符号命中
              {{ searchResult.symbolsTotal }} 个（最多显示 50 个）
            </div>
            <el-row v-if="searchResult" :gutter="16">
              <el-col :span="10">
                <h4 class="sub-title">文件命中</h4>
                <el-table :data="searchResult.files" border size="small" empty-text="没有匹配的文件">
                  <el-table-column label="路径" min-width="220">
                    <template #default="{ row }">
                      <el-link type="primary" class="mono" @click="openSource(row.path, 1, null)">
                        {{ row.path }}
                      </el-link>
                    </template>
                  </el-table-column>
                  <el-table-column prop="language" label="语言" width="100" />
                  <el-table-column label="状态" width="150">
                    <template #default="{ row }">
                      <el-tag :type="parseStatusType(row.parseStatus)" size="small">{{ row.parseStatus }}</el-tag>
                    </template>
                  </el-table-column>
                </el-table>
              </el-col>
              <el-col :span="14">
                <h4 class="sub-title">符号命中</h4>
                <el-table
                  :data="searchResult.symbols"
                  border
                  size="small"
                  row-class-name="clickable-row"
                  empty-text="没有匹配的符号"
                  @row-click="selectSymbol"
                >
                  <el-table-column label="类型" width="105">
                    <template #default="{ row }">
                      <el-tag :type="kindTag(row.kind)" size="small">{{ row.kind }}</el-tag>
                    </template>
                  </el-table-column>
                  <el-table-column prop="name" label="名称" min-width="130" />
                  <el-table-column prop="signature" label="签名" min-width="220">
                    <template #default="{ row }"><span class="mono">{{ row.signature }}</span></template>
                  </el-table-column>
                  <el-table-column label="位置" min-width="200">
                    <template #default="{ row }">
                      <span class="mono">{{ row.filePath }}:{{ row.startLine }}</span>
                    </template>
                  </el-table-column>
                </el-table>
              </el-col>
            </el-row>
          </template>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <el-card v-if="selectedSymbol" shadow="never" style="margin-bottom: 16px">
      <template #header>
        <div class="card-head">
          <span class="section-title">
            符号详情
            <el-tag :type="kindTag(selectedSymbol.kind)" size="small" style="margin-left: 8px">
              {{ selectedSymbol.kind }}
            </el-tag>
            <span class="mono" style="margin-left: 8px">{{ selectedSymbol.name }}</span>
          </span>
          <el-button size="small" @click="selectedSymbol = null">关闭详情</el-button>
        </div>
      </template>

      <el-descriptions :column="2" border size="small" style="margin-bottom: 12px">
        <el-descriptions-item label="限定名" :span="2">
          <span class="mono">{{ selectedSymbol.qualifiedName }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="签名">
          <span class="mono">{{ selectedSymbol.signature }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="限定签名">
          <span class="mono">{{ selectedSymbol.qualifiedSignature ?? '-' }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="可见性">{{ selectedSymbol.visibility || '-' }}</el-descriptions-item>
        <el-descriptions-item label="文件位置">
          <span class="mono">{{ selectedSymbol.filePath }}:{{ selectedSymbol.startLine }}–{{ selectedSymbol.endLine }}</span>
        </el-descriptions-item>
      </el-descriptions>

      <SourceViewer
        :key="`${selectedSymbol.id}-${selectedSymbol.filePath}-${selectedSymbol.startLine}`"
        :snapshot-id="snapshotId"
        :path="selectedSymbol.filePath"
        :start-line="selectedSymbol.startLine"
      />

      <el-tabs v-model="edgeTab" style="margin-top: 12px">
        <el-tab-pane :label="`调用方（${callersPage.total}）`" name="callers">
          <el-table v-loading="callersLoading" :data="callersPage.items" border size="small" empty-text="没有已解析的调用方">
            <el-table-column label="调用方" min-width="230">
              <template #default="{ row }">
                <el-link type="primary" @click="openEdgeSymbol('caller', row)">{{ row.callerName }}</el-link>
                <div class="sub mono">{{ row.callerQualifiedName }}</div>
              </template>
            </el-table-column>
            <el-table-column label="调用方签名" min-width="240">
              <template #default="{ row }"><span class="mono">{{ row.callerSignature }}</span></template>
            </el-table-column>
            <el-table-column label="调用点" min-width="230">
              <template #default="{ row }">
                <el-link type="primary" class="mono" @click="openSource(row.callFilePath, row.callLine, row.callLine)">
                  {{ row.callFilePath }}:{{ row.callLine }}
                </el-link>
              </template>
            </el-table-column>
            <el-table-column label="解析状态" width="120">
              <template #default="{ row }">
                <el-tag :type="row.resolutionStatus === 'RESOLVED' ? 'success' : 'warning'" size="small">
                  {{ row.resolutionStatus }}
                </el-tag>
              </template>
            </el-table-column>
          </el-table>
          <div v-if="callersPage.totalPages > 1" class="pager">
            <el-pagination
              background
              small
              layout="total, prev, pager, next"
              :total="callersPage.total"
              :page-size="callersPage.size"
              :current-page="callersPage.page"
              @current-change="changeCallersPage"
            />
          </div>
        </el-tab-pane>

        <el-tab-pane :label="`被调用方（${calleesPage.total}）`" name="callees">
          <el-alert
            type="info"
            :closable="false"
            show-icon
            style="margin-bottom: 10px"
            title="UNRESOLVED 行只记录调用点与 callee_name；callee_signature / callee_qualified_name 为空，不按名字降级匹配。"
          />
          <el-table v-loading="calleesLoading" :data="calleesPage.items" border size="small" empty-text="该方法没有调用点">
            <el-table-column label="被调用方" min-width="220">
              <template #default="{ row }">
                <template v-if="row.resolutionStatus === 'RESOLVED' && row.calleeSymbolId != null">
                  <el-tag v-if="row.calleeKind" :type="kindTag(row.calleeKind)" size="small" style="margin-right: 6px">
                    {{ row.calleeKind }}
                  </el-tag>
                  <el-link type="primary" @click="openEdgeSymbol('callee', row)">{{ row.calleeName }}</el-link>
                </template>
                <span v-else>{{ row.calleeName }}</span>
                <div v-if="row.calleeQualifiedName" class="sub mono">{{ row.calleeQualifiedName }}</div>
              </template>
            </el-table-column>
            <el-table-column label="签名" min-width="230">
              <template #default="{ row }">
                <span v-if="row.calleeSignature" class="mono">{{ row.calleeSignature }}</span>
                <span v-else>-</span>
              </template>
            </el-table-column>
            <el-table-column label="调用点" min-width="230">
              <template #default="{ row }">
                <el-link type="primary" class="mono" @click="openSource(row.callFilePath, row.callLine, row.callLine)">
                  {{ row.callFilePath }}:{{ row.callLine }}
                </el-link>
              </template>
            </el-table-column>
            <el-table-column label="解析状态" width="120">
              <template #default="{ row }">
                <el-tag :type="row.resolutionStatus === 'RESOLVED' ? 'success' : 'warning'" size="small">
                  {{ row.resolutionStatus }}
                </el-tag>
              </template>
            </el-table-column>
          </el-table>
          <div v-if="calleesPage.totalPages > 1" class="pager">
            <el-pagination
              background
              small
              layout="total, prev, pager, next"
              :total="calleesPage.total"
              :page-size="calleesPage.size"
              :current-page="calleesPage.page"
              @current-change="changeCalleesPage"
            />
          </div>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <el-drawer
      v-model="sourceDrawerVisible"
      size="68%"
      :title="`源码 · ${sourceDrawerPath}${sourceDrawerLine ? ':' + sourceDrawerLine : ''}`"
      destroy-on-close
    >
      <SourceViewer
        v-if="sourceDrawerVisible && sourceDrawerPath"
        :snapshot-id="snapshotId"
        :path="sourceDrawerPath"
        :start-line="sourceDrawerFrom"
        :highlight-line="sourceDrawerLine"
      />
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  getCallees,
  getCallers,
  getDefinitions,
  getIndexJob,
  getSnapshotIndex,
  getSymbol,
  searchSnapshot,
  startIndex
} from '../api/repositories'
import type {
  CallEdgeView,
  IndexJobView,
  PageView,
  SearchView,
  SymbolDefinitionView
} from '../api/types'
import { errorText, formatDuration, percent, statusType } from '../utils/format'
import SourceViewer from '../components/SourceViewer.vue'

const route = useRoute()
const router = useRouter()
const snapshotId = Number(route.params.id)

const kinds = ['CLASS', 'INTERFACE', 'ENUM', 'RECORD', 'ANNOTATION', 'METHOD', 'CONSTRUCTOR', 'FIELD']

const job = ref<IndexJobView | null>(null)
const loadingJob = ref(false)
const starting = ref(false)
const jobError = ref('')
let disposed = false
let pollToken = 0

const activeTab = ref<'definitions' | 'search'>('definitions')
const edgeTab = ref<'callers' | 'callees'>('callers')

const defForm = reactive({ name: '', exact: false, kind: '', page: 1, size: 20 })
const defPage = ref<PageView<SymbolDefinitionView>>(emptyPage())
const defLoading = ref(false)
const defError = ref('')

const searchForm = reactive({ q: '' })
const searchLoading = ref(false)
const searchError = ref('')
const searchResult = ref<SearchView | null>(null)

const selectedSymbol = ref<SymbolDefinitionView | null>(null)
const callersPage = ref<PageView<CallEdgeView>>(emptyPage())
const calleesPage = ref<PageView<CallEdgeView>>(emptyPage())
const callersLoading = ref(false)
const calleesLoading = ref(false)
let symbolSeq = 0

const sourceDrawerVisible = ref(false)
const sourceDrawerPath = ref('')
const sourceDrawerLine = ref<number | null>(null)
const sourceDrawerFrom = ref(1)

const hasUsableIndex = computed(() => job.value?.latestSuccessJobId != null)
const isActive = computed(() => job.value?.status === 'PENDING' || job.value?.status === 'INDEXING')
const progress = computed(() => {
  if (!job.value || job.value.totalFiles <= 0) {
    return 0
  }
  return Math.min(100, Math.round((job.value.processedFiles / job.value.totalFiles) * 100))
})

function emptyPage<T>(): PageView<T> {
  return { items: [], total: 0, page: 1, size: 50, totalPages: 0 }
}

function sleep(ms: number) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

function isActiveJob(value: IndexJobView): boolean {
  return value.status === 'PENDING' || value.status === 'INDEXING'
}

async function refreshIndex() {
  loadingJob.value = true
  jobError.value = ''
  try {
    const data = await getSnapshotIndex(snapshotId)
    job.value = data
    if (!data) {
      return
    }
    if (isActiveJob(data)) {
      void pollJob(data.id)
    } else if (hasUsableIndex.value) {
      await loadDefinitions(1)
    }
  } catch (e) {
    jobError.value = `加载索引状态失败：${errorText(e)}`
  } finally {
    loadingJob.value = false
  }
}

async function pollJob(jobId: number) {
  const token = ++pollToken
  try {
    let current = job.value && job.value.id === jobId ? job.value : await getIndexJob(jobId)
    if (token !== pollToken) {
      return
    }
    job.value = current
    while (!disposed && token === pollToken && isActiveJob(current)) {
      await sleep(700)
      if (disposed || token !== pollToken) {
        return
      }
      current = await getIndexJob(jobId)
      job.value = current
    }
    if (disposed || token !== pollToken) {
      return
    }
    if (current.status === 'SUCCESS') {
      ElMessage.success(`索引建立成功（任务 #${current.id}，耗时 ${formatDuration(current.durationMs)}）`)
      selectedSymbol.value = null
      searchResult.value = null
      await loadDefinitions(1)
    } else if (current.status === 'FAILED') {
      ElMessage.error(`索引失败：${current.errorCode} - ${current.errorMessage}`)
    }
  } catch (e) {
    if (token === pollToken) {
      jobError.value = `轮询索引任务失败：${errorText(e)}`
    }
  }
}

async function handleStart() {
  starting.value = true
  jobError.value = ''
  try {
    const created = await startIndex(snapshotId)
    job.value = created
    if (isActiveJob(created)) {
      void pollJob(created.id)
    } else if (created.status === 'FAILED') {
      ElMessage.error(`索引任务失败：${created.errorCode} - ${created.errorMessage}`)
    } else if (created.status === 'SUCCESS') {
      await loadDefinitions(1)
    }
  } catch (e) {
    jobError.value = `启动索引失败：${errorText(e)}`
    ElMessage.error(jobError.value)
  } finally {
    starting.value = false
  }
}

async function loadDefinitions(page: number) {
  if (!hasUsableIndex.value) {
    return
  }
  defLoading.value = true
  defError.value = ''
  defForm.page = page
  try {
    defPage.value = await getDefinitions(snapshotId, {
      name: defForm.name.trim() || undefined,
      exact: defForm.exact,
      kind: defForm.kind || undefined,
      page,
      size: defForm.size
    })
  } catch (e) {
    defError.value = `加载符号定义失败：${errorText(e)}`
  } finally {
    defLoading.value = false
  }
}

function resetDefinitions() {
  defForm.name = ''
  defForm.exact = false
  defForm.kind = ''
  loadDefinitions(1)
}

async function handleSearch() {
  const q = searchForm.q.trim()
  if (!q) {
    ElMessage.warning('请输入搜索关键词')
    return
  }
  if (!hasUsableIndex.value) {
    return
  }
  searchLoading.value = true
  searchError.value = ''
  try {
    searchResult.value = await searchSnapshot(snapshotId, q)
  } catch (e) {
    searchError.value = `搜索失败：${errorText(e)}`
  } finally {
    searchLoading.value = false
  }
}

async function selectSymbol(symbol: SymbolDefinitionView) {
  const seq = ++symbolSeq
  selectedSymbol.value = symbol
  edgeTab.value = 'callers'
  callersPage.value = emptyPage()
  calleesPage.value = emptyPage()
  callersLoading.value = true
  calleesLoading.value = true
  try {
    const [callers, callees] = await Promise.all([
      getCallers(snapshotId, symbol.id, 1, 50),
      getCallees(snapshotId, symbol.id, 1, 50)
    ])
    if (seq !== symbolSeq) {
      return
    }
    callersPage.value = callers
    calleesPage.value = callees
  } catch (e) {
    if (seq === symbolSeq) {
      ElMessage.error(`加载调用关系失败：${errorText(e)}`)
    }
  } finally {
    if (seq === symbolSeq) {
      callersLoading.value = false
      calleesLoading.value = false
    }
  }
}

async function openEdgeSymbol(side: 'caller' | 'callee', edge: CallEdgeView) {
  const symbolId = side === 'caller' ? edge.callerSymbolId : edge.calleeSymbolId
  if (symbolId == null) {
    return
  }
  try {
    const symbol = await getSymbol(snapshotId, symbolId)
    await selectSymbol(symbol)
  } catch (e) {
    ElMessage.error(`加载符号详情失败：${errorText(e)}`)
  }
}

async function changeCallersPage(page: number) {
  if (!selectedSymbol.value) {
    return
  }
  callersLoading.value = true
  try {
    callersPage.value = await getCallers(snapshotId, selectedSymbol.value.id, page, 50)
  } catch (e) {
    ElMessage.error(`加载调用方失败：${errorText(e)}`)
  } finally {
    callersLoading.value = false
  }
}

async function changeCalleesPage(page: number) {
  if (!selectedSymbol.value) {
    return
  }
  calleesLoading.value = true
  try {
    calleesPage.value = await getCallees(snapshotId, selectedSymbol.value.id, page, 50)
  } catch (e) {
    ElMessage.error(`加载被调用方失败：${errorText(e)}`)
  } finally {
    calleesLoading.value = false
  }
}

function openSource(path: string, startLine: number, highlightLine: number | null) {
  sourceDrawerPath.value = path
  sourceDrawerLine.value = highlightLine
  sourceDrawerFrom.value = Math.max(1, startLine)
  sourceDrawerVisible.value = true
}

function kindTag(kind: string): 'primary' | 'success' | 'warning' | 'danger' | 'info' {
  switch (kind) {
    case 'CLASS':
      return 'primary'
    case 'INTERFACE':
      return 'success'
    case 'ENUM':
    case 'RECORD':
    case 'ANNOTATION':
      return 'warning'
    case 'METHOD':
    case 'CONSTRUCTOR':
      return 'primary'
    default:
      return 'info'
  }
}

function parseStatusType(status: string): 'success' | 'danger' | 'info' | 'warning' {
  switch (status) {
    case 'PARSED':
      return 'success'
    case 'PARSE_FAILED':
      return 'danger'
    case 'SKIPPED_SENSITIVE':
      return 'warning'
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

function goTree() {
  router.push(`/snapshots/${snapshotId}/tree`)
}

function goInvestigation() {
  router.push(`/snapshots/${snapshotId}/investigations`)
}

onMounted(() => {
  void refreshIndex()
})

onBeforeUnmount(() => {
  disposed = true
  pollToken += 1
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
  color: var(--rp-text);
}

.job-id {
  margin-left: 8px;
  color: var(--rp-text-muted);
  font-family: Consolas, 'Courier New', monospace;
  font-size: 13px;
}

.progress-text {
  margin-top: 6px;
  font-size: 12px;
  color: var(--rp-text-2);
}

.hint {
  margin-top: 10px;
  font-size: 12px;
  color: var(--rp-text-muted);
  line-height: 1.6;
}

.pager {
  margin-top: 10px;
  display: flex;
  justify-content: flex-end;
}

.search-summary {
  margin-bottom: 10px;
  font-size: 13px;
  color: var(--rp-text-2);
}

.sub-title {
  margin: 0 0 8px;
  font-size: 13px;
  font-weight: 600;
  color: var(--rp-text);
}

.sub {
  margin-top: 2px;
  font-size: 12px;
  color: var(--rp-text-muted);
}

:deep(.clickable-row) {
  cursor: pointer;
}
</style>
