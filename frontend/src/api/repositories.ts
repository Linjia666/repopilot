import { apiDelete, apiGet, apiPost } from './http'
import type {
  CloneJobView,
  CreateRepositoryResponse,
  RepositoryView,
  SnapshotView,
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
