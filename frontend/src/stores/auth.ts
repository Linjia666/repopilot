import { reactive } from 'vue'

export type UserRole = 'ADMIN' | 'REVIEWER' | 'OPERATOR' | 'VIEWER'

export interface CurrentUser {
  username: string
  role: UserRole
}

export const authState = reactive<{ user: CurrentUser | null }>({ user: null })

export function setCurrentUser(user: CurrentUser | null): void {
  authState.user = user
}

export function clearCurrentUser(): void {
  authState.user = null
}

export function currentUsername(): string {
  return authState.user?.username ?? ''
}

export function roleLabel(role: UserRole | null | undefined): string {
  switch (role) {
    case 'ADMIN':
      return '管理员'
    case 'REVIEWER':
      return '审核人'
    case 'OPERATOR':
      return '操作员'
    case 'VIEWER':
      return '只读'
    default:
      return '-'
  }
}
