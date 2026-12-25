import { apiGet, apiPost } from './http'
import type { PatchReviewDecision, TicketPatchReviewView } from './types'

export interface PatchReviewPayload {
  decision: PatchReviewDecision
  reviewer: string
  reason?: string
}

export function getTicketPatchReview(ticketId: number): Promise<TicketPatchReviewView> {
  return apiGet<TicketPatchReviewView>(`/api/tickets/${ticketId}/patch-review`)
}

export function submitPatchReview(
  ticketId: number,
  payload: PatchReviewPayload
): Promise<TicketPatchReviewView> {
  return apiPost<TicketPatchReviewView>(`/api/tickets/${ticketId}/patch-review`, payload)
}

export function confirmPatchDelivery(
  ticketId: number,
  deliveredBy: string
): Promise<TicketPatchReviewView> {
  return apiPost<TicketPatchReviewView>(`/api/tickets/${ticketId}/patch-delivery`, { deliveredBy })
}

export function patchDeliveryDownloadUrl(ticketId: number): string {
  return `/api/tickets/${ticketId}/patch-delivery/download`
}
