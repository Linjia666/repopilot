const STATUS_META: Record<string, { label: string; tag: string }> = {
  RECEIVED: { label: '已接收', tag: '' },
  TICKET_CREATED: { label: '已自动建单', tag: 'success' },
  MERGED: { label: '风暴合并', tag: 'info' },
  NO_TICKET_NOISE: { label: '噪音不建单', tag: 'warning' },
  NO_TICKET_UNMAPPED: { label: '未映射不建单', tag: 'warning' },
  FAILED: { label: '处理失败', tag: 'danger' }
}

export function eventStatusLabel(status: string): string {
  return STATUS_META[status]?.label ?? status
}

export function eventStatusTag(status: string): string {
  return STATUS_META[status]?.tag ?? ''
}

export function severityTag(severity: string): string {
  switch (severity) {
    case 'FATAL':
      return 'danger'
    case 'ERROR':
      return 'warning'
    case 'WARN':
      return 'info'
    default:
      return ''
  }
}
