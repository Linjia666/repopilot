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

export type TicketStatus =
  | 'OPEN'
  | 'INVESTIGATING'
  | 'WAITING_REVIEW'
  | 'FIXING'
  | 'VERIFYING'
  | 'RESOLVED'
  | 'REJECTED'

export type TicketPriority = 'P0' | 'P1' | 'P2' | 'P3'

export type TicketBugType =
  | 'FUNCTIONAL'
  | 'DATA'
  | 'PERFORMANCE'
  | 'SECURITY'
  | 'COMPATIBILITY'
  | 'CONFIG'
  | 'OTHER'

export type TicketInvestigationTaskStatus =
  | 'PENDING'
  | 'INVESTIGATING'
  | 'CONCLUDED'
  | 'FAILED'
  | 'BUDGET_EXCEEDED'

export interface TicketSummaryView {
  id: number
  ticketNo: string
  title: string
  priority: TicketPriority
  bugType: TicketBugType
  status: TicketStatus
  repositoryId: number
  repositoryFullName: string | null
  snapshotId: number | null
  commitSha: string | null
  traceId: string | null
  reporter: string
  assignee: string | null
  createdAt: string
  updatedAt: string
}

export interface TicketInvestigationView {
  id: number
  ticketId: number
  investigationTaskId: number
  relationType: string
  createdBy: string
  createdAt: string
  taskStatus: TicketInvestigationTaskStatus
  question: string
  errorCode: string | null
  errorMessage: string | null
  stepCount: number | null
  durationMs: number | null
  taskCreatedAt: string
  startedAt: string | null
  finishedAt: string | null
}

export interface TicketCommentView {
  id: number
  ticketId: number
  author: string
  commentType: string
  content: string
  createdAt: string
}

export interface TicketAuditView {
  id: number
  ticketId: number
  entityType: string
  entityId: number | null
  action: string
  fromState: string | null
  toState: string | null
  actorType: string
  actor: string
  detailJson: string | null
  createdAt: string
}

export interface TicketDetailView {
  id: number
  ticketNo: string
  title: string
  description: string
  priority: TicketPriority
  bugType: TicketBugType
  status: TicketStatus
  repositoryId: number
  repositoryFullName: string | null
  snapshotId: number | null
  commitSha: string | null
  branch: string | null
  snapshotCommitSha: string | null
  snapshotBranch: string | null
  environment: string | null
  traceId: string | null
  errorFingerprint: string | null
  stackLog: string | null
  reporter: string
  assignee: string | null
  resolutionCode: string | null
  resolutionSummary: string | null
  resolvedAt: string | null
  rejectedReason: string | null
  lockVersion: number
  createdAt: string
  updatedAt: string
  investigations: TicketInvestigationView[]
  latestInvestigation: TicketInvestigationView | null
  comments: TicketCommentView[]
  businessModules: TicketBusinessModuleView[]
}

export interface TicketPayload {
  repositoryId: number | null
  snapshotId: number | null
  commitSha: string
  title: string
  description: string
  priority: TicketPriority
  bugType: TicketBugType
  stackLog: string
  traceId: string
  environment: string
  reporter?: string
  assignee: string
  operator?: string
  lockVersion?: number
}

export type BusinessAssetType = 'API' | 'DATA_TABLE' | 'PROCESS' | 'DOC_LINK'

export type CodeRefValidationStatus = 'FOUND' | 'NOT_FOUND' | 'NO_INDEX' | 'NO_SNAPSHOT'

export interface BusinessAssetView {
  id: number
  moduleId: number
  assetType: BusinessAssetType
  name: string
  identifier: string | null
  detail: string | null
  url: string | null
  createdBy: string
  updatedBy: string
  createdAt: string
  updatedAt: string
}

export interface BusinessCodeRefView {
  id: number
  moduleId: number
  filePath: string
  qualifiedName: string
  validationStatus: CodeRefValidationStatus
  validatedSnapshotId: number | null
  validatedIndexJobId: number | null
  validatedAt: string | null
  stale: boolean
  createdBy: string
  updatedBy: string
  createdAt: string
  updatedAt: string
}

export interface BusinessModuleSummaryView {
  id: number
  repositoryId: number
  repositoryFullName: string | null
  name: string
  summary: string | null
  owner: string | null
  lockVersion: number
  assetCount: number
  codeRefCount: number
  foundCount: number
  notFoundCount: number
  noIndexCount: number
  noSnapshotCount: number
  linkedTicketCount: number
  createdAt: string
  updatedAt: string
}

export interface LinkedTicketView {
  ticketId: number
  ticketNo: string
  title: string
  status: TicketStatus
  priority: TicketPriority
  bugType: TicketBugType
  repositoryId: number
  deletedAt: string | null
  linkedBy: string
  linkedAt: string
}

export interface BusinessModuleDetailView {
  id: number
  repositoryId: number
  repositoryFullName: string | null
  name: string
  summary: string | null
  description: string | null
  owner: string | null
  lockVersion: number
  currentSnapshotId: number | null
  currentSnapshotCommitSha: string | null
  currentIndexJobId: number | null
  assetCount: number
  codeRefCount: number
  foundCount: number
  notFoundCount: number
  noIndexCount: number
  noSnapshotCount: number
  linkedTicketCount: number
  assets: BusinessAssetView[]
  codeRefs: BusinessCodeRefView[]
  linkedTickets: LinkedTicketView[]
  createdAt: string
  updatedAt: string
}

export interface TicketBusinessModuleView {
  moduleId: number
  moduleName: string
  summary: string | null
  owner: string | null
  repositoryId: number
  assetCount: number
  codeRefCount: number
  foundCount: number
  notFoundCount: number
  noIndexCount: number
  noSnapshotCount: number
  linkedBy: string
  linkedAt: string
}

export interface BusinessModulePayload {
  name: string
  summary: string
  description: string
  owner: string
  operator: string
  lockVersion?: number
}

export interface BusinessAssetPayload {
  assetType: BusinessAssetType
  name: string
  identifier: string
  detail: string
  url: string
  operator: string
}

export interface BusinessCodeRefPayload {
  filePath: string
  qualifiedName: string
  operator: string
}

export interface BusinessModuleImportPayload {
  operator: string
  modules: {
    name: string
    summary?: string
    description?: string
    owner?: string
    assets?: {
      assetType: BusinessAssetType
      name: string
      identifier?: string
      detail?: string
      url?: string
    }[]
    codeRefs?: { filePath: string; qualifiedName: string }[]
  }[]
}

export interface ImportCounts {
  created: number
  updated: number
  unchanged: number
}

export interface ImportItemResultView {
  index: number
  name: string
  status: 'CREATED' | 'UPDATED' | 'UNCHANGED' | 'FAILED'
  moduleId: number | null
  assets: ImportCounts
  codeRefs: ImportCounts
  errors: string[]
}

export interface BusinessModuleImportReportView {
  repositoryId: number
  total: number
  created: number
  updated: number
  unchanged: number
  failed: number
  items: ImportItemResultView[]
}

// ---------- Phase 9: patch review & delivery ----------

export type PatchReviewDecision = 'APPROVED' | 'REJECTED' | 'REWORK_REQUESTED'

export interface PatchReviewView {
  id: number
  ticketId: number
  investigationTaskId: number
  patchSuggestionId: number
  patchVersion: number
  patchValidationId: number
  diffHash: string
  decision: PatchReviewDecision | string
  reviewer: string
  reason: string | null
  createdAt: string
}

export interface PatchDeliveryView {
  id: number
  ticketId: number
  reviewId: number
  patchSuggestionId: number
  patchVersion: number
  patchValidationId: number
  diffHash: string
  filename: string
  diffBytes: number
  deliveredBy: string
  deliveredAt: string
}

export interface PatchCandidateView {
  investigationTaskId: number
  patchSuggestionId: number
  patchVersion: number
  patchStatus: PatchStatus | string
  modelName: string | null
  diff: string | null
  diffHash: string | null
  patchValidationId: number | null
  validationStatus: SandboxValidationStatus | string | null
  validationErrorCode: string | null
  validationErrorMessage: string | null
  validationDurationMs: number | null
  validationFinishedAt: string | null
}

export interface TicketPatchReviewView {
  ticketId: number
  ticketStatus: TicketStatus | string
  lockVersion: number
  latestInvestigationTaskId: number | null
  candidate: PatchCandidateView | null
  latestReview: PatchReviewView | null
  reviews: PatchReviewView[]
  delivery: PatchDeliveryView | null
  deliveries: PatchDeliveryView[]
  canApprove: boolean
  canReject: boolean
  canRework: boolean
  canDeliver: boolean
  approvalBlockReason: string | null
  deliveryBlockReason: string | null
}

// ---------- Phase 8: impact analysis ----------

export type ImpactInferenceStatus =
  | 'NOT_REQUESTED'
  | 'PENDING'
  | 'GENERATING'
  | 'READY'
  | 'FAILED'
  | 'SKIPPED_NO_LLM'

export type ImpactItemStatus = 'STATIC_FACT' | 'LLM_INFERENCE' | 'HUMAN_CONFIRMED'

export type ImpactCategory =
  | 'MODULE'
  | 'API'
  | 'DATA_TABLE'
  | 'PROCESS'
  | 'DOC_LINK'
  | 'UPSTREAM'
  | 'DOWNSTREAM'
  | 'TEST_FILE'
  | 'CONFIG_FILE'
  | 'RISK'

export interface ImpactItemView {
  id: number
  analysisId: number
  itemStatus: ImpactItemStatus | string
  category: ImpactCategory | string
  title: string
  detail: string | null
  evidenceFile: string | null
  evidenceStartLine: number | null
  evidenceEndLine: number | null
  evidenceIndexJobId: number | null
  evidenceRef: string | null
  relatedModuleId: number | null
  relatedModuleName: string | null
  relatedAssetId: number | null
  relatedAssetName: string | null
  confirmedBy: string | null
  confirmedAt: string | null
}

export interface ImpactAnalysisView {
  id: number
  ticketId: number
  repositoryId: number
  baseSnapshotId: number
  baseSnapshotCommitSha: string | null
  baseIndexJobId: number
  generatedBy: string
  inferenceStatus: ImpactInferenceStatus | string
  modelName: string | null
  inferenceErrorCode: string | null
  inferenceErrorMessage: string | null
  inferenceNote: string | null
  inferenceGeneratedAt: string | null
  staticCount: number
  inferenceCount: number
  confirmedCount: number
  createdAt: string
  updatedAt: string
  items: ImpactItemView[]
}

// ---------- Phase 10: test quality ----------

export type TestCaseStatus = 'PASSED' | 'FAILED' | 'ERROR' | 'SKIPPED'

export interface TestCaseResultView {
  id: number
  summaryId: number
  patchValidationId: number
  suiteName: string | null
  classname: string | null
  testName: string
  status: TestCaseStatus | string
  durationMs: number | null
  failureMessage: string | null
  failureDetail: string | null
  compareTag: string
}

export interface TestQualitySummaryView {
  id: number | null
  patchValidationId: number
  reportStatus: 'AVAILABLE' | 'NOT_AVAILABLE' | string
  reasonCode: string | null
  reason: string | null
  parseNote: string | null
  testVerdict: 'PASSED' | 'FAILED' | 'ALL_SKIPPED' | 'NOT_AVAILABLE' | string
  validationStatus: string
  totalCount: number | null
  passedCount: number | null
  failedCount: number | null
  errorCount: number | null
  skippedCount: number | null
  caseDurationMs: number | null
  reportFileCount: number | null
  casesTruncated: boolean
  coverageStatus: string
  lineCoveragePct: number | null
  branchCoveragePct: number | null
  baselineValidationId: number | null
  baselineReportStatus: string | null
  compareStatus: string
  compareNote: string | null
  newFailureCount: number | null
  fixedFailureCount: number | null
  unchangedFailureCount: number | null
  caseListTruncated: boolean
  cases: TestCaseResultView[]
  createdAt: string | null
  updatedAt: string | null
}

// ---------- Phase 11: knowledge ----------

export type KnowledgeStatus = 'DRAFT' | 'PUBLISHED'

export interface KnowledgeRefView {
  id: number
  refType: string
  refId: number
  refLabel: string
  sortOrder: number
}

export interface KnowledgeEntryView {
  id: number
  sourceTicketId: number
  sourceTicketNo: string | null
  sourceTaskId: number | null
  repositoryId: number
  repositoryFullName: string | null
  errorFingerprint: string | null
  title: string
  rootCause: string
  fixSummary: string
  verificationSummary: string
  status: KnowledgeStatus | string
  redactionApplied: boolean
  editedBy: string | null
  publishedBy: string | null
  publishedAt: string | null
  lockVersion: number
  createdAt: string
  updatedAt: string
  refs: KnowledgeRefView[]
  investigationTaskId: number | null
  patchSuggestionId: number | null
  patchValidationId: number | null
}

export interface SimilarKnowledgeItemView {
  id: number
  title: string
  sourceTicketId: number
  sourceTicketNo: string | null
  errorFingerprint: string | null
  matchType: string
  fingerprintMatched: boolean
  matchedKeywords: string[]
  keywordScore: number
  rootCauseExcerpt: string
  fixSummaryExcerpt: string
  verificationSummaryExcerpt: string
  publishedBy: string | null
  publishedAt: string | null
}

export interface SimilarKnowledgeView {
  ticketId: number
  fingerprintPresent: boolean
  errorFingerprint: string | null
  keywordCount: number
  keywords: string[]
  items: SimilarKnowledgeItemView[]
}

export interface KnowledgeUpdatePayload {
  title: string
  rootCause: string
  fixSummary: string
  verificationSummary: string
  editedBy: string
  lockVersion: number
}

export interface KnowledgePublishPayload {
  operator: string
  lockVersion: number
}

export interface IngestEventResultView {
  id: number
  eventId: string
  status: string
  duplicated: boolean
  ticketId: number | null
  ticketNo: string | null
  primaryEventId: number | null
  mergeCount: number
  errorFingerprint: string | null
  decisionReason: string | null
  redactionApplied: boolean
}

export interface EventSummaryView {
  id: number
  eventId: string
  serviceName: string
  severity: string
  eventType: string
  errorType: string | null
  errorFingerprint: string | null
  traceId: string | null
  status: string
  decisionReason: string | null
  mergeCount: number
  primaryEventId: number | null
  ticketId: number | null
  redactionApplied: boolean
  createdAt: string
}

export interface EventDetailView extends EventSummaryView {
  anomalyCode: string | null
  fingerprintSource: string | null
  payloadHash: string
  mergeKey: string | null
  environment: string | null
  occurredAt: string | null
  title: string
  description: string
  stackLog: string | null
  businessContextJson: string | null
  retryCount: number
  lastErrorCode: string | null
  lastErrorMessage: string | null
  updatedAt: string
}

export interface EventServiceMappingView {
  id: number
  serviceName: string
  repositoryId: number
  repositoryFullName: string | null
  snapshotId: number | null
  snapshotCommitSha: string | null
  enabled: boolean
  createdBy: string
  updatedBy: string
  createdAt: string
  updatedAt: string
}

export interface EventServiceMappingPayload {
  serviceName: string
  repositoryId: number
  snapshotId?: number | null
  operator: string
}

export interface RuntimeEvidenceCitationView {
  id: number
  taskId: number
  citationType: 'LOG' | 'BUSINESS_RECORD'
  sourceId: string
  traceId: string | null
  recordKey: string | null
  note: string | null
  queriedAt: string
  verifiedAt: string
  status: 'ACCEPTED' | 'REJECTED'
  rejectReason: string | null
}

export interface RuntimeLogView {
  logId: string
  serviceName: string
  traceId: string | null
  level: string
  eventName: string | null
  message: string
  occurredAt: string | null
  receivedAt: string | null
  source: string
  redactionApplied: boolean
  queriedAt: string
}

export interface RuntimeBusinessRecordView {
  id: number
  serviceName: string
  recordType: string
  recordKey: string
  traceId: string | null
  occurredAt: string | null
  capturedAt: string
  dataJson: string
  redactionApplied: boolean
  queriedAt: string
}

export interface RuntimeEvidenceBundleView {
  taskId: number | null
  ticketId: number | null
  traceId: string | null
  accepted: RuntimeEvidenceCitationView[]
  rejected: RuntimeEvidenceCitationView[]
  logs: RuntimeLogView[]
  records: RuntimeBusinessRecordView[]
  queriedAt: string
}

// ---------- Phase 15: patch repair loop ----------

export interface PatchRepairCompileError {
  file: string | null
  line: number | null
  message: string
}

export interface PatchRepairFailedTest {
  classname: string | null
  testName: string | null
  status: string | null
  message: string | null
}

export interface PatchRepairBaselineCompare {
  baselineValidationId: number | null
  baselineReportStatus: string | null
  compareStatus: string | null
  newFailureCount: number | null
  fixedFailureCount: number | null
  unchangedFailureCount: number | null
  compareNote: string | null
}

export interface PatchRepairFeedback {
  round: number
  sourcePatchVersion: number
  sourceValidationId: number | null
  sandboxStatus: string | null
  errorCode: string | null
  errorMessage: string | null
  compileErrors: PatchRepairCompileError[]
  failedTests: PatchRepairFailedTest[]
  baselineCompare: PatchRepairBaselineCompare | null
  editRejections: string[]
  logExcerpt: string | null
}

export interface PatchRepairTestQualityView {
  summaryId: number | null
  reportStatus: string | null
  reasonCode: string | null
  reason: string | null
  testVerdict: string | null
  totalCount: number | null
  passedCount: number | null
  failedCount: number | null
  errorCount: number | null
  skippedCount: number | null
  caseDurationMs: number | null
  baselineValidationId: number | null
  baselineReportStatus: string | null
  compareStatus: string | null
  compareNote: string | null
  newFailureCount: number | null
  fixedFailureCount: number | null
  unchangedFailureCount: number | null
}

export interface PatchRepairLoopView {
  id: number
  ticketId: number
  investigationTaskId: number
  initialPatchSuggestionId: number
  initialPatchVersion: number
  initialValidationId: number | null
  status: string
  maxRounds: number
  roundsUsed: number
  finalPatchSuggestionId: number | null
  finalPatchVersion: number | null
  finalValidationId: number | null
  errorCode: string | null
  errorMessage: string | null
  createdAt: string | null
  startedAt: string | null
  finishedAt: string | null
}

export interface PatchRepairRoundView {
  id: number
  loopId: number
  roundNo: number
  status: string
  failureStage: string | null
  sourcePatchSuggestionId: number
  sourcePatchVersion: number
  sourceValidationId: number | null
  feedbackSummary: string | null
  feedback: PatchRepairFeedback | null
  generatedPatchSuggestionId: number | null
  generatedPatchVersion: number | null
  patchModelName: string | null
  generatedPatchStatus: string | null
  generatedPatchDiff: string | null
  generatedPatchErrorCode: string | null
  generatedPatchErrorMessage: string | null
  validationId: number | null
  validationStatus: string | null
  validationErrorCode: string | null
  validationErrorMessage: string | null
  testQuality: PatchRepairTestQualityView | null
  llmCallCount: number
  errorCode: string | null
  errorMessage: string | null
  createdAt: string | null
  startedAt: string | null
  finishedAt: string | null
}

export interface PatchRepairTrajectoryView {
  ticketId: number
  ticketStatus: string
  lockVersion: number | null
  latestInvestigationTaskId: number | null
  latestPatchSuggestionId: number | null
  latestPatchVersion: number | null
  latestPatchStatus: string | null
  latestPatchModelName: string | null
  latestValidationId: number | null
  latestValidationStatus: string | null
  canStart: boolean
  startBlockReason: string | null
  maxRounds: number
  loop: PatchRepairLoopView | null
  rounds: PatchRepairRoundView[]
}

// ---------- Phase 16: G4 pull request & CI ----------

export interface PullRequestView {
  id: number
  ticketId: number
  deliveryId: number
  reviewId: number
  patchSuggestionId: number
  patchVersion: number
  patchValidationId: number
  diffHash: string
  repositoryId: number
  repositoryFullName: string | null
  baseBranch: string
  baseCommitSha: string
  branchName: string
  commitSha: string
  prNumber: number
  prUrl: string
  prState: string
  ciStatus: string
  ciSummary: string | null
  ciCheckedAt: string | null
  createdBy: string
  createdAt: string
  updatedAt: string
}

export interface TicketPullRequestView {
  ticketId: number
  ticketStatus: TicketStatus | string
  lockVersion: number
  tokenConfigured: boolean
  repositoryAllowed: boolean
  repositoryFullName: string | null
  baseBranch: string | null
  baseCommitSha: string | null
  deliveryId: number | null
  reviewId: number | null
  patchSuggestionId: number | null
  patchVersion: number | null
  patchValidationId: number | null
  validationStatus: string | null
  diffHash: string | null
  branchNameCandidate: string | null
  pullRequest: PullRequestView | null
  eligible: boolean
  blockReasons: string[]
  canCreate: boolean
  createBlockReason: string | null
}
