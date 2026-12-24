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

const BACKEND_UNREACHABLE_MESSAGE = '无法连接后端服务，请确认后端已启动（http://localhost:8083）'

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

async function request<T>(url: string, init?: RequestInit): Promise<T> {
  let response: Response
  try {
    response = await fetch(url, init)
  } catch {
    throw new ApiError('NETWORK_ERROR', BACKEND_UNREACHABLE_MESSAGE)
  }
  return handle<T>(response)
}

export async function apiGet<T>(url: string): Promise<T> {
  return request<T>(url, { headers: { Accept: 'application/json' } })
}

function sendJson<T>(method: string, url: string, body?: unknown): Promise<T> {
  return request<T>(url, {
    method,
    headers: { Accept: 'application/json', 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body)
  })
}

export async function apiPost<T>(url: string, body?: unknown): Promise<T> {
  return sendJson<T>('POST', url, body)
}

export async function apiPut<T>(url: string, body?: unknown): Promise<T> {
  return sendJson<T>('PUT', url, body)
}

export async function apiDelete<T>(url: string): Promise<T> {
  return request<T>(url, { method: 'DELETE', headers: { Accept: 'application/json' } })
}
