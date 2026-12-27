import { apiGet, apiPost } from './http'
import type { EventDetailView, EventSummaryView, PageView } from './types'

export interface EventListQuery {
  status?: string
  serviceName?: string
  severity?: string
  ticketId?: number
  keyword?: string
  page?: number
  size?: number
}

export function listEvents(query: EventListQuery = {}): Promise<PageView<EventSummaryView>> {
  const params = new URLSearchParams()
  if (query.status) params.set('status', query.status)
  if (query.serviceName) params.set('serviceName', query.serviceName)
  if (query.severity) params.set('severity', query.severity)
  if (query.ticketId !== undefined) params.set('ticketId', String(query.ticketId))
  if (query.keyword) params.set('keyword', query.keyword)
  params.set('page', String(query.page ?? 1))
  params.set('size', String(query.size ?? 20))
  return apiGet<PageView<EventSummaryView>>(`/api/events?${params.toString()}`)
}

export function getEvent(id: number): Promise<EventDetailView> {
  return apiGet<EventDetailView>(`/api/events/${id}`)
}

export function retryEvent(id: number): Promise<EventDetailView> {
  return apiPost<EventDetailView>(`/api/events/${id}/retry`)
}

