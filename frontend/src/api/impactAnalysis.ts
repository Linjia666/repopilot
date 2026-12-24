import { apiGet, apiPost } from './http'
import type { ImpactAnalysisView } from './types'

export function getLatestImpactAnalysis(ticketId: number): Promise<ImpactAnalysisView> {
  return apiGet<ImpactAnalysisView>(`/api/tickets/${ticketId}/impact-analysis`)
}

export function getImpactAnalysis(id: number): Promise<ImpactAnalysisView> {
  return apiGet<ImpactAnalysisView>(`/api/impact-analyses/${id}`)
}

export function generateImpactAnalysis(ticketId: number, operator: string): Promise<ImpactAnalysisView> {
  return apiPost<ImpactAnalysisView>(`/api/tickets/${ticketId}/impact-analysis`, { operator })
}

export function requestImpactInference(analysisId: number, operator: string): Promise<ImpactAnalysisView> {
  return apiPost<ImpactAnalysisView>(`/api/impact-analyses/${analysisId}/inference`, { operator })
}

export function confirmImpactInferenceItem(
  analysisId: number,
  itemId: number,
  operator: string
): Promise<ImpactAnalysisView> {
  return apiPost<ImpactAnalysisView>(
    `/api/impact-analyses/${analysisId}/items/${itemId}/confirm`,
    { operator }
  )
}
