import { apiGet, apiPost } from './http'
import type { InvestigationStepView, InvestigationSummaryView, InvestigationTaskView } from './types'

export function listInvestigations(snapshotId?: number): Promise<InvestigationSummaryView[]> {
  const query = snapshotId !== undefined ? `?snapshotId=${snapshotId}` : ''
  return apiGet<InvestigationSummaryView[]>(`/api/investigations${query}`)
}

export function createInvestigation(snapshotId: number, question: string): Promise<InvestigationTaskView> {
  return apiPost<InvestigationTaskView>('/api/investigations', { snapshotId, question })
}

export function getInvestigation(id: number): Promise<InvestigationTaskView> {
  return apiGet<InvestigationTaskView>(`/api/investigations/${id}`)
}

export function getInvestigationSteps(id: number, afterSeq = 0): Promise<InvestigationStepView[]> {
  return apiGet<InvestigationStepView[]>(`/api/investigations/${id}/steps?afterSeq=${afterSeq}`)
}
