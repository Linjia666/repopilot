import { apiGet } from './http'
import type { RuntimeEvidenceBundleView, RuntimeBusinessRecordView, RuntimeLogView } from './types'

export interface RuntimeQueryResultView<T> {
  source: string
  limit: number
  truncated: boolean
  queriedAt: string
  items: T[]
}

export function getInvestigationRuntimeEvidence(taskId: number): Promise<RuntimeEvidenceBundleView> {
  return apiGet<RuntimeEvidenceBundleView>(`/api/investigations/${taskId}/runtime-evidence`)
}

export function getTicketRuntimeEvidence(ticketId: number): Promise<RuntimeEvidenceBundleView> {
  return apiGet<RuntimeEvidenceBundleView>(`/api/tickets/${ticketId}/runtime-evidence`)
}

export function getRuntimeLogs(params: {
  traceId?: string
  serviceName?: string
  level?: string
  limit?: number
}): Promise<RuntimeQueryResultView<RuntimeLogView>> {
  const query = new URLSearchParams()
  Object.entries(params).forEach(([key, value]) => {
    if (value !== undefined && value !== null && value !== '') query.set(key, String(value))
  })
  return apiGet<RuntimeQueryResultView<RuntimeLogView>>(`/api/runtime/logs?${query.toString()}`)
}

export function getRuntimeBusinessRecords(params: {
  recordType?: string
  recordKey?: string
  traceId?: string
  limit?: number
}): Promise<RuntimeQueryResultView<RuntimeBusinessRecordView>> {
  const query = new URLSearchParams()
  Object.entries(params).forEach(([key, value]) => {
    if (value !== undefined && value !== null && value !== '') query.set(key, String(value))
  })
  return apiGet<RuntimeQueryResultView<RuntimeBusinessRecordView>>(
    `/api/runtime/business-records?${query.toString()}`
  )
}
