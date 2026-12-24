import type { BusinessAssetType, CodeRefValidationStatus } from '../api/types'

export const assetTypeOptions: { value: BusinessAssetType; label: string }[] = [
  { value: 'API', label: 'API 接口' },
  { value: 'DATA_TABLE', label: '数据表' },
  { value: 'PROCESS', label: '业务流程' },
  { value: 'DOC_LINK', label: '文档链接' }
]

export function assetTypeLabel(value: string): string {
  return assetTypeOptions.find((t) => t.value === value)?.label ?? value
}

export function assetTypeTag(type: string): 'primary' | 'success' | 'warning' | 'info' {
  switch (type) {
    case 'API':
      return 'primary'
    case 'DATA_TABLE':
      return 'success'
    case 'PROCESS':
      return 'warning'
    default:
      return 'info'
  }
}

export function validationStatusLabel(status: CodeRefValidationStatus | string): string {
  switch (status) {
    case 'FOUND':
      return '当前索引已找到'
    case 'NOT_FOUND':
      return '当前索引未找到'
    case 'NO_INDEX':
      return '最新快照尚无可用索引'
    case 'NO_SNAPSHOT':
      return '仓库尚无快照'
    default:
      return status
  }
}

export function validationStatusTag(
  status: CodeRefValidationStatus | string
): 'success' | 'danger' | 'warning' | 'info' {
  switch (status) {
    case 'FOUND':
      return 'success'
    case 'NOT_FOUND':
      return 'danger'
    case 'NO_INDEX':
    case 'NO_SNAPSHOT':
      return 'warning'
    default:
      return 'info'
  }
}
