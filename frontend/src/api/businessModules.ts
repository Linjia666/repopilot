import { apiDelete, apiGet, apiPost, apiPut } from './http'
import type {
  BusinessAssetPayload,
  BusinessAssetView,
  BusinessCodeRefPayload,
  BusinessCodeRefView,
  BusinessModuleDetailView,
  BusinessModuleImportPayload,
  BusinessModuleImportReportView,
  BusinessModulePayload,
  BusinessModuleSummaryView,
  PageView
} from './types'

export interface BusinessModuleQuery {
  keyword?: string
  page?: number
  size?: number
}

export function listBusinessModules(
  repositoryId: number,
  query: BusinessModuleQuery = {}
): Promise<PageView<BusinessModuleSummaryView>> {
  const params = new URLSearchParams()
  if (query.keyword) params.set('keyword', query.keyword)
  params.set('page', String(query.page ?? 1))
  params.set('size', String(query.size ?? 20))
  return apiGet<PageView<BusinessModuleSummaryView>>(
    `/api/repositories/${repositoryId}/business-modules?${params.toString()}`
  )
}

export function getBusinessModule(id: number): Promise<BusinessModuleDetailView> {
  return apiGet<BusinessModuleDetailView>(`/api/business-modules/${id}`)
}

export function createBusinessModule(
  repositoryId: number,
  payload: BusinessModulePayload
): Promise<BusinessModuleDetailView> {
  return apiPost<BusinessModuleDetailView>(`/api/repositories/${repositoryId}/business-modules`, payload)
}

export function updateBusinessModule(
  id: number,
  payload: BusinessModulePayload
): Promise<BusinessModuleDetailView> {
  return apiPut<BusinessModuleDetailView>(`/api/business-modules/${id}`, payload)
}

export function deleteBusinessModule(id: number, operator: string): Promise<null> {
  return apiDelete<null>(`/api/business-modules/${id}?operator=${encodeURIComponent(operator)}`)
}

export function revalidateBusinessModule(id: number): Promise<BusinessModuleDetailView> {
  return apiPost<BusinessModuleDetailView>(`/api/business-modules/${id}/revalidate`)
}

export function importBusinessModules(
  repositoryId: number,
  payload: BusinessModuleImportPayload
): Promise<BusinessModuleImportReportView> {
  return apiPost<BusinessModuleImportReportView>(
    `/api/repositories/${repositoryId}/business-modules/import`,
    payload
  )
}

export function addBusinessAsset(moduleId: number, payload: BusinessAssetPayload): Promise<BusinessAssetView> {
  return apiPost<BusinessAssetView>(`/api/business-modules/${moduleId}/assets`, payload)
}

export function updateBusinessAsset(
  moduleId: number,
  assetId: number,
  payload: BusinessAssetPayload
): Promise<BusinessAssetView> {
  return apiPut<BusinessAssetView>(`/api/business-modules/${moduleId}/assets/${assetId}`, payload)
}

export function deleteBusinessAsset(moduleId: number, assetId: number, operator: string): Promise<null> {
  return apiDelete<null>(
    `/api/business-modules/${moduleId}/assets/${assetId}?operator=${encodeURIComponent(operator)}`
  )
}

export function addBusinessCodeRef(
  moduleId: number,
  payload: BusinessCodeRefPayload
): Promise<BusinessCodeRefView> {
  return apiPost<BusinessCodeRefView>(`/api/business-modules/${moduleId}/code-refs`, payload)
}

export function updateBusinessCodeRef(
  moduleId: number,
  refId: number,
  payload: BusinessCodeRefPayload
): Promise<BusinessCodeRefView> {
  return apiPut<BusinessCodeRefView>(`/api/business-modules/${moduleId}/code-refs/${refId}`, payload)
}

export function deleteBusinessCodeRef(moduleId: number, refId: number, operator: string): Promise<null> {
  return apiDelete<null>(
    `/api/business-modules/${moduleId}/code-refs/${refId}?operator=${encodeURIComponent(operator)}`
  )
}

export function linkTicketModule(
  ticketId: number,
  moduleId: number,
  operator: string
): Promise<import('./types').TicketDetailView> {
  return apiPost<import('./types').TicketDetailView>(`/api/tickets/${ticketId}/modules`, { moduleId, operator })
}

export function unlinkTicketModule(
  ticketId: number,
  moduleId: number,
  operator: string
): Promise<import('./types').TicketDetailView> {
  return apiDelete<import('./types').TicketDetailView>(
    `/api/tickets/${ticketId}/modules/${moduleId}?operator=${encodeURIComponent(operator)}`
  )
}
