export interface DiffStats {
  files: number
  additions: number
  deletions: number
}

export function patchReviewDecisionLabel(decision: string): string {
  switch (decision) {
    case 'APPROVED':
      return '已批准'
    case 'REJECTED':
      return '已驳回'
    case 'REWORK_REQUESTED':
      return '已要求返工'
    default:
      return decision
  }
}

export function patchReviewDecisionTag(decision: string): 'success' | 'danger' | 'warning' | 'info' {
  if (decision === 'APPROVED') return 'success'
  if (decision === 'REJECTED') return 'danger'
  if (decision === 'REWORK_REQUESTED') return 'warning'
  return 'info'
}

export function diffStats(diff: string | null | undefined): DiffStats {
  if (!diff) {
    return { files: 0, additions: 0, deletions: 0 }
  }
  let files = 0
  let additions = 0
  let deletions = 0
  const lines = diff.split('\n')
  for (let i = 0; i < lines.length; i += 1) {
    const line = lines[i]
    // Only treat "--- " as a file header when immediately followed by "+++ "; a removed
    // source line that happens to start with "-- " renders as "--- ..." inside a hunk and
    // must be counted as a deletion instead of a new file.
    if (line.startsWith('--- ') && i + 1 < lines.length && lines[i + 1].startsWith('+++ ')) {
      files += 1
      i += 1
      continue
    }
    if (line.startsWith('+')) {
      additions += 1
    } else if (line.startsWith('-')) {
      deletions += 1
    }
  }
  return { files, additions, deletions }
}

export function patchStatusTag(
  status: string | null | undefined
): 'success' | 'danger' | 'warning' | 'info' {
  switch (status) {
    case 'READY':
      return 'success'
    case 'FAILED':
      return 'danger'
    case 'PENDING':
    case 'GENERATING':
      return 'warning'
    default:
      return 'info'
  }
}

export function sandboxStatusTag(
  status: string | null | undefined
): 'success' | 'danger' | 'warning' | 'info' {
  switch (status) {
    case 'PASSED':
      return 'success'
    case 'APPLY_FAILED':
    case 'COMPILE_FAILED':
    case 'TEST_FAILED':
    case 'FAILED':
      return 'danger'
    case 'DEPENDENCY_UNAVAILABLE':
    case 'TIMEOUT':
      return 'warning'
    case 'PENDING':
    case 'RUNNING':
      return 'warning'
    default:
      return 'info'
  }
}

export function shortHash(hash: string | null | undefined): string {
  if (!hash) return '-'
  return hash.length > 16 ? `${hash.slice(0, 16)}…` : hash
}
