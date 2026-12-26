import { apiGet, apiPost, apiPut } from './http'
import type {
  KnowledgeEntryView,
  KnowledgePublishPayload,
  KnowledgeUpdatePayload,
  PageView,
  SimilarKnowledgeView
} from './types'

export interface KnowledgeListQuery {
  status?: string
  repositoryId?: number
  keyword?: string
  page?: number
  size?: number
}

export function listKnowledgeEntries(
  query: KnowledgeListQuery = {}
): Promise<PageView<KnowledgeEntryView>> {
  const params = new URLSearchParams()
  if (query.status) params.set('status', query.status)
  if (query.repositoryId !== undefined) params.set('repositoryId', String(query.repositoryId))
  if (query.keyword) params.set('keyword', query.keyword)
  params.set('page', String(query.page ?? 1))
  params.set('size', String(query.size ?? 20))
  return apiGet<PageView<KnowledgeEntryView>>(`/api/knowledge-entries?${params.toString()}`)
}

export function getKnowledgeEntry(id: number): Promise<KnowledgeEntryView> {
  return apiGet<KnowledgeEntryView>(`/api/knowledge-entries/${id}`)
}

export function getSimilarKnowledge(ticketId: number, limit = 5): Promise<SimilarKnowledgeView> {
  return apiGet<SimilarKnowledgeView>(
    `/api/tickets/${ticketId}/similar-knowledge?limit=${encodeURIComponent(String(limit))}`
  )
}

export function updateKnowledgeEntry(
  id: number,
  payload: KnowledgeUpdatePayload
): Promise<KnowledgeEntryView> {
  return apiPut<KnowledgeEntryView>(`/api/knowledge-entries/${id}`, payload)
}

export function publishKnowledgeEntry(
  id: number,
  payload: KnowledgePublishPayload
): Promise<KnowledgeEntryView> {
  return apiPost<KnowledgeEntryView>(`/api/knowledge-entries/${id}/publish`, payload)
}
