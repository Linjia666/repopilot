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

export type ConfidenceLevel = 'HIGH' | 'MEDIUM' | 'LOW'

export interface EvidenceRef {
  file: string
  startLine: number | null
  endLine: number | null
  resolutionStatus: 'RESOLVED' | 'UNRESOLVED' | null
  calleeName: string | null
}

export interface RootCauseHypothesis {
  hypothesis: string
  confidence: ConfidenceLevel
}

export interface ReportCallEdge {
  callLine: number
  caller: string | null
  callee: string
  resolution: 'RESOLVED' | 'UNRESOLVED' | null
}

export interface UnresolvedCallEdge {
  callLine: number
  calleeName: string
}

export interface ReportEvidenceItem {
  file: string
  startLine: number
  endLine: number
  note: string
  callEdge: ReportCallEdge | null
  unresolved: boolean | null
  unresolvedCallEdges: UnresolvedCallEdge[] | null
}

export interface RejectedEvidenceItem {
  file: string | null
  startLine: number | null
  endLine: number | null
  note: string | null
  callEdge: ReportCallEdge | null
  reasons: string[]
}

export interface EvidenceSummary {
  submitted: number
  valid: number
  rejected: number
}

export interface InvestigationReport {
  problemRestatement: string
  rootCauseHypotheses: RootCauseHypothesis[]
  evidence: ReportEvidenceItem[]
  impactScope: string
  fixSuggestions: string[]
  confidence: ConfidenceLevel
  uncertainties: string[]
  evidenceSummary: EvidenceSummary
  rejectedEvidence: RejectedEvidenceItem[]
  warnings: string[]
  confidenceAdjusted: boolean
  unresolvedEvidenceCount: number
}

export interface InvestigationTaskView {
  id: number
  snapshotId: number
  indexJobId: number | null
  question: string
  status: 'PENDING' | 'INVESTIGATING' | 'CONCLUDED' | 'FAILED' | 'BUDGET_EXCEEDED'
  modelName: string
  maxSteps: number
  maxDurationSeconds: number
  stepCount: number
  llmRounds: number
  toolCallCount: number
  duplicateCallCount: number
  durationMs: number | null
  errorCode: string | null
  errorMessage: string | null
  createdAt: string
  startedAt: string | null
  finishedAt: string | null
  report: InvestigationReport | null
}

export interface InvestigationSummaryView {
  id: number
  snapshotId: number
  indexJobId: number | null
  question: string
  status: InvestigationTaskView['status']
  modelName: string
  stepCount: number
  llmRounds: number
  toolCallCount: number
  duplicateCallCount: number
  durationMs: number | null
  errorCode: string | null
  errorMessage: string | null
  createdAt: string
  startedAt: string | null
  finishedAt: string | null
}

export type InvestigationStepType = 'THOUGHT' | 'TOOL_CALL' | 'TOOL_RESULT' | 'CONCLUSION'

export interface InvestigationStepView {
  id: number
  taskId: number
  seq: number
  stepType: InvestigationStepType
  toolName: string | null
  toolArgs: string | null
  resultSummary: string | null
  resultStatus: string | null
  evidenceRefs: EvidenceRef[]
  durationMs: number | null
  createdAt: string
}

export type PatchStatus = 'PENDING' | 'GENERATING' | 'READY' | 'FAILED'

export interface PatchEditItem {
  index: number
  file: string | null
  originalSnippet: string | null
  replacementSnippet: string | null
  rationale: string | null
}

export interface PatchValidationItem {
  index: number
  file: string | null
  status: 'ACCEPTED' | 'REJECTED'
  reason: string | null
  matchStartLine: number | null
  matchEndLine: number | null
}

export interface PatchValidationView {
  submitted: number
  accepted: number
  rejected: number
  filesChanged: string[]
  items: PatchValidationItem[]
}

export interface PatchSuggestionView {
  id: number
  taskId: number
  version: number
  status: PatchStatus
  modelName: string | null
  diff: string | null
  edits: PatchEditItem[]
  validation: PatchValidationView | null
  errorCode: string | null
  errorMessage: string | null
  durationMs: number | null
  createdAt: string
  startedAt: string | null
  finishedAt: string | null
}

export interface PatchSuggestionSummaryView {
  id: number
  taskId: number
  version: number
  status: PatchStatus
  modelName: string | null
  durationMs: number | null
  errorCode: string | null
  errorMessage: string | null
  createdAt: string
  startedAt: string | null
  finishedAt: string | null
}

export type SandboxValidationStatus =
  | 'PENDING'
  | 'RUNNING'
  | 'PASSED'
  | 'APPLY_FAILED'
  | 'COMPILE_FAILED'
  | 'TEST_FAILED'
  | 'DEPENDENCY_UNAVAILABLE'
  | 'TIMEOUT'
  | 'FAILED'

export interface SandboxValidationView {
  id: number
  patchSuggestionId: number
  patchVersion: number
  status: SandboxValidationStatus
  errorCode: string | null
  errorMessage: string | null
  logText: string | null
  exitCode: number | null
  image: string | null
  durationMs: number | null
  createdAt: string
  startedAt: string | null
  finishedAt: string | null
}

export interface SecretFindingView {
  path: string
  line: number
  type: string
  maskedSnippet: string
}

export interface SecretFindingsView {
  snapshotId: number
  indexJobId: number
  scanned: boolean
  filesScanned: number
  filesSkippedSensitive: number
  findingCount: number
  truncated: boolean
  findings: SecretFindingView[]
}
