import type { ImpactCategory, ImpactInferenceStatus, ImpactItemStatus } from '../api/types'

type TagType = 'success' | 'danger' | 'warning' | 'info'

export const impactCategoryOptions: { value: ImpactCategory; label: string }[] = [
  { value: 'MODULE', label: '业务模块' },
  { value: 'API', label: 'API 接口' },
  { value: 'DATA_TABLE', label: '数据表' },
  { value: 'PROCESS', label: '流程' },
  { value: 'DOC_LINK', label: '文档链接' },
  { value: 'UPSTREAM', label: '上游调用方' },
  { value: 'DOWNSTREAM', label: '下游被调用方' },
  { value: 'TEST_FILE', label: '相关测试' },
  { value: 'CONFIG_FILE', label: '配置文件' },
  { value: 'RISK', label: '风险推断' }
]

export function impactCategoryLabel(category: string): string {
  return impactCategoryOptions.find((c) => c.value === category)?.label ?? category
}

export function impactCategoryTag(category: string): TagType {
  switch (category) {
    case 'UPSTREAM':
    case 'TEST_FILE':
      return 'success'
    case 'MODULE':
    case 'DOWNSTREAM':
      return 'warning'
    case 'RISK':
      return 'danger'
    default:
      return 'info'
  }
}

export function impactItemStatusLabel(status: ImpactItemStatus | string): string {
  switch (status) {
    case 'STATIC_FACT':
      return '静态事实'
    case 'LLM_INFERENCE':
      return '模型推断'
    case 'HUMAN_CONFIRMED':
      return '人工已确认'
    default:
      return status
  }
}

export function impactItemStatusTag(status: ImpactItemStatus | string): TagType {
  switch (status) {
    case 'STATIC_FACT':
      return 'success'
    case 'LLM_INFERENCE':
      return 'warning'
    case 'HUMAN_CONFIRMED':
      return 'info'
    default:
      return 'info'
  }
}

export function inferenceStatusLabel(status: ImpactInferenceStatus | string): string {
  switch (status) {
    case 'NOT_REQUESTED':
      return '未请求模型推断'
    case 'PENDING':
      return '排队中'
    case 'GENERATING':
      return '推断生成中'
    case 'READY':
      return '推断已生成'
    case 'FAILED':
      return '推断失败'
    case 'SKIPPED_NO_LLM':
      return '未配置模型（已跳过）'
    default:
      return status
  }
}

export function inferenceStatusTag(status: ImpactInferenceStatus | string): TagType {
  switch (status) {
    case 'READY':
      return 'success'
    case 'PENDING':
    case 'GENERATING':
      return 'warning'
    case 'FAILED':
      return 'danger'
    default:
      return 'info'
  }
}
