type TagType = 'success' | 'warning' | 'danger' | 'info'

export function reportStatusLabel(status: string | null | undefined): string {
  return status === 'AVAILABLE' ? '报告可用' : 'NOT_AVAILABLE'
}

export function reportStatusTag(status: string | null | undefined): TagType {
  return status === 'AVAILABLE' ? 'success' : 'info'
}

export function testVerdictLabel(verdict: string | null | undefined): string {
  switch (verdict) {
    case 'PASSED':
      return '测试通过（PASSED）'
    case 'FAILED':
      return '测试未通过（FAILED）'
    case 'ALL_SKIPPED':
      return '全部跳过（ALL_SKIPPED）'
    default:
      return '无法判定（NOT_AVAILABLE）'
  }
}

export function testVerdictTag(verdict: string | null | undefined): TagType {
  switch (verdict) {
    case 'PASSED':
      return 'success'
    case 'FAILED':
      return 'danger'
    case 'ALL_SKIPPED':
      return 'warning'
    default:
      return 'info'
  }
}

export function testCaseStatusLabel(status: string | null | undefined): string {
  switch (status) {
    case 'PASSED':
      return '通过'
    case 'FAILED':
      return '失败'
    case 'ERROR':
      return '错误'
    case 'SKIPPED':
      return '跳过'
    default:
      return status ?? '-'
  }
}

export function testCaseStatusTag(status: string | null | undefined): TagType {
  switch (status) {
    case 'PASSED':
      return 'success'
    case 'FAILED':
    case 'ERROR':
      return 'danger'
    case 'SKIPPED':
      return 'info'
    default:
      return 'info'
  }
}

export function compareTagLabel(tag: string | null | undefined): string {
  switch (tag) {
    case 'NEW_FAILURE':
      return '新增失败'
    case 'FIXED_FAILURE':
      return '修复失败'
    case 'UNCHANGED_FAILURE':
      return '持续失败'
    default:
      return '-'
  }
}

export function compareTagType(tag: string | null | undefined): TagType {
  switch (tag) {
    case 'NEW_FAILURE':
      return 'danger'
    case 'FIXED_FAILURE':
      return 'success'
    case 'UNCHANGED_FAILURE':
      return 'warning'
    default:
      return 'info'
  }
}
