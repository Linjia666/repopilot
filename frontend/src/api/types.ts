export interface RepositoryView {
  id: number
  owner: string
  name: string
  fullName: string
  htmlUrl: string
  defaultBranch: string
  sizeKb: number
  latestJobStatus: string | null
  latestJobId: number | null
  snapshotCount: number
  createdAt: string
  updatedAt: string
}

export interface CreateRepositoryResponse {
  repositoryId: number
  cloneJobId: number
  snapshotId: number | null
  status: string
}

export interface CloneJobView {
  id: number
  repositoryId: number
  snapshotId: number | null
  status: string
  errorCode: string | null
  errorMessage: string | null
  createdAt: string
  startedAt: string | null
  finishedAt: string | null
}

export interface SnapshotView {
  id: number
  repositoryId: number
  commitSha: string
  branch: string
  fileCount: number
  totalBytes: number
  createdAt: string
}

export type TreeEntryType = 'FILE' | 'DIR' | 'SYMLINK' | 'SUBMODULE'

export interface TreeEntry {
  path: string
  name: string
  type: TreeEntryType
  size: number | null
  blobId: string | null
  sensitive: boolean
  hasChildren: boolean | null
}

export interface TreeView {
  path: string
  commitSha: string
  entries: TreeEntry[]
}
