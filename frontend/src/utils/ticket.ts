import type { TicketBugType, TicketPriority, TicketStatus } from '../api/types'

export const ticketStatusOptions: TicketStatus[] = [
  'OPEN',
  'INVESTIGATING',
  'WAITING_REVIEW',
  'FIXING',
  'VERIFYING',
  'RESOLVED',
  'REJECTED'
]

export const priorityOptions: TicketPriority[] = ['P0', 'P1', 'P2', 'P3']

export const bugTypeOptions: { value: TicketBugType; label: string }[] = [
  { value: 'FUNCTIONAL', label: '功能缺陷' },
  { value: 'DATA', label: '数据问题' },
  { value: 'PERFORMANCE', label: '性能问题' },
  { value: 'SECURITY', label: '安全问题' },
  { value: 'COMPATIBILITY', label: '兼容性' },
  { value: 'CONFIG', label: '配置问题' },
  { value: 'OTHER', label: '其他' }
]

export function bugTypeLabel(value: string): string {
  return bugTypeOptions.find((t) => t.value === value)?.label ?? value
}

export function ticketStatusType(status: string): 'success' | 'danger' | 'warning' | 'info' {
  switch (status) {
    case 'INVESTIGATING':
    case 'WAITING_REVIEW':
    case 'FIXING':
    case 'VERIFYING':
      return 'warning'
    case 'RESOLVED':
      return 'success'
    case 'REJECTED':
      return 'danger'
    default:
      return 'info'
  }
}
