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

export interface IndexJobView {
  id: number
  snapshotId: number
  latestSuccessJobId: number | null
  status: 'PENDING' | 'INDEXING' | 'SUCCESS' | 'FAILED'
  totalFiles: number
  processedFiles: number
  parsed: number
  parseFailed: number
  skipped: number
  skippedSensitive: number
  symbolCount: number
  callEdgeCount: number
  resolved: number
  unresolved: number
  parseSuccessRate: number | null
  callResolutionRate: number | null
  durationMs: number | null
  errorCode: string | null
  errorMessage: string | null
  createdAt: string
  startedAt: string | null
  finishedAt: string | null
}

export interface IndexedFileView {
  id: number
  path: string
  language: string | null
  sizeBytes: number
  lineCount: number | null
  parseStatus: string
  parseError: string | null
}

export interface SymbolDefinitionView {
  id: number
  indexJobId: number
  fileId: number
  filePath: string
  parentSymbolId: number | null
  kind: string
  name: string
  qualifiedName: string
  signature: string
  qualifiedSignature: string | null
  visibility: string
  startLine: number
  endLine: number
}

export interface PageView<T> {
  items: T[]
  total: number
  page: number
  size: number
  totalPages: number
}

export interface CallEdgeView {
  id: number
  callerSymbolId: number
  callerKind: string
  callerName: string
  callerQualifiedName: string
  callerSignature: string
  callerFilePath: string
  callerStartLine: number
  calleeSymbolId: number | null
  calleeKind: string | null
  calleeName: string
  calleeSignature: string | null
  calleeQualifiedName: string | null
  calleeFilePath: string | null
  calleeStartLine: number | null
  callFilePath: string
  callLine: number
  resolutionStatus: 'RESOLVED' | 'UNRESOLVED'
}

export interface SearchView {
  query: string
  indexJobId: number
  files: IndexedFileView[]
  filesTotal: number
  symbols: SymbolDefinitionView[]
  symbolsTotal: number
}

export interface SourceLineView {
  line: number
  text: string
}

export interface SourceView {
  snapshotId: number
  commitSha: string
  path: string
  language: string
  startLine: number
  endLine: number
  totalLines: number
  lines: SourceLineView[]
}
