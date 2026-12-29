import { apiGet, apiPost } from './http'
import type { PatchRepairTrajectoryView } from './types'

export function getPatchRepair(ticketId: number): Promise<PatchRepairTrajectoryView> {
  return apiGet<PatchRepairTrajectoryView>(`/api/tickets/${ticketId}/patch-repair`)
}

export function startPatchRepair(ticketId: number): Promise<PatchRepairTrajectoryView> {
  return apiPost<PatchRepairTrajectoryView>(`/api/tickets/${ticketId}/patch-repair`)
}
