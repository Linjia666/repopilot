import { apiGet, apiPost } from './http'
import type {
  InvestigationStepView,
  InvestigationSummaryView,
  InvestigationTaskView,
  PatchSuggestionSummaryView,
  PatchSuggestionView,
  SandboxValidationView
} from './types'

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

export function generatePatch(id: number): Promise<PatchSuggestionView> {
  return apiPost<PatchSuggestionView>(`/api/investigations/${id}/patch`)
}

export function getPatch(id: number, version?: number): Promise<PatchSuggestionView> {
  const query = version !== undefined ? `?version=${version}` : ''
  return apiGet<PatchSuggestionView>(`/api/investigations/${id}/patch${query}`)
}

export function listPatches(id: number): Promise<PatchSuggestionSummaryView[]> {
  return apiGet<PatchSuggestionSummaryView[]>(`/api/investigations/${id}/patches`)
}

export function patchDownloadUrl(id: number, version?: number): string {
  const query = version !== undefined ? `?version=${version}` : ''
  return `/api/investigations/${id}/patch/download${query}`
}

export function validatePatch(id: number, version?: number): Promise<SandboxValidationView> {
  const query = version !== undefined ? `?version=${version}` : ''
  return apiPost<SandboxValidationView>(`/api/investigations/${id}/patch/validate${query}`)
}

export function getPatchValidation(id: number, version?: number): Promise<SandboxValidationView> {
  const query = version !== undefined ? `?version=${version}` : ''
  return apiGet<SandboxValidationView>(`/api/investigations/${id}/patch/validation${query}`)
}
