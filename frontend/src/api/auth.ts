import { apiGet, apiPost } from './http'
import type { CurrentUser } from '../stores/auth'

export function login(username: string, password: string): Promise<CurrentUser> {
  return apiPost<CurrentUser>('/api/auth/login', { username, password })
}

export function fetchMe(): Promise<CurrentUser> {
  return apiGet<CurrentUser>('/api/auth/me', { suppressAuthRedirect: true })
}

export function logout(): Promise<null> {
  return apiPost<null>('/api/auth/logout')
}
