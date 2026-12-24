import { apiDelete, apiGet, apiPost } from './http'
import type {
  CallEdgeView,
  CloneJobView,
  CreateRepositoryResponse,
  IndexJobView,
  PageView,
  RepositoryView,
  SearchView,
  SecretFindingsView,
  SnapshotView,
  SourceView,
  SymbolDefinitionView,
  TreeView
} from './types'

export function listRepositories(): Promise<RepositoryView[]> {
  return apiGet<RepositoryView[]>('/api/repositories')
}

export function getRepository(id: number): Promise<RepositoryView> {
  return apiGet<RepositoryView>(`/api/repositories/${id}`)
}

export function addRepository(url: string): Promise<CreateRepositoryResponse> {
  return apiPost<CreateRepositoryResponse>('/api/repositories', { url })
}

export function syncRepository(id: number): Promise<CreateRepositoryResponse> {
  return apiPost<CreateRepositoryResponse>(`/api/repositories/${id}/sync`)
}

export function listSnapshots(id: number): Promise<SnapshotView[]> {
  return apiGet<SnapshotView[]>(`/api/repositories/${id}/snapshots`)
}

export function deleteRepository(id: number): Promise<null> {
  return apiDelete<null>(`/api/repositories/${id}`)
}

export function getCloneJob(id: number): Promise<CloneJobView> {
  return apiGet<CloneJobView>(`/api/clone-jobs/${id}`)
}

export function getTree(snapshotId: number, path?: string): Promise<TreeView> {
  const query = path ? `?path=${encodeURIComponent(path)}` : ''
  return apiGet<TreeView>(`/api/snapshots/${snapshotId}/tree${query}`)
}

export async function waitForJob(jobId: number, intervalMs = 1000, maxAttempts = 180): Promise<CloneJobView> {
  let job = await getCloneJob(jobId)
  let attempts = 0
  while (job.status === 'PENDING' || job.status === 'CLONING') {
    if (attempts >= maxAttempts) {
      return job
    }
    attempts += 1
    await new Promise((resolve) => setTimeout(resolve, intervalMs))
    job = await getCloneJob(jobId)
  }
  return job
}

export function getSnapshotIndex(snapshotId: number): Promise<IndexJobView | null> {
  return apiGet<IndexJobView | null>(`/api/snapshots/${snapshotId}/index`)
}

export function startIndex(snapshotId: number): Promise<IndexJobView> {
  return apiPost<IndexJobView>(`/api/snapshots/${snapshotId}/index`)
}

export function getIndexJob(id: number): Promise<IndexJobView> {
  return apiGet<IndexJobView>(`/api/index-jobs/${id}`)
}

export interface DefinitionQuery {
  name?: string
  exact?: boolean
  kind?: string
  page?: number
  size?: number
}

export function getDefinitions(
  snapshotId: number,
  query: DefinitionQuery = {}
): Promise<PageView<SymbolDefinitionView>> {
  const params = new URLSearchParams()
  if (query.name) {
    params.set('name', query.name)
  }
  if (query.exact) {
    params.set('exact', 'true')
  }
  if (query.kind) {
    params.set('kind', query.kind)
  }
  params.set('page', String(query.page ?? 1))
  params.set('size', String(query.size ?? 20))
  return apiGet<PageView<SymbolDefinitionView>>(
    `/api/snapshots/${snapshotId}/symbols/definitions?${params.toString()}`
  )
}

export function getSymbol(snapshotId: number, symbolId: number): Promise<SymbolDefinitionView> {
  return apiGet<SymbolDefinitionView>(`/api/snapshots/${snapshotId}/symbols/${symbolId}`)
}

export function getCallers(
  snapshotId: number,
  symbolId: number,
  page = 1,
  size = 50
): Promise<PageView<CallEdgeView>> {
  return apiGet<PageView<CallEdgeView>>(
    `/api/snapshots/${snapshotId}/symbols/${symbolId}/callers?page=${page}&size=${size}`
  )
}

export function getCallees(
  snapshotId: number,
  symbolId: number,
  page = 1,
  size = 50
): Promise<PageView<CallEdgeView>> {
  return apiGet<PageView<CallEdgeView>>(
    `/api/snapshots/${snapshotId}/symbols/${symbolId}/callees?page=${page}&size=${size}`
  )
}

export function searchSnapshot(snapshotId: number, q: string): Promise<SearchView> {
  return apiGet<SearchView>(`/api/snapshots/${snapshotId}/search?q=${encodeURIComponent(q)}`)
}

export function getSecretFindings(snapshotId: number): Promise<SecretFindingsView> {
  return apiGet<SecretFindingsView>(`/api/snapshots/${snapshotId}/secret-findings`)
}

export function getSource(
  snapshotId: number,
  path: string,
  startLine?: number,
  endLine?: number
): Promise<SourceView> {
  const params = new URLSearchParams()
  params.set('path', path)
  if (startLine !== undefined) {
    params.set('startLine', String(startLine))
  }
  if (endLine !== undefined) {
    params.set('endLine', String(endLine))
  }
  return apiGet<SourceView>(`/api/snapshots/${snapshotId}/source?${params.toString()}`)
}
