import { apiGet, apiPost } from './http'
import type { TicketPullRequestView } from './types'

export function getTicketPullRequest(ticketId: number): Promise<TicketPullRequestView> {
  return apiGet<TicketPullRequestView>(`/api/tickets/${ticketId}/pull-request`)
}

export function createTicketPullRequest(
  ticketId: number,
  requestedBy: string
): Promise<TicketPullRequestView> {
  return apiPost<TicketPullRequestView>(`/api/tickets/${ticketId}/pull-request`, { requestedBy })
}

export function refreshTicketPullRequest(
  ticketId: number,
  requestedBy: string
): Promise<TicketPullRequestView> {
  return apiPost<TicketPullRequestView>(`/api/tickets/${ticketId}/pull-request/refresh`, { requestedBy })
}
