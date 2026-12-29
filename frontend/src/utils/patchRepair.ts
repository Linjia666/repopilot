type TagType = 'success' | 'danger' | 'warning' | 'info'

export function repairLoopStatusLabel(status: string | null | undefined): string {
  switch (status) {
    case 'PENDING':
      return '等待启动'
    case 'RUNNING':
      return '修复中'
    case 'PASSED':
      return '已通过'
    case 'EXHAUSTED':
      return '轮次耗尽'
    case 'FAILED':
      return '已停止'
    default:
      return status ?? '-'
  }
}

export function repairLoopStatusTag(status: string | null | undefined): TagType {
  switch (status) {
    case 'PASSED':
      return 'success'
    case 'FAILED':
    case 'EXHAUSTED':
      return 'danger'
    case 'PENDING':
    case 'RUNNING':
      return 'warning'
    default:
      return 'info'
  }
}

export function repairRoundStatusLabel(status: string | null | undefined): string {
  switch (status) {
    case 'PENDING':
      return '等待中'
    case 'GENERATING':
      return '生成补丁'
    case 'VALIDATING':
      return '沙箱验证中'
    case 'PASSED':
      return '验证通过'
    case 'FAILED':
      return '失败'
    default:
      return status ?? '-'
  }
}

export function repairRoundStatusTag(status: string | null | undefined): TagType {
  switch (status) {
    case 'PASSED':
      return 'success'
    case 'FAILED':
      return 'danger'
    case 'PENDING':
    case 'GENERATING':
    case 'VALIDATING':
      return 'warning'
    default:
      return 'info'
  }
}

export function repairStageLabel(stage: string | null | undefined): string {
  switch (stage) {
    case 'GENERATION':
      return '补丁生成阶段'
    case 'VALIDATION':
      return '沙箱验证阶段'
    case 'PREFLIGHT':
      return '沙箱预检阶段'
    case 'INFRA':
      return '基础设施中断'
    default:
      return stage ?? '-'
  }
}

/** manual-* patches are explicitly labelled as human-authored, never as model repairs. */
export function patchSourceLabel(modelName: string | null | undefined): string {
  if (!modelName || !modelName.trim()) return '来源未知'
  const lower = modelName.trim().toLowerCase()
  if (lower.startsWith('manual-')) return `人工构造（${modelName}）`
  return `模型生成 · ${modelName}`
}

export function patchSourceTag(modelName: string | null | undefined): TagType {
  if (!modelName || !modelName.trim()) return 'info'
  return modelName.trim().toLowerCase().startsWith('manual-') ? 'warning' : 'success'
}
