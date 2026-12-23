export function formatBytes(bytes: number | null | undefined): string {
  if (bytes === null || bytes === undefined) {
    return '-'
  }
  if (bytes < 1024) {
    return `${bytes} B`
  }
  if (bytes < 1024 * 1024) {
    return `${(bytes / 1024).toFixed(1)} KB`
  }
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`
}

export function formatKb(kb: number | null | undefined): string {
  if (kb === null || kb === undefined) {
    return '-'
  }
  return formatBytes(kb * 1024)
}

export function statusType(status: string | null | undefined): 'success' | 'danger' | 'warning' | 'info' {
  switch (status) {
    case 'SUCCESS':
      return 'success'
    case 'FAILED':
      return 'danger'
    case 'CLONING':
    case 'INDEXING':
    case 'INVESTIGATING':
    case 'BUDGET_EXCEEDED':
      return 'warning'
    case 'CONCLUDED':
      return 'success'
    default:
      return 'info'
  }
}

export function percent(rate: number | null | undefined): string {
  if (rate === null || rate === undefined) {
    return '-'
  }
  return `${(rate * 100).toFixed(2)}%`
}

export function formatDuration(ms: number | null | undefined): string {
  if (ms === null || ms === undefined) {
    return '-'
  }
  if (ms < 1000) {
    return `${ms} ms`
  }
  return `${(ms / 1000).toFixed(2)} s（${ms} ms）`
}

export function errorText(e: unknown): string {
  if (e && typeof e === 'object' && 'code' in e && 'message' in e) {
    return `${String((e as { code: unknown }).code)} - ${String((e as { message: unknown }).message)}`
  }
  return e instanceof Error ? e.message : String(e)
}
