<template>
  <div>
    <div class="toolbar">
      <el-button @click="router.push('/tickets')">返回列表</el-button>
      <h2 class="page-title mono" style="margin: 0">
        {{ ticket ? `${ticket.ticketNo} · ${ticket.title}` : '工单详情' }}
      </h2>
      <el-button :loading="loading" @click="loadAll(false)">刷新</el-button>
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
        <el-button size="small" type="danger" plain style="margin-left: 12px" @click="loadAll(false)">重试</el-button>
      </template>
    </el-alert>

    <div v-if="ticket" class="rp-status-strip">
      <span class="rp-mono">{{ ticket.ticketNo }}</span>
      <el-tag :type="ticketStatusType(ticket.status)">{{ ticket.status }}</el-tag>
      <span class="rp-mono">{{ ticket.priority }} · {{ ticket.repositoryFullName }}</span>
      <span class="rp-mono">快照 #{{ ticket.snapshotId }} · {{ (ticket.commitSha || '').slice(0, 12) }}</span>
      <div class="rp-operator-inline">
        <span class="operator-label">本地操作者</span>
        <el-input
          v-model="operator"
          placeholder="taylor"
          style="width: 130px"
          clearable
        />
      </div>
    </div>

    <div v-if="ticket" class="rp-gate" aria-label="门禁进度">
      <span class="rp-gate-label">门禁进度</span>
      <span class="rp-gate-step" :class="{ 'is-done': ['FIXING', 'VERIFYING', 'RESOLVED'].includes(ticket.status), 'is-current': ['INVESTIGATING', 'WAITING_REVIEW'].includes(ticket.status) }">
        G1 调查{{ ['FIXING', 'VERIFYING', 'RESOLVED'].includes(ticket.status) ? ' · 已确认' : (ticket.status === 'WAITING_REVIEW' ? ' · 待确认' : (ticket.status === 'INVESTIGATING' ? ' · 进行中' : ' · 待启动')) }}
      </span>
      <span class="rp-gate-sep">→</span>
      <span class="rp-gate-step" :class="{ 'is-done': ['VERIFYING', 'RESOLVED'].includes(ticket.status), 'is-current': ticket.status === 'FIXING' }">
        G2 审核{{ ['VERIFYING', 'RESOLVED'].includes(ticket.status) ? ' · 已批准' : (ticket.status === 'FIXING' ? ' · 待审核' : ' · 未开放') }}
      </span>
      <span class="rp-gate-sep">→</span>
      <span class="rp-gate-step" :class="{ 'is-done': ticket.status === 'RESOLVED', 'is-current': ticket.status === 'VERIFYING' }">
        G3 交付{{ ticket.status === 'RESOLVED' ? ' · 已交付' : (ticket.status === 'VERIFYING' ? ' · 待交付' : ' · 未开放') }}
      </span>
    </div>

    <el-card v-if="ticket" shadow="never" style="margin-bottom: 16px">
      <template #header>
        <div class="card-head">
          <span class="section-title">状态操作</span>
          <span class="hint-inline">
            当前状态 {{ ticket.status }}<template v-if="latest"> · 最新调查任务 #{{ latest.investigationTaskId }}（{{
              latest.taskStatus
            }}）</template>
          </span>
        </div>
      </template>
      <div class="toolbar" style="margin-bottom: 6px">
        <template v-if="ticket.status === 'OPEN'">
          <el-button @click="openEdit">编辑</el-button>
          <el-button type="primary" :loading="actionBusy" @click="handleStart">启动调查</el-button>
          <el-button type="danger" plain @click="openReject">驳回</el-button>
          <el-button v-if="ticket.investigations.length === 0" type="danger" plain @click="handleDelete">删除</el-button>
        </template>
        <template v-else-if="ticket.status === 'INVESTIGATING'">
          <el-button
            v-if="latest && (latest.taskStatus === 'FAILED' || latest.taskStatus === 'BUDGET_EXCEEDED')"
            type="primary"
            :loading="actionBusy"
            @click="handleStart"
          >
            重试调查
          </el-button>
          <el-button type="danger" plain @click="openReject">驳回</el-button>
        </template>
        <template v-else-if="ticket.status === 'WAITING_REVIEW'">
          <el-button type="primary" :loading="actionBusy" @click="openConfirm">确认根因并进入修复</el-button>
          <el-button :loading="actionBusy" @click="openReinvestigate">退回重新调查</el-button>
          <el-button type="danger" plain @click="openReject">驳回</el-button>
        </template>
        <span v-else-if="ticket.status === 'FIXING'" class="hint-inline">
          G1 已通过；请在下方「补丁审核与交付」卡片完成 G2 审核（批准 / 驳回 / 返工）。
        </span>
        <span v-else-if="ticket.status === 'VERIFYING'" class="hint-inline">
          G2 已批准；请在下方「补丁审核与交付」卡片确认交付。
        </span>
        <span v-else-if="ticket.status === 'RESOLVED'" class="hint-inline">
          工单已交付并解决（终态）；可在下方「补丁审核与交付」卡片导出已交付 .patch。
        </span>
        <span v-else class="hint-inline">当前阶段尚未开放该状态的后续动作。</span>
      </div>
      <div v-if="ticket.status === 'INVESTIGATING'" class="hint-inline">
        调查任务运行中，页面每 2 秒自动刷新；调查任务结论为 CONCLUDED 后由对账任务推进到 WAITING_REVIEW（失败不会自动推进，可重试或驳回）。
      </div>
    </el-card>

    <template v-if="ticket">
      <el-card shadow="never" style="margin-bottom: 16px">
        <template #header>
          <span class="section-title">基本信息</span>
        </template>
        <el-descriptions :column="2" border>
          <el-descriptions-item label="工单号">{{ ticket.ticketNo }}</el-descriptions-item>
          <el-descriptions-item label="状态">{{ ticket.status }}</el-descriptions-item>
          <el-descriptions-item label="优先级">{{ ticket.priority }}</el-descriptions-item>
          <el-descriptions-item label="类型">{{ bugTypeLabel(ticket.bugType) }}</el-descriptions-item>
          <el-descriptions-item label="仓库">{{ ticket.repositoryFullName ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="快照">
            <template v-if="ticket.snapshotId">
              #{{ ticket.snapshotId }} · <span class="mono">{{ ticket.snapshotCommitSha ?? ticket.commitSha }}</span>
            </template>
            <template v-else>未关联</template>
          </el-descriptions-item>
          <el-descriptions-item label="Commit">
            <span class="mono">{{ ticket.commitSha ?? '-' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="分支">{{ ticket.branch ?? ticket.snapshotBranch ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="TraceId">{{ ticket.traceId ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="环境">{{ ticket.environment ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="提交人">{{ ticket.reporter }}</el-descriptions-item>
          <el-descriptions-item label="负责人">{{ ticket.assignee ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="错误指纹">
            <span class="mono">{{ ticket.errorFingerprint ?? '-' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="乐观锁版本">{{ ticket.lockVersion }}</el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ ticket.createdAt }}</el-descriptions-item>
          <el-descriptions-item label="更新时间">{{ ticket.updatedAt }}</el-descriptions-item>
          <el-descriptions-item v-if="ticket.rejectedReason" label="驳回原因" :span="2">
            {{ ticket.rejectedReason }}
          </el-descriptions-item>
        </el-descriptions>

        <el-collapse style="margin-top: 12px">
          <el-collapse-item title="缺陷描述" name="description">
            <pre class="text-block">{{ ticket.description }}</pre>
          </el-collapse-item>
          <el-collapse-item title="堆栈 / 日志（已脱敏）" name="stack">
            <pre class="text-block">{{ ticket.stackLog ?? '（未提供）' }}</pre>
          </el-collapse-item>
        </el-collapse>
      </el-card>

      <el-card shadow="never" style="margin-bottom: 16px">
        <template #header>
          <div class="card-head">
            <span class="section-title">调查任务</span>
            <el-button
              v-if="ticket.snapshotId"
              size="small"
              type="primary"
              plain
              @click="router.push(`/snapshots/${ticket.snapshotId}/investigations`)"
            >
              打开快照调查页（时间线 / 报告 / Patch）
            </el-button>
          </div>
        </template>
        <el-table :data="ticket.investigations" border empty-text="尚未关联调查任务">
          <el-table-column prop="id" label="关联 ID" width="90" />
          <el-table-column prop="investigationTaskId" label="任务 ID" width="90" />
          <el-table-column prop="relationType" label="关联类型" width="140" />
          <el-table-column label="任务状态" width="140">
            <template #default="{ row }">
              <el-tag :type="taskStatusType(row.taskStatus)" size="small">{{ row.taskStatus }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="stepCount" label="步骤数" width="80" />
          <el-table-column label="耗时" width="110">
            <template #default="{ row }">{{ row.durationMs != null ? `${row.durationMs} ms` : '-' }}</template>
          </el-table-column>
          <el-table-column label="错误" min-width="200">
            <template #default="{ row }">
              <span v-if="row.errorCode" class="mono">{{ row.errorCode }} - {{ row.errorMessage }}</span>
              <span v-else>-</span>
            </template>
          </el-table-column>
          <el-table-column prop="createdBy" label="发起人" width="110" />
          <el-table-column prop="createdAt" label="关联时间" width="180" />
        </el-table>
      </el-card>

      <el-card shadow="never" style="margin-bottom: 16px">
        <template #header>
          <div class="card-head">
            <span class="section-title">业务模块（{{ ticket.businessModules.length }}）</span>
            <div>
              <span class="hint-inline" style="margin-right: 10px">
                仅作业务上下文展示，不注入调查提示词、不作为证据
              </span>
              <el-button size="small" type="primary" plain @click="openLinkModule">关联业务模块</el-button>
            </div>
          </div>
        </template>
        <el-table :data="ticket.businessModules" border empty-text="尚未关联业务模块">
          <el-table-column label="模块" min-width="190">
            <template #default="{ row }">
              <el-link type="primary" @click="router.push(`/modules/${row.moduleId}`)">{{ row.moduleName }}</el-link>
              <div class="hint-inline">{{ row.summary ?? '（无摘要）' }}</div>
            </template>
          </el-table-column>
          <el-table-column label="负责人" width="110">
            <template #default="{ row }">{{ row.owner ?? '-' }}</template>
          </el-table-column>
          <el-table-column prop="assetCount" label="资产" width="70" />
          <el-table-column label="代码关联校验" min-width="270">
            <template #default="{ row }">
              已找到 {{ row.foundCount }} · 未找到 {{ row.notFoundCount }} · 无索引 {{ row.noIndexCount }} ·
              无快照 {{ row.noSnapshotCount }}（共 {{ row.codeRefCount }} 条）
            </template>
          </el-table-column>
          <el-table-column label="关联人 / 时间" width="190">
            <template #default="{ row }">
              <div>{{ row.linkedBy }}</div>
              <div class="hint-inline">{{ row.linkedAt }}</div>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="110" fixed="right">
            <template #default="{ row }">
              <el-button size="small" type="danger" plain @click="handleUnlinkModule(row)">解除关联</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-card>

      <el-card shadow="never" style="margin-bottom: 16px" id="impact-analysis-card">
        <template #header>
          <div class="card-head">
            <span class="section-title">
              影响范围分析
              <template v-if="impact">
                （静态事实 {{ staticItems.length }} · 模型推断 {{ inferenceItems.length }}）
              </template>
            </span>
            <span class="hint-inline">
              静态事实仅来自确定性代码分析；模型推断单独标注；不注入调查提示词、不作为证据
            </span>
          </div>
        </template>

        <div class="toolbar" style="margin-bottom: 8px">
          <el-button type="primary" :loading="impactBusy" @click="handleGenerateImpact">
            生成影响分析（静态）
          </el-button>
          <el-button
            :loading="inferenceBusy"
            :disabled="
              !impact || impact.inferenceStatus === 'PENDING' || impact.inferenceStatus === 'GENERATING'
            "
            @click="handleRequestInference"
          >
            生成模型推断（可选）
          </el-button>
          <el-button :loading="impactLoading" @click="loadImpact(false)">刷新</el-button>
          <span v-if="impact" class="hint-inline">
            基准快照 #{{ impact.baseSnapshotId }}（{{ impact.baseSnapshotCommitSha ?? '-' }}） · 基准索引 job
            {{ impact.baseIndexJobId }} · 生成人 {{ impact.generatedBy }} · {{ impact.createdAt }}
          </span>
        </div>

        <el-alert v-if="impactError" type="error" show-icon :closable="false" style="margin-bottom: 8px">
          <template #title>
            <span>{{ impactError }}</span>
            <el-button size="small" type="danger" plain style="margin-left: 12px" @click="loadImpact(false)">
              重试
            </el-button>
          </template>
        </el-alert>
        <div v-else-if="impactLoading && !impact" class="hint-inline">正在加载影响分析…</div>
        <el-alert
          v-else-if="!impact"
          type="info"
          :closable="false"
          show-icon
          style="margin-bottom: 8px"
          title="尚未生成影响分析（或尚未关联业务模块 / 快照索引未就绪）。点击「生成影响分析（静态）」基于基准索引与确定性映射产出静态事实，不依赖模型。"
        />
        <template v-else>
          <div class="section-title" style="margin-bottom: 4px">
            静态事实（{{ staticItems.length }}）
          </div>
          <div class="hint-inline" style="margin-bottom: 6px">
            仅来自基准索引中 RESOLVED 调用边（上下游调用方 / 被调用方）、工单关联模块与模块资产（API / 数据表 /
            流程 / 文档）映射、测试与配置路径匹配；UNRESOLVED 边不列入；不注入调查提示词、不作为证据。
          </div>
          <el-table
            :data="staticItems"
            border
            stripe
            size="small"
            empty-text="暂无静态事实（需先关联业务模块并完成快照索引）"
          >
            <el-table-column label="类别" width="110">
              <template #default="{ row }">
                <el-tag size="small" :type="impactCategoryTag(row.category)">
                  {{ impactCategoryLabel(row.category) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="标题" min-width="210">
              <template #default="{ row }"><span class="impact-title">{{ row.title }}</span></template>
            </el-table-column>
            <el-table-column label="说明" min-width="250">
              <template #default="{ row }"><span class="impact-detail">{{ row.detail ?? '-' }}</span></template>
            </el-table-column>
            <el-table-column label="证据位置" min-width="220">
              <template #default="{ row }">
                <template v-if="row.evidenceFile">
                  <span class="mono impact-evidence">
                    {{ row.evidenceFile
                    }}<template v-if="row.evidenceStartLine != null">:{{ row.evidenceStartLine }}</template
                    ><template
                      v-if="
                        row.evidenceStartLine != null &&
                        row.evidenceEndLine != null &&
                        row.evidenceEndLine !== row.evidenceStartLine
                      "
                      >-{{ row.evidenceEndLine }}</template
                    >
                  </span>
                  <div v-if="row.evidenceIndexJobId != null" class="hint-inline">
                    索引 job {{ row.evidenceIndexJobId }}
                  </div>
                </template>
                <template v-else-if="row.evidenceRef">
                  <span class="mono impact-evidence">{{ row.evidenceRef }}</span>
                  <div v-if="row.evidenceIndexJobId != null" class="hint-inline">
                    索引 job {{ row.evidenceIndexJobId }}
                  </div>
                </template>
                <span v-else>-</span>
              </template>
            </el-table-column>
            <el-table-column label="相关模块 / 资产" min-width="150">
              <template #default="{ row }">
                <div v-if="row.relatedModuleName">
                  {{ row.relatedModuleName }}
                  <span class="hint-inline">#{{ row.relatedModuleId }}</span>
                </div>
                <div v-if="row.relatedAssetName">
                  {{ row.relatedAssetName }}
                  <span class="hint-inline">#{{ row.relatedAssetId }}</span>
                </div>
                <span v-if="!row.relatedModuleName && !row.relatedAssetName">-</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="96">
              <template #default="{ row }">
                <el-tag size="small" :type="impactItemStatusTag(row.itemStatus)">
                  {{ impactItemStatusLabel(row.itemStatus) }}
                </el-tag>
              </template>
            </el-table-column>
          </el-table>

          <el-divider />

          <div class="card-head" style="margin-bottom: 4px">
            <div class="section-title">模型推断（{{ inferenceItems.length }}）</div>
            <div class="impact-meta">
              <el-tag size="small" :type="inferenceStatusTag(impact.inferenceStatus)">
                {{ inferenceStatusLabel(impact.inferenceStatus) }}
              </el-tag>
              <span class="hint-inline">状态码：{{ impact.inferenceStatus }}</span>
              <span v-if="impact.modelName" class="hint-inline">模型：{{ impact.modelName }}</span>
              <span v-if="impact.inferenceGeneratedAt" class="hint-inline">
                生成时间：{{ impact.inferenceGeneratedAt }}
              </span>
              <span class="hint-inline">
                推断项 {{ impact.inferenceCount }} · 已确认 {{ impact.confirmedCount }}
              </span>
            </div>
          </div>
          <div class="hint-inline" style="margin-bottom: 6px">
            LLM_INFERENCE 仅为模型推断，非确定性事实；人工点击「确认为事实」后转为 HUMAN_CONFIRMED
            并记录确认人（确认后仍留在本分区，不并入静态事实）。
          </div>
          <el-alert
            v-if="impact.inferenceStatus === 'FAILED'"
            type="error"
            show-icon
            :closable="false"
            style="margin-bottom: 6px"
          >
            <template #title>
              模型推断失败：<span class="mono">{{ impact.inferenceErrorCode ?? '-' }}</span>
              - {{ impact.inferenceErrorMessage ?? '（无详细信息）' }}（未生成推断项，静态事实保持不变）
            </template>
          </el-alert>
          <el-alert
            v-else-if="impact.inferenceStatus === 'SKIPPED_NO_LLM'"
            type="warning"
            show-icon
            :closable="false"
            style="margin-bottom: 6px"
            title="未配置模型（SKIPPED_NO_LLM）：未调用模型，未生成任何推断项；静态事实保持不变。"
          />
          <el-alert
            v-else-if="impact.inferenceStatus === 'PENDING' || impact.inferenceStatus === 'GENERATING'"
            type="info"
            show-icon
            :closable="false"
            style="margin-bottom: 6px"
            title="模型推断在后台生成中，页面每 2 秒自动刷新直至完成或失败；静态事实保持不变。"
          />
          <div v-if="impact.inferenceNote" class="hint-inline" style="margin-bottom: 6px">
            推断校验说明：{{ impact.inferenceNote }}
          </div>
          <el-table :data="inferenceItems" border size="small" :empty-text="inferenceEmptyText">
            <el-table-column label="类别" width="110">
              <template #default="{ row }">
                <el-tag size="small" :type="impactCategoryTag(row.category)">
                  {{ impactCategoryLabel(row.category) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="标题" min-width="200">
              <template #default="{ row }"><span class="impact-title">{{ row.title }}</span></template>
            </el-table-column>
            <el-table-column label="说明" min-width="250">
              <template #default="{ row }"><span class="impact-detail">{{ row.detail ?? '-' }}</span></template>
            </el-table-column>
            <el-table-column label="引用位置" min-width="200">
              <template #default="{ row }">
                <template v-if="row.evidenceFile">
                  <span class="mono impact-evidence">
                    {{ row.evidenceFile
                    }}<template v-if="row.evidenceStartLine != null">:{{ row.evidenceStartLine }}</template
                    ><template
                      v-if="
                        row.evidenceStartLine != null &&
                        row.evidenceEndLine != null &&
                        row.evidenceEndLine !== row.evidenceStartLine
                      "
                      >-{{ row.evidenceEndLine }}</template
                    >
                  </span>
                  <div v-if="row.evidenceIndexJobId != null" class="hint-inline">
                    索引 job {{ row.evidenceIndexJobId }}
                  </div>
                </template>
                <span v-else>-</span>
              </template>
            </el-table-column>
            <el-table-column label="状态 / 确认" min-width="170">
              <template #default="{ row }">
                <el-tag size="small" :type="impactItemStatusTag(row.itemStatus)">
                  {{ impactItemStatusLabel(row.itemStatus) }}
                </el-tag>
                <div v-if="row.itemStatus === 'HUMAN_CONFIRMED'" class="hint-inline">
                  确认人 {{ row.confirmedBy ?? '-' }}<template v-if="row.confirmedAt"> · {{ row.confirmedAt }}</template>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="120">
              <template #default="{ row }">
                <el-button
                  v-if="row.itemStatus === 'LLM_INFERENCE'"
                  size="small"
                  type="primary"
                  plain
                  :loading="confirmingItemId === row.id"
                  :disabled="confirmingItemId != null && confirmingItemId !== row.id"
                  @click="handleConfirmImpactItem(row)"
                >
                  确认为事实
                </el-button>
                <span v-else class="hint-inline">无需确认</span>
              </template>
            </el-table-column>
          </el-table>
        </template>
      </el-card>

      <el-card shadow="never" style="margin-bottom: 16px" id="patch-review-card">
        <template #header>
          <div class="card-head">
            <span class="section-title">补丁审核与交付</span>
            <span class="hint-inline">
              G1 确认根因 → G2 补丁审核（批准 / 驳回 / 返工）→ G3 交付（仅导出 .patch，不写目标仓库、不建分支、不提 PR）
            </span>
          </div>
        </template>

        <div class="toolbar" style="margin-bottom: 8px">
          <span v-if="patchReview" class="hint-inline">
            工单状态 {{ patchReview.ticketStatus }} · 乐观锁版本 {{ patchReview.lockVersion }} · 最新调查任务
            <template v-if="patchReview.latestInvestigationTaskId != null">
              #{{ patchReview.latestInvestigationTaskId }}
            </template>
            <template v-else>（未关联）</template>
          </span>
          <el-button :loading="patchReviewLoading" @click="loadPatchReview(false)">刷新</el-button>
        </div>

        <el-alert v-if="patchReviewError" type="error" show-icon :closable="false" style="margin-bottom: 8px">
          <template #title>
            <span>{{ patchReviewError }}</span>
            <el-button size="small" type="danger" plain style="margin-left: 12px" @click="loadPatchReview(false)">
              重试
            </el-button>
          </template>
        </el-alert>
        <div v-else-if="patchReviewLoading && !patchReview" class="hint-inline">正在加载补丁审核与交付…</div>
        <el-alert
          v-else-if="!patchReview"
          type="info"
          :closable="false"
          show-icon
          title="尚未加载补丁审核与交付信息，请点击「刷新」。"
        />
        <template v-else>
          <el-alert
            v-if="!patchReview.candidate"
            type="info"
            :closable="false"
            show-icon
            style="margin-bottom: 8px"
            title="尚未找到补丁候选（需先在调查任务中生成补丁并完成沙箱验证）。"
          />
          <template v-else>
            <div class="section-title" style="margin-bottom: 4px">当前补丁候选</div>
            <el-descriptions :column="2" border size="small" style="margin-bottom: 8px">
              <el-descriptions-item label="调查任务">
                #{{ patchReview.candidate.investigationTaskId }}
              </el-descriptions-item>
              <el-descriptions-item label="补丁版本">
                #{{ patchReview.candidate.patchSuggestionId }} · v{{ patchReview.candidate.patchVersion }}
                <el-tag
                  size="small"
                  :type="patchStatusTag(patchReview.candidate.patchStatus)"
                  style="margin-left: 6px"
                >
                  {{ patchReview.candidate.patchStatus }}
                </el-tag>
              </el-descriptions-item>
              <el-descriptions-item label="生成模型">
                {{ patchReview.candidate.modelName ?? '-' }}
              </el-descriptions-item>
              <el-descriptions-item label="沙箱验证">
                <template v-if="patchReview.candidate.patchValidationId != null">
                  #{{ patchReview.candidate.patchValidationId }}
                  <el-tag
                    size="small"
                    :type="sandboxStatusTag(patchReview.candidate.validationStatus)"
                    style="margin-left: 6px"
                  >
                    {{ patchReview.candidate.validationStatus }}
                  </el-tag>
                </template>
                <template v-else>尚无沙箱验证记录</template>
              </el-descriptions-item>
              <el-descriptions-item
                v-if="patchReview.candidate.validationErrorCode || patchReview.candidate.validationErrorMessage"
                label="验证错误"
                :span="2"
              >
                <span v-if="patchReview.candidate.validationErrorCode" class="mono">
                  {{ patchReview.candidate.validationErrorCode }}
                </span>
                <template
                  v-if="patchReview.candidate.validationErrorCode && patchReview.candidate.validationErrorMessage"
                >
                  -
                </template>
                {{ patchReview.candidate.validationErrorMessage ?? '（无详细信息）' }}
              </el-descriptions-item>
              <el-descriptions-item label="验证耗时 / 完成时间" :span="2">
                {{
                  patchReview.candidate.validationDurationMs != null
                    ? `${patchReview.candidate.validationDurationMs} ms`
                    : '-'
                }}
                · {{ patchReview.candidate.validationFinishedAt ?? '-' }}
              </el-descriptions-item>
              <el-descriptions-item label="Diff 摘要" :span="2">
                <template v-if="patchReview.candidate.diff">
                  {{ candidateDiffStats.files }} 个文件 · +{{ candidateDiffStats.additions }} / -{{
                    candidateDiffStats.deletions
                  }}
                  行 · SHA-256
                  <span class="mono" :title="patchReview.candidate.diffHash ?? ''">{{
                    shortHash(patchReview.candidate.diffHash)
                  }}</span>
                </template>
                <template v-else>无 diff 内容</template>
              </el-descriptions-item>
            </el-descriptions>
            <el-collapse v-if="patchReview.candidate.diff" style="margin-bottom: 8px">
              <el-collapse-item title="查看 diff 内容" name="patch-diff">
                <pre class="text-block">{{ patchReview.candidate.diff }}</pre>
              </el-collapse-item>
            </el-collapse>
            <div v-if="patchReview.candidate.patchValidationId != null" style="margin-bottom: 12px">
              <div class="section-title" style="margin-bottom: 4px">候选补丁测试质量</div>
              <TestQualityPanel
                :validation-id="patchReview.candidate.patchValidationId"
                :validation-status="patchReview.candidate.validationStatus"
              />
            </div>
          </template>

          <div class="toolbar" style="margin-bottom: 6px">
            <el-button
              type="primary"
              :loading="patchReviewBusy"
              :disabled="!patchReview.canApprove"
              @click="handleApprovePatch"
            >
              批准补丁（G2）
            </el-button>
            <el-button
              :loading="patchReviewBusy"
              :disabled="!patchReview.canReject"
              @click="openReviewDialog('REJECTED')"
            >
              驳回补丁
            </el-button>
            <el-button
              :loading="patchReviewBusy"
              :disabled="!patchReview.canRework"
              @click="openReviewDialog('REWORK_REQUESTED')"
            >
              要求返工
            </el-button>
            <el-button
              type="success"
              :loading="patchReviewBusy"
              :disabled="!patchReview.canDeliver"
              @click="openDeliveryDialog"
            >
              确认交付（G3）
            </el-button>
            <el-button v-if="patchReview.delivery" type="primary" plain @click="handleDownloadDelivery">
              下载已交付 .patch
            </el-button>
          </div>
          <div class="hint-inline" style="margin-bottom: 8px">
            <div v-if="patchReview.approvalBlockReason">批准 / 返工受限：{{ patchReview.approvalBlockReason }}</div>
            <div v-if="patchReview.deliveryBlockReason">交付受限：{{ patchReview.deliveryBlockReason }}</div>
            <div>
              按钮禁用状态仅作界面提示，最终以服务端校验为准；审核人 / 交付人取自顶部「本地操作者」（本地受信标识，非登录认证）。
              批准仅在补丁 READY 且最新沙箱验证为 PASSED 时允许，无豁免通道；驳回与返工必须填写理由。
            </div>
          </div>
          <el-alert v-if="patchReview.delivery" type="success" :closable="false" show-icon style="margin-bottom: 8px">
            <template #title>
              已交付：{{ patchReview.delivery.filename }}（{{ patchReview.delivery.diffBytes }} 字节 · 审核 #{{
                patchReview.delivery.reviewId
              }}
              · 交付人 {{ patchReview.delivery.deliveredBy }} · {{ patchReview.delivery.deliveredAt }}）
            </template>
          </el-alert>

          <div class="section-title" style="margin: 8px 0 4px">审核记录（{{ patchReview.reviews.length }}）</div>
          <el-table :data="patchReview.reviews" border size="small" empty-text="尚无审核记录">
            <el-table-column prop="id" label="ID" width="70" />
            <el-table-column label="结论" width="100">
              <template #default="{ row }">
                <el-tag size="small" :type="patchReviewDecisionTag(row.decision)">
                  {{ patchReviewDecisionLabel(row.decision) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="补丁 / 验证" min-width="150">
              <template #default="{ row }">
                <span class="mono">
                  补丁 #{{ row.patchSuggestionId }} v{{ row.patchVersion }} · 验证 #{{ row.patchValidationId }}
                </span>
              </template>
            </el-table-column>
            <el-table-column label="Diff 哈希" min-width="160">
              <template #default="{ row }">
                <span class="mono" :title="row.diffHash">{{ shortHash(row.diffHash) }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="reviewer" label="审核人" width="110" />
            <el-table-column label="理由" min-width="180">
              <template #default="{ row }">{{ row.reason ?? '-' }}</template>
            </el-table-column>
            <el-table-column prop="createdAt" label="时间" width="180" />
          </el-table>

          <div class="section-title" style="margin: 10px 0 4px">交付记录（{{ patchReview.deliveries.length }}）</div>
          <el-table :data="patchReview.deliveries" border size="small" empty-text="尚无交付记录">
            <el-table-column prop="id" label="ID" width="70" />
            <el-table-column prop="reviewId" label="审核 ID" width="86" />
            <el-table-column label="补丁 / 验证" min-width="150">
              <template #default="{ row }">
                <span class="mono">
                  补丁 #{{ row.patchSuggestionId }} v{{ row.patchVersion }} · 验证 #{{ row.patchValidationId }}
                </span>
              </template>
            </el-table-column>
            <el-table-column label="文件名" min-width="200">
              <template #default="{ row }"><span class="mono">{{ row.filename }}</span></template>
            </el-table-column>
            <el-table-column prop="diffBytes" label="字节" width="90" />
            <el-table-column label="Diff 哈希" min-width="160">
              <template #default="{ row }">
                <span class="mono" :title="row.diffHash">{{ shortHash(row.diffHash) }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="deliveredBy" label="交付人" width="110" />
            <el-table-column prop="deliveredAt" label="交付时间" width="180" />
          </el-table>
        </template>
      </el-card>

      <el-card shadow="never" style="margin-bottom: 16px" id="pull-request-card">
        <template #header>
          <div class="card-head">
            <span class="section-title">G4 Pull Request 与 CI</span>
            <span class="hint-inline">
              人工显式触发：仅 G2 已批准 + G3 已交付的补丁可创建 PR（目标仓库、基线 commit、分支名均由服务端解析）；触发人为本地受信标识，非登录认证
            </span>
          </div>
        </template>

        <div class="toolbar" style="margin-bottom: 8px">
          <span v-if="pullRequest" class="hint-inline">
            工单状态 {{ pullRequest.ticketStatus }} · 目标仓库 {{ pullRequest.repositoryFullName ?? '-' }}
            <template v-if="pullRequest.baseBranch">
              · 基线 {{ pullRequest.baseBranch }}@{{ (pullRequest.baseCommitSha ?? '').slice(0, 12) }}
            </template>
            · Token {{ pullRequest.tokenConfigured ? '已配置' : '未配置' }} · 白名单
            {{ pullRequest.repositoryAllowed ? '允许' : '不允许' }}
          </span>
          <el-button :loading="pullRequestLoading" @click="loadPullRequest(false)">刷新</el-button>
        </div>

        <el-alert v-if="pullRequestError" type="error" show-icon :closable="false" style="margin-bottom: 8px">
          <template #title>
            <span>{{ pullRequestError }}</span>
            <el-button size="small" type="danger" plain style="margin-left: 12px" @click="retryPullRequest">
              重试
            </el-button>
          </template>
        </el-alert>
        <div v-if="pullRequestLoading && !pullRequest" class="hint-inline">正在加载 Pull Request 与 CI 信息…</div>
        <el-alert
          v-else-if="!pullRequest && !pullRequestError"
          type="info"
          :closable="false"
          show-icon
          title="尚未加载 Pull Request 与 CI 信息，请点击「刷新」。"
        />

        <template v-if="pullRequest">
          <el-descriptions :column="2" border size="small" style="margin-bottom: 8px">
            <el-descriptions-item label="G4 可触发">
              <el-tag size="small" :type="pullRequest.canCreate ? 'success' : 'info'">
                {{ pullRequest.canCreate ? '可创建 PR' : '不可创建' }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="候选分支">
              <span class="mono">{{ pullRequest.branchNameCandidate ?? '-' }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="交付 / 审核" :span="2">
              <template v-if="pullRequest.deliveryId != null">
                交付 #{{ pullRequest.deliveryId }} · 审核 #{{ pullRequest.reviewId }} · 补丁 #{{
                  pullRequest.patchSuggestionId
                }}
                v{{ pullRequest.patchVersion }} · 验证 {{ pullRequest.validationStatus ?? '-' }}
                <template v-if="pullRequest.patchValidationId != null">#{{ pullRequest.patchValidationId }}</template>
                · Diff 哈希
                <span class="mono" :title="pullRequest.diffHash ?? ''">{{ shortHash(pullRequest.diffHash) }}</span>
              </template>
              <template v-else>尚无 G3 交付记录</template>
            </el-descriptions-item>
          </el-descriptions>

          <el-alert
            v-if="!pullRequest.canCreate && pullRequest.createBlockReason"
            type="warning"
            :closable="false"
            show-icon
            style="margin-bottom: 8px"
            :title="`不可创建 PR：${pullRequest.createBlockReason}`"
          />
          <div v-if="pullRequest.canCreate" class="toolbar" style="margin-bottom: 8px">
            <el-button type="primary" :loading="pullRequestBusy" @click="openPullRequestDialog">
              创建 Pull Request（G4）
            </el-button>
            <span class="hint-inline">将在目标仓库新建分支并创建 PR；不会自动合并、不会自动应用补丁。</span>
          </div>

          <template v-if="pullRequest.pullRequest">
            <el-alert type="success" :closable="false" show-icon style="margin-bottom: 8px">
              <template #title>
                PR #{{ pullRequest.pullRequest.prNumber }} ·
                <a :href="pullRequest.pullRequest.prUrl" target="_blank" rel="noopener noreferrer">
                  {{ pullRequest.pullRequest.prUrl }}
                </a>
              </template>
            </el-alert>
            <el-descriptions :column="2" border size="small">
              <el-descriptions-item label="PR 状态">
                <el-tag size="small" :type="prStateTag(pullRequest.pullRequest.prState)">
                  {{ pullRequest.pullRequest.prState }}
                </el-tag>
              </el-descriptions-item>
              <el-descriptions-item label="CI 状态">
                <el-tag size="small" :type="ciStatusTag(pullRequest.pullRequest.ciStatus)">
                  {{ pullRequest.pullRequest.ciStatus }}
                </el-tag>
                <el-button
                  size="small"
                  style="margin-left: 8px"
                  :loading="pullRequestRefreshBusy"
                  @click="handleRefreshPullRequest"
                >
                  刷新 CI 状态
                </el-button>
              </el-descriptions-item>
              <el-descriptions-item label="分支 / Commit" :span="2">
                <span class="mono">{{ pullRequest.pullRequest.branchName }}</span>
                <span class="mono" style="margin-left: 8px" :title="pullRequest.pullRequest.commitSha">
                  {{ (pullRequest.pullRequest.commitSha ?? '').slice(0, 12) }}
                </span>
              </el-descriptions-item>
              <el-descriptions-item label="基线" :span="2">
                <span class="mono">
                  {{ pullRequest.pullRequest.baseBranch }}@{{ pullRequest.pullRequest.baseCommitSha }}
                </span>
              </el-descriptions-item>
              <el-descriptions-item label="Diff 哈希" :span="2">
                <span class="mono" :title="pullRequest.pullRequest.diffHash">
                  {{ pullRequest.pullRequest.diffHash }}
                </span>
              </el-descriptions-item>
              <el-descriptions-item label="CI 摘要" :span="2">
                {{ pullRequest.pullRequest.ciSummary ?? '-' }}
                <span class="hint-inline" style="margin-left: 8px">
                  最近检查 {{ pullRequest.pullRequest.ciCheckedAt ?? '尚未刷新' }}
                </span>
              </el-descriptions-item>
              <el-descriptions-item label="创建人 / 时间" :span="2">
                {{ pullRequest.pullRequest.createdBy }} · {{ pullRequest.pullRequest.createdAt }}
              </el-descriptions-item>
            </el-descriptions>
            <div class="hint-inline" style="margin-top: 6px">
              CI 状态仅在手动刷新或页面加载时 PENDING 自动刷新一次时更新；本期不做 webhook 与后台定时轮询。
            </div>
          </template>
          <el-alert
            v-else
            type="info"
            :closable="false"
            show-icon
            title="该工单尚未创建 Pull Request。"
          />
        </template>
      </el-card>

      <PatchRepairPanel v-if="ticket" :ticket-id="ticketId" />

      <SimilarKnowledgePanel v-if="ticket" :ticket-id="ticketId" />

      <el-card shadow="never" style="margin-bottom: 16px">
        <template #header>
          <span class="section-title">评论（{{ ticket.comments.length }}）</span>
        </template>
        <div v-if="ticket.comments.length === 0" class="hint-inline" style="margin-bottom: 10px">暂无评论</div>
        <div v-for="c in ticket.comments" :key="c.id" class="comment-item">
          <div class="comment-head">
            <strong>{{ c.author }}</strong>
            <el-tag size="small" :type="commentTypeTag(c.commentType)">{{ commentTypeLabel(c.commentType) }}</el-tag>
            <span class="comment-time">{{ c.createdAt }}</span>
          </div>
          <pre class="comment-body">{{ c.content }}</pre>
        </div>
        <el-divider />
        <el-input
          v-model="newComment"
          type="textarea"
          :rows="3"
          maxlength="2000"
          show-word-limit
          placeholder="添加评论（最多 2000 字符，入库前脱敏）"
        />
        <div style="margin-top: 8px">
          <el-button type="primary" :loading="actionBusy" @click="handleAddComment">发表评论</el-button>
        </div>
      </el-card>

      <el-card shadow="never" style="margin-bottom: 16px">
        <template #header>
          <div class="card-head">
            <span class="section-title">审计日志（{{ audits.length }}）</span>
            <span class="hint-inline">只追加，无修改/删除入口</span>
          </div>
        </template>
        <el-table :data="audits" border size="small">
          <el-table-column prop="id" label="ID" width="70" />
          <el-table-column prop="action" label="动作" width="200" />
          <el-table-column label="状态变化" width="200">
            <template #default="{ row }">
              <span class="mono">{{ row.fromState ?? '-' }} → {{ row.toState ?? '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="操作者" width="180">
            <template #default="{ row }">{{ row.actorType }} / {{ row.actor }}</template>
          </el-table-column>
          <el-table-column prop="detailJson" label="详情" min-width="240" show-overflow-tooltip />
          <el-table-column prop="createdAt" label="时间" width="190" />
        </el-table>
      </el-card>
    </template>

    <el-dialog v-model="linkVisible" title="关联业务模块（不改工单状态）" width="620px" :close-on-click-modal="false">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        style="margin-bottom: 12px"
        title="仅可选择同一仓库的业务模块；关联/解除不会修改工单状态与 lockVersion，但会写入审计（from_state = to_state）。"
      />
      <el-alert v-if="linkError" type="error" show-icon :closable="false">
        <template #title>
          <span>{{ linkError }}</span>
          <el-button size="small" type="danger" plain style="margin-left: 12px" @click="loadLinkCandidates">
            重试
          </el-button>
        </template>
      </el-alert>
      <div v-else-if="linkLoading" class="hint-inline">正在加载同仓库业务模块…</div>
      <template v-else>
        <el-alert
          v-if="linkCandidates.length === 0"
          type="info"
          :closable="false"
          show-icon
          title="该仓库暂无其他可关联的业务模块（已成功加载，非加载失败）"
        />
        <el-form v-else label-width="88px">
          <el-form-item label="业务模块" required>
            <el-select v-model="linkModuleId" placeholder="选择同仓库业务模块" style="width: 100%">
              <el-option
                v-for="m in linkCandidates"
                :key="m.id"
                :label="`${m.name} · ${m.assetCount} 资产 / ${m.codeRefCount} 代码关联`"
                :value="m.id"
              />
            </el-select>
          </el-form-item>
        </el-form>
      </template>
      <template #footer>
        <el-button @click="linkVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="actionBusy"
          :disabled="linkError !== '' || linkLoading || linkModuleId == null"
          @click="submitLinkModule"
        >
          关联
        </el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="editVisible" title="编辑工单（仅 OPEN 状态）" width="760px" :close-on-click-modal="false">
      <el-form label-width="96px">
        <el-form-item label="仓库" required>
          <el-select v-model="editForm.repositoryId" style="width: 100%" @change="handleEditRepositoryChange">
            <el-option v-for="r in repositories" :key="r.id" :label="r.fullName" :value="r.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="快照">
          <el-select v-model="editForm.snapshotId" clearable placeholder="选择快照（优先于 Commit 前缀）" style="width: 100%">
            <el-option
              v-for="s in editSnapshots"
              :key="s.id"
              :label="`#${s.id} · ${s.commitSha.slice(0, 12)} · ${s.branch}`"
              :value="s.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="Commit">
          <el-input v-model="editForm.commitSha" placeholder="7-40 位十六进制 Commit 前缀" :disabled="editForm.snapshotId != null" />
        </el-form-item>
        <el-form-item label="标题" required>
          <el-input v-model="editForm.title" maxlength="200" show-word-limit />
        </el-form-item>
        <el-form-item label="优先级 / 类型" required>
          <el-select v-model="editForm.priority" style="width: 120px; margin-right: 12px">
            <el-option v-for="p in priorityOptions" :key="p" :label="p" :value="p" />
          </el-select>
          <el-select v-model="editForm.bugType" style="width: 180px">
            <el-option v-for="t in bugTypeOptions" :key="t.value" :label="t.label" :value="t.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="描述" required>
          <el-input v-model="editForm.description" type="textarea" :rows="4" maxlength="10000" show-word-limit />
        </el-form-item>
        <el-form-item label="堆栈日志">
          <el-input v-model="editForm.stackLog" type="textarea" :rows="5" maxlength="20000" show-word-limit />
        </el-form-item>
        <el-form-item label="TraceId / 环境">
          <el-input v-model="editForm.traceId" style="width: 48%; margin-right: 12px" />
          <el-input v-model="editForm.environment" style="width: 48%" />
        </el-form-item>
        <el-form-item label="负责人">
          <el-input v-model="editForm.assignee" placeholder="可选" style="width: 260px" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="actionBusy" @click="submitEdit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="confirmVisible" title="确认根因并进入修复（G1 人工确认）" width="560px" :close-on-click-modal="false">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="确认后工单进入 FIXING，并记录审计；后续补丁审核与交付见下方「补丁审核与交付」卡片。"
        style="margin-bottom: 12px"
      />
      <el-form label-width="88px">
        <el-form-item label="确认人" required>
          <el-input v-model="confirmForm.reviewer" maxlength="64" />
        </el-form-item>
        <el-form-item label="确认意见">
          <el-input v-model="confirmForm.comment" type="textarea" :rows="4" maxlength="1000" show-word-limit />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="confirmVisible = false">取消</el-button>
        <el-button type="primary" :loading="actionBusy" @click="submitConfirm">确认根因</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="reinvestigateVisible" title="退回重新调查" width="560px" :close-on-click-modal="false">
      <el-form label-width="88px">
        <el-form-item label="操作者" required>
          <el-input v-model="reasonForm.operator" maxlength="64" />
        </el-form-item>
        <el-form-item label="退回原因" required>
          <el-input v-model="reasonForm.reason" type="textarea" :rows="4" maxlength="500" show-word-limit />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="reinvestigateVisible = false">取消</el-button>
        <el-button type="primary" :loading="actionBusy" @click="submitReinvestigate">提交并重新调查</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="rejectVisible" title="驳回工单" width="560px" :close-on-click-modal="false">
      <el-form label-width="88px">
        <el-form-item label="操作者" required>
          <el-input v-model="reasonForm.operator" maxlength="64" />
        </el-form-item>
        <el-form-item label="驳回原因" required>
          <el-input v-model="reasonForm.reason" type="textarea" :rows="4" maxlength="500" show-word-limit />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="rejectVisible = false">取消</el-button>
        <el-button type="danger" :loading="actionBusy" @click="submitReject">确认驳回</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="reviewDialogVisible"
      :title="reviewDialogMode === 'REJECTED' ? '驳回补丁（G2）' : '要求返工（G2）'"
      width="560px"
      :close-on-click-modal="false"
    >
      <el-alert
        type="info"
        :closable="false"
        show-icon
        style="margin-bottom: 12px"
        :title="
          reviewDialogMode === 'REJECTED'
            ? '驳回后工单保持 FIXING（lockVersion 递增），写入审核记录与审计；需生成新补丁版本或重新沙箱验证后才能再次审核。'
            : '返工后工单从 FIXING 回到 WAITING_REVIEW，需重新确认根因后再进入修复；写入审核记录与审计。'
        "
      />
      <el-form label-width="88px">
        <el-form-item label="审核人" required>
          <el-input v-model="reviewForm.reviewer" maxlength="64" readonly placeholder="取自顶部本地操作者" />
          <div class="hint-inline">取自顶部「本地操作者」（本地受信标识，非登录认证）</div>
        </el-form-item>
        <el-form-item :label="reviewDialogMode === 'REJECTED' ? '驳回理由' : '返工理由'" required>
          <el-input
            v-model="reviewForm.reason"
            type="textarea"
            :rows="4"
            maxlength="500"
            show-word-limit
            placeholder="必填（入库前脱敏）"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="reviewDialogVisible = false">取消</el-button>
        <el-button
          :type="reviewDialogMode === 'REJECTED' ? 'danger' : 'warning'"
          :loading="patchReviewBusy"
          @click="submitReviewDialog"
        >
          {{ reviewDialogMode === 'REJECTED' ? '确认驳回补丁' : '确认要求返工' }}
        </el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="deliveryDialogVisible" title="确认交付（G3）" width="560px" :close-on-click-modal="false">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        style="margin-bottom: 12px"
        title="交付后工单从 VERIFYING 进入 RESOLVED 终态，并写入交付记录与审计；仅导出已批准补丁的 .patch 文件，不写目标仓库、不建分支、不提 PR。"
      />
      <el-form label-width="88px">
        <el-form-item label="交付人" required>
          <el-input v-model="deliveryForm.deliveredBy" maxlength="64" readonly placeholder="取自顶部本地操作者" />
          <div class="hint-inline">取自顶部「本地操作者」（本地受信标识，非登录认证）</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="deliveryDialogVisible = false">取消</el-button>
        <el-button type="success" :loading="patchReviewBusy" @click="submitDelivery">确认交付</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="pullRequestDialogVisible"
      title="创建 Pull Request（G4）"
      width="600px"
      :close-on-click-modal="false"
    >
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        style="margin-bottom: 12px"
        title="将在目标仓库创建新分支、推送已批准补丁提交并创建 PR（不 force、不自动合并、不自动应用补丁）；不会修改 RepoPilot 本仓库。"
      />
      <el-descriptions v-if="pullRequest" :column="1" border size="small" style="margin-bottom: 12px">
        <el-descriptions-item label="目标仓库">{{ pullRequest.repositoryFullName ?? '-' }}</el-descriptions-item>
        <el-descriptions-item label="基线">
          <span class="mono">{{ pullRequest.baseBranch }}@{{ pullRequest.baseCommitSha }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="新分支">
          <span class="mono">{{ pullRequest.branchNameCandidate }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="触发人">
          {{ pullRequestForm.requestedBy }}（本地受信标识，非登录认证）
        </el-descriptions-item>
      </el-descriptions>
      <el-alert
        v-if="pullRequestCreateError"
        type="error"
        :closable="false"
        show-icon
        style="margin-bottom: 12px"
      >
        <template #title>
          <span>创建 Pull Request 失败：{{ pullRequestCreateError }}</span>
          <el-button
            size="small"
            type="danger"
            plain
            style="margin-left: 12px"
            :loading="pullRequestBusy"
            @click="submitCreatePullRequest"
          >
            重试
          </el-button>
        </template>
      </el-alert>
      <template #footer>
        <el-button @click="pullRequestDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="pullRequestBusy" @click="submitCreatePullRequest">
          确认创建 PR
        </el-button>
      </template>
    </el-dialog>

    <RuntimeEvidencePanel v-if="ticket" :ticket-id="ticketId" />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { listRepositories, listSnapshots } from '../api/repositories'
import {
  linkTicketModule,
  listBusinessModules,
  unlinkTicketModule
} from '../api/businessModules'
import { ApiError } from '../api/http'
import {
  confirmImpactInferenceItem,
  generateImpactAnalysis,
  getLatestImpactAnalysis,
  requestImpactInference
} from '../api/impactAnalysis'
import {
  confirmPatchDelivery,
  getTicketPatchReview,
  patchDeliveryDownloadUrl,
  submitPatchReview
} from '../api/patchReviews'
import {
  createTicketPullRequest,
  getTicketPullRequest,
  refreshTicketPullRequest
} from '../api/pullRequests'
import {
  addComment,
  confirmRootCause,
  deleteTicket,
  getTicket,
  listAudits,
  reinvestigate,
  rejectTicket,
  startInvestigation,
  updateTicket
} from '../api/tickets'
import type {
  BusinessModuleSummaryView,
  ImpactAnalysisView,
  ImpactItemView,
  RepositoryView,
  SnapshotView,
  TicketAuditView,
  TicketBugType,
  TicketDetailView,
  TicketPatchReviewView,
  TicketPriority,
  TicketPullRequestView,
  TicketBusinessModuleView
} from '../api/types'
import { errorText } from '../utils/format'
import {
  impactCategoryLabel,
  impactCategoryTag,
  impactItemStatusLabel,
  impactItemStatusTag,
  inferenceStatusLabel,
  inferenceStatusTag
} from '../utils/impact'
import {
  diffStats,
  patchReviewDecisionLabel,
  patchReviewDecisionTag,
  patchStatusTag,
  sandboxStatusTag,
  shortHash
} from '../utils/patchReview'
import { bugTypeLabel, bugTypeOptions, priorityOptions, ticketStatusType } from '../utils/ticket'
import TestQualityPanel from '../components/TestQualityPanel.vue'
import SimilarKnowledgePanel from '../components/SimilarKnowledgePanel.vue'
import RuntimeEvidencePanel from '../components/RuntimeEvidencePanel.vue'
import PatchRepairPanel from '../components/PatchRepairPanel.vue'

const route = useRoute()
const router = useRouter()
const ticketId = computed(() => Number(route.params.id))

const ticket = ref<TicketDetailView | null>(null)
const audits = ref<TicketAuditView[]>([])
const loading = ref(false)
const actionBusy = ref(false)
const loadError = ref('')
const newComment = ref('')
const operator = ref(localStorage.getItem('repopilot.operator') ?? '')

const repositories = ref<RepositoryView[]>([])
const editSnapshots = ref<SnapshotView[]>([])

const editVisible = ref(false)
const editForm = reactive({
  repositoryId: null as number | null,
  snapshotId: null as number | null,
  commitSha: '',
  title: '',
  description: '',
  priority: 'P1' as TicketPriority,
  bugType: 'FUNCTIONAL' as TicketBugType,
  stackLog: '',
  traceId: '',
  environment: '',
  assignee: ''
})

const linkVisible = ref(false)
const linkModuleId = ref<number | null>(null)
const linkCandidates = ref<BusinessModuleSummaryView[]>([])
const linkLoading = ref(false)
const linkError = ref('')

const impact = ref<ImpactAnalysisView | null>(null)
const impactError = ref('')
const impactLoading = ref(false)
const impactBusy = ref(false)
const inferenceBusy = ref(false)
const confirmingItemId = ref<number | null>(null)

const patchReview = ref<TicketPatchReviewView | null>(null)
const patchReviewError = ref('')
const patchReviewLoading = ref(false)
const patchReviewBusy = ref(false)
const reviewDialogVisible = ref(false)
const reviewDialogMode = ref<'REJECTED' | 'REWORK_REQUESTED'>('REJECTED')
const reviewForm = reactive({ reviewer: '', reason: '' })
const deliveryDialogVisible = ref(false)
const deliveryForm = reactive({ deliveredBy: '' })

const pullRequest = ref<TicketPullRequestView | null>(null)
const pullRequestError = ref('')
const pullRequestErrorKind = ref<'load' | 'refresh'>('load')
const pullRequestCreateError = ref('')
const pullRequestLoading = ref(false)
const pullRequestBusy = ref(false)
const pullRequestRefreshBusy = ref(false)
const pullRequestDialogVisible = ref(false)
const pullRequestForm = reactive({ requestedBy: '' })
let prAutoRefreshed = false

const confirmVisible = ref(false)
const confirmForm = reactive({ reviewer: '', comment: '' })
const reinvestigateVisible = ref(false)
const rejectVisible = ref(false)
const reasonForm = reactive({ operator: '', reason: '' })

let pollTimer: ReturnType<typeof setInterval> | undefined
let impactPollTimer: ReturnType<typeof setInterval> | undefined
let unmounted = false
let editBaseLockVersion = 0

const latest = computed(() => ticket.value?.latestInvestigation ?? null)
// Keep polling for the whole INVESTIGATING phase: after the task reaches CONCLUDED the ticket
// is only advanced to WAITING_REVIEW by the reconcile job, which the page must observe.
const shouldPoll = computed(() => ticket.value?.status === 'INVESTIGATING')

const staticItems = computed(() =>
  (impact.value?.items ?? []).filter((item) => item.itemStatus === 'STATIC_FACT')
)
const inferenceItems = computed(() =>
  (impact.value?.items ?? []).filter(
    (item) => item.itemStatus === 'LLM_INFERENCE' || item.itemStatus === 'HUMAN_CONFIRMED'
  )
)
const inferenceEmptyText = computed(() => {
  const status = impact.value?.inferenceStatus
  if (status === 'SKIPPED_NO_LLM') return '未配置模型，未生成任何推断项（静态事实保持不变）'
  if (status === 'FAILED') return '模型推断失败，未生成任何推断项（静态事实保持不变）'
  if (status === 'PENDING' || status === 'GENERATING') return '模型推断生成中，完成后自动刷新'
  return '尚未生成模型推断（可选）'
})
const candidateDiffStats = computed(() => diffStats(patchReview.value?.candidate?.diff))

watch(operator, (value) => {
  localStorage.setItem('repopilot.operator', value)
})

function taskStatusType(status: string | null | undefined): 'success' | 'danger' | 'warning' | 'info' {
  switch (status) {
    case 'CONCLUDED':
      return 'success'
    case 'FAILED':
    case 'BUDGET_EXCEEDED':
      return 'danger'
    case 'PENDING':
    case 'INVESTIGATING':
      return 'warning'
    default:
      return 'info'
  }
}

function commentTypeLabel(type: string): string {
  switch (type) {
    case 'ROOT_CAUSE_CONFIRM':
      return '根因确认'
    case 'REJECT_NOTE':
      return '驳回说明'
    default:
      return '评论'
  }
}

function commentTypeTag(type: string): 'success' | 'danger' | 'info' {
  if (type === 'ROOT_CAUSE_CONFIRM') return 'success'
  if (type === 'REJECT_NOTE') return 'danger'
  return 'info'
}

function schedulePolling() {
  if (pollTimer !== undefined) {
    clearInterval(pollTimer)
    pollTimer = undefined
  }
  if (unmounted) {
    return
  }
  if (shouldPoll.value) {
    pollTimer = setInterval(() => {
      void loadAll(true)
    }, 2000)
  }
}

async function loadAll(silent: boolean) {
  const id = ticketId.value
  if (!silent) {
    loading.value = true
    loadError.value = ''
  }
  try {
    const [detail, auditList] = await Promise.all([getTicket(id), listAudits(id, 200)])
    if (unmounted || id !== ticketId.value) {
      return
    }
    ticket.value = detail
    audits.value = auditList
    // Only load on explicit (non-polling) refreshes: silent ticket polls must not add extra
    // impact-analysis requests; in-flight inference has its own 2s polling timer.
    if (!silent) {
      void loadImpact(false)
      void loadPatchReview(false)
      void loadPullRequest(false)
    }
  } catch (e) {
    if (!silent && !unmounted) {
      loadError.value = `加载工单失败：${errorText(e)}`
    }
  } finally {
    if (!silent) {
      loading.value = false
    }
    if (!unmounted) {
      schedulePolling()
    }
  }
}

function clearImpactPolling() {
  if (impactPollTimer !== undefined) {
    clearInterval(impactPollTimer)
    impactPollTimer = undefined
  }
}

function scheduleImpactPolling() {
  clearImpactPolling()
  if (unmounted) {
    return
  }
  const status = impact.value?.inferenceStatus
  if (
    impactError.value === '' &&
    impact.value != null &&
    (status === 'PENDING' || status === 'GENERATING')
  ) {
    impactPollTimer = setInterval(() => {
      void loadImpact(true)
    }, 2000)
  }
}

async function loadImpact(silent: boolean) {
  const id = ticketId.value
  if (!Number.isFinite(id) || id <= 0) {
    return
  }
  if (!silent) {
    impactLoading.value = true
  }
  try {
    const view = await getLatestImpactAnalysis(id)
    if (unmounted || id !== ticketId.value) {
      return
    }
    impact.value = view
    impactError.value = ''
  } catch (e) {
    if (unmounted || id !== ticketId.value) {
      return
    }
    if (e instanceof ApiError && e.code === 'IMPACT_ANALYSIS_NOT_FOUND') {
      impact.value = null
      impactError.value = ''
    } else {
      // Keep the previous analysis hidden behind the error alert: do not render an empty
      // state that would falsely claim no impact analysis exists.
      impactError.value = `加载影响分析失败：${errorText(e)}`
    }
  } finally {
    if (!silent) {
      impactLoading.value = false
    }
    if (!unmounted && id === ticketId.value) {
      scheduleImpactPolling()
    }
  }
}

async function handleGenerateImpact() {
  const op = requireOperator()
  if (!op) return
  const id = ticketId.value
  impactBusy.value = true
  try {
    const view = await generateImpactAnalysis(id, op)
    if (unmounted || id !== ticketId.value) return
    impact.value = view
    impactError.value = ''
    ElMessage.success('已生成影响分析（静态事实）')
    scheduleImpactPolling()
    await loadAll(false)
  } catch (e) {
    if (id === ticketId.value) {
      ElMessage.error(`生成影响分析失败：${errorText(e)}`)
    }
  } finally {
    impactBusy.value = false
  }
}

async function handleRequestInference() {
  const op = requireOperator()
  if (!op) return
  const current = impact.value
  if (!current) {
    ElMessage.warning('请先生成影响分析（静态）')
    return
  }
  const id = ticketId.value
  inferenceBusy.value = true
  try {
    const view = await requestImpactInference(current.id, op)
    if (unmounted || id !== ticketId.value) return
    impact.value = view
    impactError.value = ''
    if (view.inferenceStatus === 'SKIPPED_NO_LLM') {
      ElMessage.warning('未配置模型：已跳过推断，未生成任何推断项；静态事实保持不变')
    } else if (view.inferenceStatus === 'FAILED') {
      ElMessage.error(`模型推断失败：${view.inferenceErrorMessage ?? view.inferenceErrorCode ?? '未知原因'}`)
    } else if (view.inferenceStatus === 'READY') {
      ElMessage.success('模型推断结果已就绪')
    } else {
      ElMessage.success('已提交模型推断，页面将自动刷新结果')
    }
    scheduleImpactPolling()
  } catch (e) {
    if (id === ticketId.value) {
      ElMessage.error(`请求模型推断失败：${errorText(e)}`)
    }
  } finally {
    inferenceBusy.value = false
  }
}

async function handleConfirmImpactItem(row: ImpactItemView) {
  const op = requireOperator()
  if (!op) return
  const current = impact.value
  if (!current) return
  if (row.itemStatus !== 'LLM_INFERENCE') {
    ElMessage.warning('仅模型推断项可人工确认')
    return
  }
  const id = ticketId.value
  confirmingItemId.value = row.id
  try {
    const view = await confirmImpactInferenceItem(current.id, row.id, op)
    if (unmounted || id !== ticketId.value) return
    impact.value = view
    impactError.value = ''
    ElMessage.success('已将推断项确认为人工确认事实')
    await loadAll(false)
  } catch (e) {
    if (id === ticketId.value) {
      ElMessage.error(`确认失败：${errorText(e)}`)
    }
  } finally {
    confirmingItemId.value = null
  }
}

async function loadPatchReview(silent: boolean) {
  const id = ticketId.value
  if (!Number.isFinite(id) || id <= 0) {
    return
  }
  if (!silent) {
    patchReviewLoading.value = true
  }
  try {
    const view = await getTicketPatchReview(id)
    if (unmounted || id !== ticketId.value) {
      return
    }
    patchReview.value = view
    patchReviewError.value = ''
  } catch (e) {
    if (unmounted || id !== ticketId.value) {
      return
    }
    // Keep the error alert visible instead of rendering an empty state that would falsely
    // claim there is no patch review / delivery data (including a missing/deleted ticket).
    patchReviewError.value = `加载补丁审核与交付失败：${errorText(e)}`
  } finally {
    if (!silent) {
      patchReviewLoading.value = false
    }
  }
}

function applyPatchReview(view: TicketPatchReviewView) {
  patchReview.value = view
  patchReviewError.value = ''
}

async function handleApprovePatch() {
  const op = requireOperator()
  if (!op) return
  const current = patchReview.value
  if (!current) return
  if (!current.canApprove) {
    ElMessage.warning(current.approvalBlockReason ?? '当前不可批准补丁（以服务端校验为准）')
    return
  }
  const version = current.candidate?.patchVersion ?? '?'
  try {
    await ElMessageBox.confirm(
      `确认批准补丁 v${version}？批准后工单进入 VERIFYING，并在本卡片确认交付（仅导出 .patch，不写目标仓库）。`,
      '批准补丁（G2）',
      { type: 'warning', confirmButtonText: '批准', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  const id = ticketId.value
  patchReviewBusy.value = true
  try {
    const view = await submitPatchReview(id, { decision: 'APPROVED', reviewer: op })
    if (unmounted || id !== ticketId.value) return
    applyPatchReview(view)
    ElMessage.success('已批准补丁，工单进入 VERIFYING')
    await loadAll(false)
  } catch (e) {
    if (id === ticketId.value) {
      ElMessage.error(`批准失败：${errorText(e)}`)
    }
  } finally {
    patchReviewBusy.value = false
  }
}

function openReviewDialog(mode: 'REJECTED' | 'REWORK_REQUESTED') {
  const op = requireOperator()
  if (!op) return
  const current = patchReview.value
  if (!current) return
  if (mode === 'REJECTED' && !current.canReject) {
    ElMessage.warning(current.approvalBlockReason ?? '当前不可驳回补丁（以服务端校验为准）')
    return
  }
  if (mode === 'REWORK_REQUESTED' && !current.canRework) {
    ElMessage.warning(current.approvalBlockReason ?? '当前不可要求返工（以服务端校验为准）')
    return
  }
  reviewDialogMode.value = mode
  reviewForm.reviewer = op
  reviewForm.reason = ''
  reviewDialogVisible.value = true
}

async function submitReviewDialog() {
  const decision = reviewDialogMode.value
  const reviewer = reviewForm.reviewer.trim()
  if (!reviewer) {
    ElMessage.warning('请填写审核人')
    return
  }
  if (!reviewForm.reason.trim()) {
    ElMessage.warning(decision === 'REJECTED' ? '请填写驳回理由' : '请填写返工理由')
    return
  }
  const id = ticketId.value
  patchReviewBusy.value = true
  try {
    const view = await submitPatchReview(id, {
      decision,
      reviewer,
      reason: reviewForm.reason
    })
    if (unmounted || id !== ticketId.value) return
    applyPatchReview(view)
    reviewDialogVisible.value = false
    ElMessage.success(
      decision === 'REJECTED' ? '已驳回补丁（工单保持 FIXING）' : '已要求返工（工单回到 WAITING_REVIEW）'
    )
    await loadAll(false)
  } catch (e) {
    if (id === ticketId.value) {
      ElMessage.error(`${decision === 'REJECTED' ? '驳回补丁' : '要求返工'}失败：${errorText(e)}`)
    }
  } finally {
    patchReviewBusy.value = false
  }
}

function openDeliveryDialog() {
  const op = requireOperator()
  if (!op) return
  const current = patchReview.value
  if (!current) return
  if (!current.canDeliver) {
    ElMessage.warning(current.deliveryBlockReason ?? '当前不可交付（以服务端校验为准）')
    return
  }
  deliveryForm.deliveredBy = op
  deliveryDialogVisible.value = true
}

async function submitDelivery() {
  const deliveredBy = deliveryForm.deliveredBy.trim()
  if (!deliveredBy) {
    ElMessage.warning('请填写交付人')
    return
  }
  const id = ticketId.value
  patchReviewBusy.value = true
  try {
    const view = await confirmPatchDelivery(id, deliveredBy)
    if (unmounted || id !== ticketId.value) return
    applyPatchReview(view)
    deliveryDialogVisible.value = false
    ElMessage.success('已确认交付，工单进入 RESOLVED 终态')
    await loadAll(false)
  } catch (e) {
    if (id === ticketId.value) {
      ElMessage.error(`交付失败：${errorText(e)}`)
    }
  } finally {
    patchReviewBusy.value = false
  }
}

async function handleDownloadDelivery() {
  const delivery = patchReview.value?.delivery
  if (!delivery) {
    ElMessage.warning('尚未交付，暂无可下载的 .patch')
    return
  }
  const id = ticketId.value
  try {
    const res = await fetch(patchDeliveryDownloadUrl(id), { headers: { Accept: 'text/x-diff' } })
    if (!res.ok) {
      let detail = `HTTP ${res.status}`
      try {
        const body = (await res.json()) as { code?: string; message?: string }
        detail = body.message ?? body.code ?? detail
      } catch {
        // Non-JSON error body: keep the HTTP status text.
      }
      if (id === ticketId.value) {
        ElMessage.error(`下载已交付 .patch 失败：${detail}`)
      }
      return
    }
    const blob = await res.blob()
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = delivery.filename
    document.body.appendChild(link)
    link.click()
    link.remove()
    URL.revokeObjectURL(url)
  } catch (e) {
    if (id === ticketId.value) {
      ElMessage.error(`下载已交付 .patch 失败：${errorText(e)}`)
    }
  }
}

async function loadPullRequest(silent: boolean) {
  const id = ticketId.value
  if (!Number.isFinite(id) || id <= 0) {
    return
  }
  if (!silent) {
    pullRequestLoading.value = true
  }
  try {
    const view = await getTicketPullRequest(id)
    if (unmounted || id !== ticketId.value) {
      return
    }
    pullRequest.value = view
    pullRequestError.value = ''
    pullRequestErrorKind.value = 'load'
    // Single auto refresh when the page loads and CI is still PENDING (never loops). The refresh
    // write requires the real local operator as audit actor; without one it is left to the user.
    const op = operator.value.trim()
    if (view.pullRequest && view.pullRequest.ciStatus === 'PENDING' && !prAutoRefreshed && op) {
      prAutoRefreshed = true
      void autoRefreshPullRequest(id, op)
    }
  } catch (e) {
    if (unmounted || id !== ticketId.value) {
      return
    }
    // Keep the error alert visible; never render an empty state that would falsely claim there
    // is no PR data (including when the backend is unreachable).
    pullRequestErrorKind.value = 'load'
    pullRequestError.value = `加载 Pull Request 与 CI 信息失败：${errorText(e)}`
  } finally {
    if (!silent) {
      pullRequestLoading.value = false
    }
  }
}

async function autoRefreshPullRequest(id: number, actor: string) {
  try {
    const view = await refreshTicketPullRequest(id, actor)
    if (unmounted || id !== ticketId.value) {
      return
    }
    pullRequest.value = view
    pullRequestError.value = ''
    pullRequestErrorKind.value = 'load'
  } catch (e) {
    if (unmounted || id !== ticketId.value) {
      return
    }
    // Keep the last known state visible alongside the error alert.
    pullRequestErrorKind.value = 'refresh'
    pullRequestError.value = `自动刷新 CI 状态失败（保留上次状态）：${errorText(e)}`
  }
}

function retryPullRequest() {
  if (pullRequestErrorKind.value === 'refresh') {
    if (operator.value.trim()) {
      void handleRefreshPullRequest()
    } else {
      ElMessage.warning('请先在顶部填写本地操作者标识，再重试刷新 CI 状态')
    }
    return
  }
  void loadPullRequest(false)
}

async function handleRefreshPullRequest() {
  const op = requireOperator()
  if (!op) return
  const id = ticketId.value
  pullRequestRefreshBusy.value = true
  try {
    const view = await refreshTicketPullRequest(id, op)
    if (unmounted || id !== ticketId.value) return
    pullRequest.value = view
    pullRequestError.value = ''
    pullRequestErrorKind.value = 'load'
    ElMessage.success(`CI 状态已刷新：${view.pullRequest?.ciStatus ?? '-'}`)
  } catch (e) {
    if (id === ticketId.value) {
      pullRequestErrorKind.value = 'refresh'
      pullRequestError.value = `刷新 CI 状态失败（保留上次状态）：${errorText(e)}`
      ElMessage.error(`刷新 CI 状态失败：${errorText(e)}`)
    }
  } finally {
    pullRequestRefreshBusy.value = false
  }
}

function openPullRequestDialog() {
  const op = requireOperator()
  if (!op) return
  const current = pullRequest.value
  if (!current) return
  if (!current.canCreate) {
    ElMessage.warning(current.createBlockReason ?? '当前不可创建 PR（以服务端校验为准）')
    return
  }
  pullRequestForm.requestedBy = op
  pullRequestCreateError.value = ''
  pullRequestDialogVisible.value = true
}

async function submitCreatePullRequest() {
  const requestedBy = pullRequestForm.requestedBy.trim()
  if (!requestedBy) {
    ElMessage.warning('请先填写本地操作者')
    return
  }
  const id = ticketId.value
  pullRequestBusy.value = true
  pullRequestCreateError.value = ''
  try {
    const view = await createTicketPullRequest(id, requestedBy)
    if (unmounted || id !== ticketId.value) return
    pullRequest.value = view
    pullRequestError.value = ''
    pullRequestErrorKind.value = 'load'
    pullRequestDialogVisible.value = false
    ElMessage.success(
      view.pullRequest ? `已创建 PR #${view.pullRequest.prNumber}` : 'PR 记录已存在（幂等返回现有记录）'
    )
    await loadAll(false)
  } catch (e) {
    if (id === ticketId.value) {
      pullRequestCreateError.value = errorText(e)
      ElMessage.error(`创建 PR 失败：${errorText(e)}`)
    }
  } finally {
    pullRequestBusy.value = false
  }
}

function ciStatusTag(status: string | null | undefined): 'success' | 'danger' | 'warning' | 'info' {
  if (status === 'SUCCESS') return 'success'
  if (status === 'FAILURE') return 'danger'
  if (status === 'PENDING') return 'warning'
  return 'info'
}

function prStateTag(state: string | null | undefined): 'success' | 'danger' | 'warning' | 'info' {
  if (state === 'OPEN') return 'success'
  if (state === 'MERGED') return 'info'
  if (state === 'CLOSED') return 'danger'
  return 'info'
}

function requireOperator(): string | null {
  const value = operator.value.trim()
  if (!value) {
    ElMessage.warning('请先在顶部填写本地操作者标识')
    return null
  }
  return value
}

async function runAction(action: () => Promise<void>, successMessage: string) {
  actionBusy.value = true
  try {
    await action()
    ElMessage.success(successMessage)
    await loadAll(false)
  } catch (e) {
    ElMessage.error(errorText(e))
  } finally {
    actionBusy.value = false
  }
}

async function handleStart() {
  const op = requireOperator()
  if (!op) return
  await runAction(async () => {
    ticket.value = await startInvestigation(ticketId.value, op)
  }, '已提交调查任务')
}

async function handleAddComment() {
  const op = requireOperator()
  if (!op) return
  if (!newComment.value.trim()) {
    ElMessage.warning('请输入评论内容')
    return
  }
  await runAction(async () => {
    await addComment(ticketId.value, op, newComment.value)
    newComment.value = ''
  }, '评论已添加')
}

function fillEditForm() {
  if (!ticket.value) return
  editBaseLockVersion = ticket.value.lockVersion
  editForm.repositoryId = ticket.value.repositoryId
  editForm.snapshotId = ticket.value.snapshotId
  editForm.commitSha = ticket.value.commitSha ?? ''
  editForm.title = ticket.value.title
  editForm.description = ticket.value.description
  editForm.priority = ticket.value.priority
  editForm.bugType = ticket.value.bugType
  editForm.stackLog = ticket.value.stackLog ?? ''
  editForm.traceId = ticket.value.traceId ?? ''
  editForm.environment = ticket.value.environment ?? ''
  editForm.assignee = ticket.value.assignee ?? ''
}

async function loadEditSnapshots(repositoryId: number | null) {
  editSnapshots.value = []
  if (repositoryId == null) return
  try {
    editSnapshots.value = await listSnapshots(repositoryId)
  } catch (e) {
    ElMessage.error(`加载快照失败：${errorText(e)}`)
  }
}

async function openEdit() {
  if (!requireOperator()) return
  fillEditForm()
  try {
    if (repositories.value.length === 0) {
      repositories.value = await listRepositories()
    }
    await loadEditSnapshots(editForm.repositoryId)
    editVisible.value = true
  } catch (e) {
    ElMessage.error(`加载仓库失败：${errorText(e)}`)
  }
}

async function handleEditRepositoryChange(repositoryId: number | null) {
  editForm.snapshotId = null
  await loadEditSnapshots(repositoryId)
}

async function submitEdit() {
  const op = requireOperator()
  if (!op) return
  if (editForm.repositoryId == null) {
    ElMessage.warning('请选择仓库')
    return
  }
  actionBusy.value = true
  try {
    ticket.value = await updateTicket(ticketId.value, {
      repositoryId: editForm.repositoryId,
      snapshotId: editForm.snapshotId,
      commitSha: editForm.commitSha.trim(),
      title: editForm.title,
      description: editForm.description,
      priority: editForm.priority,
      bugType: editForm.bugType,
      stackLog: editForm.stackLog,
      traceId: editForm.traceId,
      environment: editForm.environment,
      assignee: editForm.assignee,
      operator: op,
      lockVersion: editBaseLockVersion
    })
    editVisible.value = false
    ElMessage.success('工单已更新')
    await loadAll(false)
  } catch (e) {
    ElMessage.error(`更新失败：${errorText(e)}`)
  } finally {
    actionBusy.value = false
  }
}

function openConfirm() {
  if (!requireOperator()) return
  confirmForm.reviewer = operator.value.trim()
  confirmForm.comment = ''
  confirmVisible.value = true
}

async function submitConfirm() {
  if (!confirmForm.reviewer.trim()) {
    ElMessage.warning('请填写确认人')
    return
  }
  await runAction(async () => {
    ticket.value = await confirmRootCause(ticketId.value, confirmForm.reviewer.trim(), confirmForm.comment)
    confirmVisible.value = false
  }, '已确认根因，工单进入 FIXING')
}

function openReinvestigate() {
  if (!requireOperator()) return
  reasonForm.operator = operator.value.trim()
  reasonForm.reason = ''
  reinvestigateVisible.value = true
}

async function submitReinvestigate() {
  if (!reasonForm.operator.trim() || !reasonForm.reason.trim()) {
    ElMessage.warning('请填写操作者与退回原因')
    return
  }
  await runAction(async () => {
    ticket.value = await reinvestigate(ticketId.value, reasonForm.operator.trim(), reasonForm.reason)
    reinvestigateVisible.value = false
  }, '已退回重新调查')
}

function openReject() {
  if (!requireOperator()) return
  reasonForm.operator = operator.value.trim()
  reasonForm.reason = ''
  rejectVisible.value = true
}

async function submitReject() {
  if (!reasonForm.operator.trim() || !reasonForm.reason.trim()) {
    ElMessage.warning('请填写操作者与驳回原因')
    return
  }
  await runAction(async () => {
    ticket.value = await rejectTicket(ticketId.value, reasonForm.operator.trim(), reasonForm.reason)
    rejectVisible.value = false
  }, '工单已驳回')
}

async function loadLinkCandidates() {
  if (!ticket.value) return
  linkLoading.value = true
  linkError.value = ''
  linkCandidates.value = []
  try {
    // Load every page (backend caps size at 100) so repositories with >100 modules are not truncated.
    const all: BusinessModuleSummaryView[] = []
    let pageNo = 1
    let totalPages = 1
    do {
      const page = await listBusinessModules(ticket.value.repositoryId, { page: pageNo, size: 100 })
      all.push(...page.items)
      totalPages = page.totalPages
      pageNo += 1
    } while (pageNo <= totalPages)
    const linked = new Set(ticket.value.businessModules.map((m) => m.moduleId))
    linkCandidates.value = all.filter((m) => !linked.has(m.id))
  } catch (e) {
    linkError.value = `加载同仓库业务模块失败：${errorText(e)}`
  } finally {
    linkLoading.value = false
  }
}

function openLinkModule() {
  if (!requireOperator()) return
  linkModuleId.value = null
  linkCandidates.value = []
  linkError.value = ''
  linkVisible.value = true
  void loadLinkCandidates()
}

async function submitLinkModule() {
  const op = requireOperator()
  if (!op) return
  if (linkModuleId.value == null) {
    ElMessage.warning('请选择业务模块')
    return
  }
  actionBusy.value = true
  try {
    ticket.value = await linkTicketModule(ticketId.value, linkModuleId.value, op)
    linkVisible.value = false
    ElMessage.success('已关联业务模块（工单状态未变更）')
    await loadAll(false)
  } catch (e) {
    ElMessage.error(`关联失败：${errorText(e)}`)
  } finally {
    actionBusy.value = false
  }
}

async function handleUnlinkModule(row: TicketBusinessModuleView) {
  const op = requireOperator()
  if (!op) return
  try {
    await ElMessageBox.confirm(
      `确认解除与业务模块「${row.moduleName}」的关联？不会修改工单状态。`,
      '解除关联',
      { type: 'warning', confirmButtonText: '解除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  actionBusy.value = true
  try {
    ticket.value = await unlinkTicketModule(ticketId.value, row.moduleId, op)
    ElMessage.success('已解除业务模块关联')
    await loadAll(false)
  } catch (e) {
    ElMessage.error(`解除关联失败：${errorText(e)}`)
  } finally {
    actionBusy.value = false
  }
}

async function handleDelete() {
  const op = requireOperator()
  if (!op) return
  try {
    await ElMessageBox.confirm('确认删除该工单？（仅 OPEN 且无关联调查记录可逻辑删除）', '删除确认', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  actionBusy.value = true
  try {
    await deleteTicket(ticketId.value, op)
    ElMessage.success('工单已删除')
    router.push('/tickets')
  } catch (e) {
    ElMessage.error(`删除失败：${errorText(e)}`)
  } finally {
    actionBusy.value = false
  }
}

watch(
  () => route.params.id,
  async () => {
    if (pollTimer !== undefined) {
      clearInterval(pollTimer)
      pollTimer = undefined
    }
    clearImpactPolling()
    ticket.value = null
    audits.value = []
    impact.value = null
    impactError.value = ''
    patchReview.value = null
    patchReviewError.value = ''
    patchReviewBusy.value = false
    reviewDialogVisible.value = false
    deliveryDialogVisible.value = false
    reviewForm.reviewer = ''
    reviewForm.reason = ''
    deliveryForm.deliveredBy = ''
    pullRequest.value = null
    pullRequestError.value = ''
    pullRequestBusy.value = false
    pullRequestRefreshBusy.value = false
    pullRequestDialogVisible.value = false
    pullRequestForm.requestedBy = ''
    prAutoRefreshed = false
    await loadAll(false)
  }
)

onMounted(async () => {
  await loadAll(false)
})

onUnmounted(() => {
  unmounted = true
  clearImpactPolling()
  if (pollTimer !== undefined) {
    clearInterval(pollTimer)
    pollTimer = undefined
  }
})
</script>

<style scoped>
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
  color: var(--rp-text-2);
  font-size: 12px;
}

.rp-status-strip { font-size: 12px; color: var(--rp-text-2); }
.rp-operator-inline { margin-left: auto; display: flex; align-items: center; gap: 8px; }
.operator-label { font-size: 12px; color: var(--rp-text-2); }
.rp-gate-label { font-weight: 600; color: var(--rp-text); }

.text-block {
  margin: 0;
  white-space: pre-wrap;
  word-break: break-word;
  font-family: var(--rp-font-mono);
  font-size: 12px;
  line-height: 1.6;
  max-height: 360px;
  overflow: auto;
  background: var(--rp-surface-2);
  border: 1px solid var(--rp-border);
  border-radius: var(--rp-radius-sm);
  padding: 8px 10px;
}

.comment-item {
  border: 1px solid var(--rp-border);
  border-radius: var(--rp-radius-sm);
  padding: 8px 10px;
  margin-bottom: 8px;
  background: var(--rp-surface-2);
}

.comment-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
  font-size: 13px;
}

.comment-time {
  color: var(--rp-text-muted);
  font-size: 12px;
}

.comment-body {
  margin: 0;
  white-space: pre-wrap;
  word-break: break-word;
  font-family: inherit;
  font-size: 13px;
}

.impact-meta {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.impact-title {
  word-break: break-all;
}

.impact-detail {
  white-space: pre-wrap;
  word-break: break-word;
}

.impact-evidence {
  word-break: break-all;
}
</style>
