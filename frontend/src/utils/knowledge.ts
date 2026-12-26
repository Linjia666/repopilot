export function knowledgeStatusLabel(status: string | null | undefined): string {
  if (status === 'PUBLISHED') return '已发布（PUBLISHED）'
  if (status === 'DRAFT') return '草稿（DRAFT）'
  return status ?? '-'
}

export function knowledgeStatusTag(status: string | null | undefined): 'success' | 'warning' | 'info' {
  if (status === 'PUBLISHED') return 'success'
  if (status === 'DRAFT') return 'warning'
  return 'info'
}

export function matchTypeLabel(matchType: string | null | undefined): string {
  switch (matchType) {
    case 'FINGERPRINT':
      return '指纹精确匹配'
    case 'KEYWORD':
      return '关键词匹配'
    case 'FINGERPRINT_AND_KEYWORD':
      return '指纹精确匹配 + 关键词'
    default:
      return matchType ?? '未匹配'
  }
}

export function matchTypeTag(matchType: string | null | undefined): 'success' | 'warning' | 'info' | 'danger' {
  switch (matchType) {
    case 'FINGERPRINT':
      return 'success'
    case 'FINGERPRINT_AND_KEYWORD':
      return 'success'
    case 'KEYWORD':
      return 'warning'
    default:
      return 'info'
  }
}

export function refTypeLabel(refType: string | null | undefined): string {
  switch (refType) {
    case 'INVESTIGATION_TASK':
      return '调查任务'
    case 'PATCH_SUGGESTION':
      return '补丁建议'
    case 'PATCH_VALIDATION':
      return '沙箱验证'
    case 'PATCH_REVIEW':
      return '补丁审核'
    case 'PATCH_DELIVERY':
      return '交付记录'
    case 'TEST_QUALITY_SUMMARY':
      return '测试质量'
    case 'G1_COMMENT':
      return 'G1 根因确认评论'
    default:
      return refType ?? '-'
  }
}
