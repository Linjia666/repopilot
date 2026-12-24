import { apiDelete, apiGet, apiPost, apiPut } from './http'
import type {
  PageView,
  TicketAuditView,
  TicketCommentView,
  TicketDetailView,
  TicketPayload,
  TicketSummaryView
} from './types'

export interface TicketQuery {
  status?: string
  priority?: string
  bugType?: string
  repositoryId?: number
  keyword?: string
  page?: number
  size?: number
}

export function listTickets(query: TicketQuery = {}): Promise<PageView<TicketSummaryView>> {
  const params = new URLSearchParams()
  if (query.status) params.set('status', query.status)
  if (query.priority) params.set('priority', query.priority)
  if (query.bugType) params.set('bugType', query.bugType)
  if (query.repositoryId !== undefined) params.set('repositoryId', String(query.repositoryId))
  if (query.keyword) params.set('keyword', query.keyword)
  params.set('page', String(query.page ?? 1))
  params.set('size', String(query.size ?? 20))
  return apiGet<PageView<TicketSummaryView>>(`/api/tickets?${params.toString()}`)
}

export function getTicket(id: number): Promise<TicketDetailView> {
  return apiGet<TicketDetailView>(`/api/tickets/${id}`)
}

export function createTicket(payload: TicketPayload): Promise<TicketDetailView> {
  return apiPost<TicketDetailView>('/api/tickets', payload)
}

export function updateTicket(id: number, payload: TicketPayload): Promise<TicketDetailView> {
  return apiPut<TicketDetailView>(`/api/tickets/${id}`, payload)
}

export function deleteTicket(id: number, operator: string): Promise<null> {
  return apiDelete<null>(`/api/tickets/${id}?operator=${encodeURIComponent(operator)}`)
}

export function startInvestigation(id: number, operator: string): Promise<TicketDetailView> {
  return apiPost<TicketDetailView>(`/api/tickets/${id}/start-investigation`, { operator })
}

export function confirmRootCause(id: number, reviewer: string, comment: string): Promise<TicketDetailView> {
  return apiPost<TicketDetailView>(`/api/tickets/${id}/confirm-root-cause`, { reviewer, comment })
}

export function reinvestigate(id: number, operator: string, reason: string): Promise<TicketDetailView> {
  return apiPost<TicketDetailView>(`/api/tickets/${id}/reinvestigate`, { operator, reason })
}

export function rejectTicket(id: number, operator: string, reason: string): Promise<TicketDetailView> {
  return apiPost<TicketDetailView>(`/api/tickets/${id}/reject`, { operator, reason })
}

export function listComments(id: number): Promise<TicketCommentView[]> {
  return apiGet<TicketCommentView[]>(`/api/tickets/${id}/comments`)
}

export function addComment(id: number, author: string, content: string): Promise<TicketCommentView> {
  return apiPost<TicketCommentView>(`/api/tickets/${id}/comments`, { author, content })
}

export function listAudits(id: number, limit = 200): Promise<TicketAuditView[]> {
  return apiGet<TicketAuditView[]>(`/api/tickets/${id}/audits?limit=${limit}`)
}
