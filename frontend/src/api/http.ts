import { clearCurrentUser } from '../stores/auth'

export interface ApiEnvelope<T> {
  code: string
  message: string
  data: T
}

export class ApiError extends Error {
  code: string

  constructor(code: string, message: string) {
    super(message)
    this.code = code
  }
}

export interface RequestOptions {
  suppressAuthRedirect?: boolean
}

const BACKEND_UNREACHABLE_MESSAGE = '无法连接后端服务，请确认后端已启动（http://localhost:8083）'

let unauthorizedHandler: (() => void) | null = null

export function setUnauthorizedHandler(handler: () => void): void {
  unauthorizedHandler = handler
}

function readCookie(name: string): string {
  const prefix = `${name}=`
  for (const part of document.cookie.split(';')) {
    const trimmed = part.trim()
    if (trimmed.startsWith(prefix)) {
      return decodeURIComponent(trimmed.slice(prefix.length))
    }
  }
  return ''
}

async function ensureCsrfToken(): Promise<string> {
  let token = readCookie('XSRF-TOKEN')
  if (!token) {
    try {
      await fetch('/api/auth/csrf', { headers: { Accept: 'application/json' }, credentials: 'same-origin' })
    } catch {
      // The write request below will surface a network error.
    }
    token = readCookie('XSRF-TOKEN')
  }
  return token
}

async function handle<T>(response: Response): Promise<T> {
  let payload: ApiEnvelope<T> | null = null
  try {
    payload = (await response.json()) as ApiEnvelope<T>
  } catch {
    payload = null
  }
  if (!response.ok || !payload || payload.code !== 'OK') {
    // 经 Vite 代理访问且后端未启动时，代理返回 500 且响应体不是 JSON envelope
    if (!payload && response.status >= 500) {
      throw new ApiError('SERVER_UNAVAILABLE', BACKEND_UNREACHABLE_MESSAGE)
    }
    throw new ApiError(payload?.code ?? `HTTP_${response.status}`, payload?.message ?? `请求失败（HTTP ${response.status}）`)
  }
  return payload.data
}

async function request<T>(url: string, init?: RequestInit, options?: RequestOptions): Promise<T> {
  let response: Response
  try {
    response = await fetch(url, init)
  } catch {
    throw new ApiError('NETWORK_ERROR', BACKEND_UNREACHABLE_MESSAGE)
  }
  if (
    response.status === 401 &&
    !options?.suppressAuthRedirect &&
    !url.startsWith('/api/auth/login') &&
    !url.startsWith('/api/auth/csrf')
  ) {
    clearCurrentUser()
    unauthorizedHandler?.()
  }
  return handle<T>(response)
}

export async function apiGet<T>(url: string, options?: RequestOptions): Promise<T> {
  return request<T>(url, { headers: { Accept: 'application/json' }, credentials: 'same-origin' }, options)
}

async function sendJson<T>(
  method: string,
  url: string,
  body?: unknown,
  options?: RequestOptions
): Promise<T> {
  const token = await ensureCsrfToken()
  const headers: Record<string, string> = { Accept: 'application/json' }
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
  }
  if (token) {
    headers['X-XSRF-TOKEN'] = token
  }
  return request<T>(
    url,
    {
      method,
      headers,
      credentials: 'same-origin',
      body: body === undefined ? undefined : JSON.stringify(body)
    },
    options
  )
}

export async function apiPost<T>(url: string, body?: unknown, options?: RequestOptions): Promise<T> {
  return sendJson<T>('POST', url, body, options)
}

export async function apiPut<T>(url: string, body?: unknown, options?: RequestOptions): Promise<T> {
  return sendJson<T>('PUT', url, body, options)
}

export async function apiDelete<T>(url: string, options?: RequestOptions): Promise<T> {
  return sendJson<T>('DELETE', url, undefined, options)
}
