# Phase 14 验收记录：运行时证据中心

- 基线：`HEAD d6b62b9`（Phase 13 + UI 改版已提交，后端 531 测试）
- 纪律：不做 RepoPilot git 写操作；夹具独立仓库新增 1 个 commit `53b02b5`（不 amend）；不改 `application.properties`；密钥/Token 仅注入进程；默认 `glm-4-flash`，未调用 `glm-4-plus`；正式调查 2 次（硬上限 2）+ 交付审过破例追加 1 次（任务 #58）+ 修复切片复测 1 次（任务 #59，共 4 次，之后不再追加）；旧 531 测试零删改；不跑 `mvn clean`；Maven 限堆 `-Xmx512m` 且不与前端构建并行；未实测绝不标通过。

## 1. 已实现内容

### 1.1 三张新表（只 `CREATE TABLE IF NOT EXISTS`，不 ALTER 旧表）
- `runtime_log_entry`：`log_id` 唯一、`service_name`、`trace_id`、`level`、`event_name`、`message`、`occurred_at/received_at`、`source`、`payload_hash`、`redaction_applied`、`retention_until`；索引 `(trace_id, occurred_at)`、`(service_name, level, occurred_at)`、`(retention_until)`。
- `runtime_business_record`：`service_name/record_type/record_key/trace_id/occurred_at/captured_at/data_json/redaction_applied/payload_hash/retention_until`；唯一键 `(service_name, record_type, record_key, payload_hash)`。
- `runtime_evidence_citation`：`task_id/citation_type/source_id/trace_id/record_key/note/queried_at/verified_at/status/reject_reason`，逐条留痕 `ACCEPTED` / `REJECTED`。

### 1.2 接入、鉴权、脱敏与保留
- `POST /api/runtime/logs`、`POST /api/runtime/business-records`、`POST /api/runtime/pull` 复用 Phase 13 `EventIngestAuth`：必须携带 `X-Ingest-Token`，与进程环境变量 `REPOPILOT_INGEST_TOKEN` 常量时间比较；未配置返回 `503 INGEST_NOT_CONFIGURED`（fail-closed），错误 token 返回 `401 EVENT_AUTH_FAILED`。
- 入库前清洗控制字符与 ANSI，`SecretScanner` 掩码并递归规范化嵌套 `businessContext` 的敏感键；批次上限 100 条 / 256KB，单条日志 4000 字、业务记录 8000 字；`recordType` 白名单 `ORDER / PAYMENT / NOTIFY_RECORD / LEDGER_ENTRY`。
- 默认保留 7 天（`REPOPILOT_RUNTIME_RETENTION_DAYS`），`@Scheduled` 按 `retention_until` 有界清理（间隔 `repopilot.runtime.cleanup-interval-ms` 默认 600000ms，单批上限）。
- 只读红线：绝不直连业务库、绝不执行任意 SQL/命令。`/api/runtime/pull` 使用确定性 GET 白名单模板（`/api/orders/{orderId}`、`/api/orders/{orderId}/payments`、`/api/notifies?orderId=`、`/api/accounts/ledger?orderId=`），`orderId` 正则 `[A-Za-z0-9._-]{1,64}` 且拒绝 `..`，HTTP 超时 2s、行数上限 100；即使上游忽略 `orderId` 过滤，入库前仍按 `orderId` 剔除其他订单的入账流水，避免证据错归属。

### 1.3 Agent 工具与证据校验
- 新增只读工具 `query_logs_by_trace`、`query_business_record`，纳入工具白名单、单轮预算、规范指纹防重复、结果截断与来源标注（`source` + `queriedAt`）。每任务 `RuntimeReadTracker`（`ThreadLocal`，`finally` 清理）记录工具实际返回的 `logId` 与业务记录 `id`。
- `InvestigationReport` / `ReportEvidenceItem` record 组件不变；`runtimeEvidence` 为可选顶层字段，引用持久化在 `runtime_evidence_citation`。校验器要求：来源必须命中本任务工具实际返回结果、证据库中真实存在、`traceId` 与记录一致且与工单链路一致（跨链路须在 note 显式标注）、业务记录 `recordKey` 一致；否则 `REJECTED` 并写拒绝原因。
- 置信度：代码与运行时均为 0 → `LOW`；仅有运行时证据无有效可执行代码证据 → 上限 `MEDIUM`；`HIGH` 仍需至少 1 条有效可执行代码证据。知识库隔离不变（不是工具、不是证据、不注入调查 prompt）。
- 前端 `RuntimeEvidencePanel.vue` 在调查详情与工单详情展示有效/被拒引用、日志时间线、业务记录卡片、脱敏标记与查询时间；后端不可达显 `el-alert` + 重试，不摆空表；沿用 `design-system/repopilot` 令牌。

## 2. 实机全链路原始结果

### 2.1 fail-closed 验证（首次启动）
后端 8083 未注入 `REPOPILOT_INGEST_TOKEN` 时，夹具上报日志与事件均返回 `503 INGEST_NOT_CONFIGURED`，运行时证据库 0 条；随后停止后端、进程注入 token 重启，链路恢复。

### 2.2 重复回调 → 事件自动建单 → 运行时证据入库
夹具独立仓库 commit `53b02b5`（父 `85eab4e`，不 amend，保留重复入账故障）；新增 `RuntimeEvidenceReporter` 默认 OFF，仅 `REPOPILOT_RUNTIME_ENABLED=true` 时启用；快照 #16、索引 job #18 `SUCCESS`。

| 链路 | 订单 / notifyId | 余额 / 入账 | 运行时日志 | 业务记录 | 事件 | 自动工单 |
|---|---|---|---|---|---|---|
| `tr-p14-live-002` | `O-1001` / `N-P14-1002` | 200（expected 100，actual 200） | 11 条 | 6 条 | #36 `TICKET_CREATED` | #20 `BUG-20261228-0001` |
| `tr-p14-live-003` | `O-1002` / `N-P14-1003` | 400（ledgerCount=4） | 9 条 | 6 条 | #37 `TICKET_CREATED` | #21 `BUG-20261228-0002` |

原始脚本与结果：`target/scratch/p14-live-flow.mjs`、`p14-live-flow.json`、`p14-live-flow-003.json`；日志 `target/scratch/backend-p14-live.log`、`fixture-p14-live.log`。

### 2.3 正式 LLM 调查结果（如实记录未达标）
| 任务 | 工单 / TraceId | 模型 | 状态 | 工具调用 | 报告置信度 | 运行时引用 |
|---|---|---|---|---|---|---|
| #56 | #20 / `tr-p14-live-002` | `glm-4-flash` | `CONCLUDED` | `search_code_content` ×2、`get_source` ×2 | `MEDIUM` | 0 |
| #57 | #21 / `tr-p14-live-003` | `glm-4-flash` | `CONCLUDED` | `search_code_content` ×2、`get_source` ×2 | `MEDIUM` | 0 |

原始结果：`p14-task-56.json` / `p14-task-57.json`、`p14-task-56-steps.json` / `p14-task-57-steps.json`、`p14-task-56-runtime.json` / `p14-task-57-runtime.json`。两次正式调查均未触发运行时工具，未形成 LLM 报告中的「代码 + 运行时」双证据。根因经双轴评审定位为 `InvestigationWorker` 在绑定 `RuntimeReadTracker` **之前**计算 `runtimeEnabled = toolbox.runtimeReads() != null`，生产恒为 `false`，系统提示词未注入运行时工具说明与 `runtimeEvidence` schema；评审后已修复为 `toolbox.runtimeToolsEnabled()` 并在绑定 tracker 后构造消息，同时消除 `userPrompt` 与运行时优先规则的顺序冲突，并新增回归测试。**首轮交付时因正式调查硬上限 2 次已用尽未复测；交付审过后按用户批准破例追加 1 次复测（任务 #58，见 2.5）：运行时工具已触发，但最终报告未引用运行时证据，双证据仍未形成。**

### 2.4 明示来源 manual 确定性引用校验（非 LLM）
`target/scratch/P14CitationCheck.java`（明示来源：手工确定性校验程序，绝不冒充模型产出）直接查询真实运行时库 `tr-p14-live-003`，由 `RuntimeReadTracker` 记录工具实际返回的 `logId`/记录 `id`，再调用真实 `InvestigationReportValidator`：

```text
VALID=true ERROR=null
CONFIDENCE=MEDIUM ADJUSTED=true
WARNINGS=[运行时证据：有效 2 条，拒绝 2 条, 仅有运行时证据、无有效可执行代码证据，置信度上限为 MEDIUM（HIGH 仍需代码证据）]
VALID_LOG_ID=log-tr-p14-live-003-19-duplicate_credit_detected VALID_RECORD_ID=21 RECORD_KEY=NOTIFY:N-P14-1003:4
CITATION LOG | log-tr-p14-live-003-19-duplicate_credit_detected | ACCEPTED | null
CITATION BUSINESS_RECORD | 21 | ACCEPTED | null
CITATION LOG | log-fabricated-999999 | REJECTED | 未实际查询：该 logId 不在本任务工具实际返回结果中；运行时日志在证据库中不存在
CITATION BUSINESS_RECORD | 999999 | REJECTED | 未实际查询：该业务记录 id 不在本任务工具实际返回结果中；运行时业务记录在证据库中不存在
```

原始日志：`target/scratch/p14-citation-check.log`。该校验在 `runtime_evidence_citation` 表写入 4 条留痕（两次运行共 8 行，来自同一 manual 校验程序），工单 #21 / 调查 #57 的运行时证据分区因此可见有效 4、被拒 4、日志 2、业务记录 2；**这些引用来自 manual 校验，不是 LLM 报告**。

### 2.5 破例追加正式调查 #58（修复后代码，如实记录）

用户审过 Phase 14 交付后批准破例追加 1 次正式调查，用于验证双轴评审修复（`runtimeToolsEnabled()` + 先绑定 `RuntimeReadTracker`）后模型是否会调用运行时工具并形成双证据。实机重新以新 `notifyId=N-P14-1005` / `tr-p14-live-005` 复现重复入账：夹具余额 200（expected 100 / actual 200）、日志 11 条、业务记录 6 条，事件 #38 `TICKET_CREATED` → 自动工单 #22 `BUG-20261228-0003`（`OPEN`）。随后对 #22 发起唯一一次 `glm-4-flash` 正式调查（任务 #58，未调用 `glm-4-plus`）。

| 项 | 原始结果 |
|---|---|
| 任务 #58 终态 | `CONCLUDED`，`glm-4-flash`，23 步 / 8 轮思考 / 6 次工具调用 / 45475ms |
| `query_logs_by_trace` | **已触发**（seq 2，`{"traceId":"tr-p14-live-005","limit":50}`）→ `OK`，返回 11 条日志（含 `duplicate_credit_detected`） |
| `query_business_record` ×3 | **已触发**：seq 5 传了不支持参数 `limit` → `INVALID_PARAMETER`；seq 8（`NOTIFY_RECORD`）、seq 11（`LEDGER_ENTRY`）把 eventId `mall-pay-dup-N-P14-1005` 当作 `recordKey` → `OK` 但 `items: []`（该 TraceId 实际 recordKey 为 `NOTIFY:N-P14-1005:1/2`、`LEDGER:1001/1002`） |
| 最终报告 | `confidence=HIGH`，代码证据 2 条（`PayCallbackService.java:106-109`、`110-110`）；**顶层 JSON 未包含 `runtimeEvidence` 字段** |
| 引用校验 | `/api/investigations/58/runtime-evidence`：`accepted=0`、`rejected=0`；`/api/tickets/22/runtime-evidence`：`traceId=tr-p14-live-005`、`logs=11`、`records=0`、`accepted=0`、`rejected=0` |

结论：**运行时工具已成功触发（修复生效），但 LLM 报告未引用运行时证据，引用校验 0 条，代码 + 运行时双证据仍未形成**。可观察到的两个直接原因：① 系统提示词「最终输出」JSON 示例未列出 `runtimeEvidence` 字段（只在正文段落描述），模型最终输出漏掉该字段；② `query_business_record` 强制要求精确 `recordKey`，模型误用 eventId 导致返回空结果，没有拿到可引用的记录 id。按用户要求不再追加调查次数，也不修改提示词/工具后重新调 LLM。原始记录：`target/scratch/p14-live-flow-005.json`、`p14-task-58.json`、`p14-task-58-steps.json`、`p14-task-58-runtime.json`、`p14-task-58-summary.json`、`backend-p14-retest.log`、`fixture-p14-retest.log`。

### 2.6 修复切片与复测 #59（双证据收尾）

针对 2.5 的两个直接原因实施修复切片（用户批准）：
1. `InvestigationPrompts` 系统提示词「最终输出」JSON 示例仅在 `runtimeEnabled=true` 时补入 `runtimeEvidence` 字段及示例项（`kind/sourceId/traceId/recordKey/note`），与正文约束一致；同时明确 `runtimeEvidence` 为可选字段（无引用时可省略或空数组），非运行时模式提示词仍完全不出现 `runtimeEvidence`/运行时工具。
2. `query_business_record` 放宽：`recordKey`、`recordType` 改可选，`traceId` 与 `recordKey` 至少提供一个；只传 `traceId` 返回该链路全部业务记录及真实 `id/recordKey`；`limit` 可选 1–100（默认 50）；未知键仍拒绝、`recordType` 白名单与 `recordKey` 长度校验保留。`InvestigationToolbox` 的 schema/parse 与 `RuntimeEvidenceService.toolQueryBusinessRecord` 同步；工单运行时提示文案改为直接传同一 `traceId`（避免重复拼接 `traceId` 导致 300 字截断）。
3. 新增 `RuntimeEvidenceFixSliceTest` 3 条回归测试（提示词最终输出示例与开关、工具放行/拒绝与 schema 描述、服务仅 traceId 查询返回真实键及参数校验），旧 531 + Phase 14 既有测试零删改。

实机复测（本轮上限 1 次）：新 `notifyId=N-P14-1006` / `tr-p14-live-006` 重复入账，夹具余额 200（expected 100 / actual 200）、日志 11 条、业务记录 6 条；事件 #39 `TICKET_CREATED` → 自动工单 #23 `BUG-20261228-0004`（`OPEN`）；对 #23 发起 1 次 `glm-4-flash` 正式调查（任务 #59，未调用 `glm-4-plus`）。

| 项 | 原始结果 |
|---|---|
| 任务 #59 终态 | `CONCLUDED`，`glm-4-flash`，14 步 / 5 轮思考 / 4 次工具调用 / 27968ms，`confidence=HIGH`，代码证据 1 条（`PayCallbackService.java:106-110`） |
| `query_logs_by_trace` | **已触发**（seq 2：`{"traceId":"tr-p14-live-006","limit":50}`）→ `OK`，返回 11 条日志 |
| `query_business_record` | **已触发**（seq 5：`{"traceId":"tr-p14-live-006"}`，仅传 traceId）→ `OK`，返回该链路 **6 条**业务记录及真实 `recordKey`（如 `LEDGER:1002` id=47、`NOTIFY:N-P14-1006:2` id=45、`LEDGER:1001` id=43 等） |
| 代码工具 | `search_code_content`（`duplicate_credit_detected`）→ `get_source`（`PayCallbackService.java:100-110`） |
| 最终报告 `runtimeEvidence` | **已包含** 1 条 `LOG` 引用：`log-tr-p14-live-006-8-duplicate_credit_detected`（`tr-p14-live-006`）；未引用 `BUSINESS_RECORD`（0 条） |
| 引用校验 | `/api/investigations/59/runtime-evidence`：`accepted=1`（LOG）、`rejected=0`、`logs=1`、`records=0`；`/api/tickets/23/runtime-evidence`：`traceId=tr-p14-live-006`、`accepted=1`、`rejected=0`、`logs=1`、`records=0` |

结论：**代码 + 运行时（日志）双证据已在 LLM 正式报告中形成**（1 条有效代码证据 + 1 条 `ACCEPTED` 运行时日志引用，0 条被拒）；`query_business_record` 仅传 `traceId` 已能返回全部 6 条业务记录及真实 `recordKey`，但模型本次未把 `NOTIFY_RECORD`/`LEDGER_ENTRY` 写入 `runtimeEvidence`，因此业务记录引用为 0，尚未达到「日志 + 业务记录」全类型引用。说明：评审后对提示词「所有字段必填」约束做了措辞豁免（`runtimeEvidence` 可选）与工单提示文案截断修复，这两处文字调整在 #59 之后完成，因本轮上限 1 次未再调 LLM 复测。原始记录：`target/scratch/p14-live-flow-006.json`、`p14-task-59.json`、`p14-task-59-steps.json`、`p14-task-59-runtime.json`、`p14-ticket23-runtime.json`、`backend-p14-fixslice.log`、`fixture-p14-fixslice.log`。

## 3. 负向路径与脱敏证据

原始结果：`target/scratch/p14-negative.mjs`、`p14-negative.json`。

| 场景 | 结果 |
|---|---|
| 未配置 token（fail-closed） | `503 INGEST_NOT_CONFIGURED`（首轮实机） |
| 配置 token 后无 token / 错 token（日志与业务记录） | `401 EVENT_AUTH_FAILED` |
| 非白名单 `recordType` | `400 RUNTIME_QUERY_NOT_ALLOWED` |
| 任意 `orderId`（含 `..`） | `400 RUNTIME_QUERY_NOT_ALLOWED` |
| 查询 `limit=999` | `400 RUNTIME_EVIDENCE_INVALID`（1–200） |
| 非法 `level=ALL` | `400 RUNTIME_QUERY_NOT_ALLOWED` |
| 伪造 `logId` / 不存在业务记录 `id` 引用 | `REJECTED`，拒绝原因落 `runtime_evidence_citation` |
| 脱敏日志 | `apiKey=sk***yz password=Su***65`，`redactionApplied=true` |
| 脱敏嵌套业务记录 | `"password":"Su***65"`、`"apiKey":"sk***yz"`，`redactionApplied=true` |

## 4. 测试与构建原始输出

- 后端全量（评审修复后重跑，`MAVEN_OPTS=-Xmx512m ./mvnw -o -DargLine=-Xmx512m test`，未跑 clean）：首轮 `Tests run: 553, Failures: 0, Errors: 0, Skipped: 0`（日志 `target/scratch/mvn-test-p14-final.log`）；修复切片新增 `RuntimeEvidenceFixSliceTest` 3 条后重跑 **`Tests run: 556, Failures: 0, Errors: 0, Skipped: 0`**，`BUILD SUCCESS`（日志 `target/scratch/mvn-test-p14-fixslice.log`）；旧 531 用例零删改，Phase 14 累计新增 20 + 2 + 3 条测试。
- 后端打包（`./mvnw -o -DskipTests package`）：`BUILD SUCCESS`，`Total time: 8.664 s`，日志 `target/scratch/mvn-package-p14-final.log`。
- 夹具故障版本（`./mvnw -o -f target/scratch/phase6-payment-demo/pom.xml test`）：`Tests run: 30, Failures: 1, Errors: 0, Skipped: 1`，唯一失败为既有故障断言 `PayCallbackServiceTest.duplicateNotifyCreditsOnlyOnce`（expected 100 but was 200）；日志 `target/scratch/p14-fixture-test.log`。
- 前端构建（`npm run build`）：`✓ 1689 modules transformed`、`✓ built in 16.51s`；日志 `target/scratch/ui-build-p14.log`。

## 5. 截图清单（76–82，逐张核对）

| # | 文件 | 核对说明 |
|---|---|---|
| 76 | `docs/screenshots/76-ticket20-runtime-logs.png` | 工单 #20 运行时证据分区：有效引用 0 / 被拒 0 / 日志 11 / 业务记录 0，11 条日志时间线含 `duplicate_credit_detected`、`reconciliation_mismatch`；如实反映 LLM 未引用运行时证据 |
| 77 | `docs/screenshots/77-event-auto-ticket-trace.png` | 事件 #36 详情：`TICKET_CREATED`、`tr-p14-live-002`、关联工单 #20、零 LLM 判定提示、脱敏业务上下文 |
| 78 | `docs/screenshots/78-investigation56-code-evidence.png` | 调查 #56 诊断报告：代码证据 `PayCallbackService.java:106-109`、`MEDIUM`、步骤时间线；下方运行时证据分区为空态（如实说明仅有代码证据） |
| 79 | `docs/screenshots/79-ticket21-runtime-evidence.png` | 工单 #21 运行时证据分区：有效 4 / 被拒 4 / 日志 2 / 业务记录 2，展示 `NOTIFY_RECORD NOTIFY:N-P14-1003:4` 卡片与 `duplicate_credit_detected` 日志（引用来自 manual 校验） |
| 80 | `docs/screenshots/80-investigation57-fabricated-rejected.png` | 调查 #57 运行时证据分区：被拒引用红框展示 `log-fabricated-999999` 与 `999999` 的拒绝原因（manual 确定性校验留痕） |
| 81 | `docs/screenshots/81-runtime-evidence-redaction.png` | `GET /api/runtime/logs?traceId=tr-p14-redaction` 原始脱敏结果：`apiKey=sk***yz password=Su***65`、`redactionApplied=true` |
| 82 | `docs/screenshots/82-runtime-evidence-backend-unreachable.png` | 停止后端后工单 #21 页面顶部 `SERVER_UNAVAILABLE` 错误 Alert + 重试按钮，不渲染空表格/空态占位 |

## 6. code-review 双轴结论与修复

- **Standards 轴**：初评发现 4 项硬违规，已全部修复：① `InvestigationWorker` 提示开关时序恒 false → 改为 `runtimeToolsEnabled()` 且早绑定 tracker；② README 阶段状态滞后 → 同步为「已实现（含未达标说明）」；③ `/api/accounts/ledger` 未按 orderId 过滤 → 加 query 参数并在入库前按 `orderId` 剔除他单流水；④ `rp-skeleton-line` 类名不存在与硬编码间距 → 改为 `rp-skeleton-bar` 并对齐 `--rp-space-*`。判断性建议（重复工具名列表、类职责较大等）记录为后续重构项，不阻断本期。
- **Spec 轴**：只读红线、参数化 `#{}`、工具护栏、知识隔离与 HIGH 置信度须代码证据规则核对通过；指出 LLM 双证据未达标、出账流水过滤与提示开关时序问题，均已如实记录并修复代码/文档；修复后按用户批准破例追加的正式调查 #58 已验证运行时工具可被触发，但最终报告仍未形成代码 + 运行时双证据，明确列为未达标。
- **修复切片复审（2026-12-28）**：Standards 轴发现 2 项需修——提示词「所有字段必填」与可选 `runtimeEvidence` 矛盾、工单 `runtimeHint` 重复拼接 `traceId` 可能被 300 字上限截断；已分别改为条件豁免说明与精简文案（不再重复 `traceId`）。Spec 轴核对修复项 1–4 通过，指出文档尚未同步 #59 结论与测试数（已同步为本节与 2.6/556）、`TicketWorkflowService.runtimeHint` 未按 `runtimeEnabled` 门控（生产环境 `RuntimeEvidenceService` 恒注册、工具恒启用，仅单测 code-only toolbox 场景无此路径，记录为已知边界不阻断）；其余只读红线、旧测试零删改、知识隔离、record 组件不变均核对通过。

## 7. git 状态与夹具提交

- RepoPilot 无 git 写操作，`HEAD d6b62b9` 未变；工作树改动含 12 个已跟踪文件修改 + 新增后端/前端/测试文件，具体见交付时 `git status --porcelain` 与 `git diff --stat`。
- 夹具独立仓库新增 1 commit `53b02b5 feat: report runtime logs and business records to RepoPilot`（父 `85eab4e`，不 amend，故障保留）。

## 8. 未达标 / 未实测清单

1. **正式 `glm-4-flash` 调查双证据状态**：任务 #56/#57 未调用运行时工具；#58 已触发两个工具但最终报告未含 `runtimeEvidence`（0 条）；修复切片后的 #59 已形成「代码证据 + 运行时日志」双证据（`accepted=1/rejected=0`），`query_business_record` 仅传 `traceId` 成功返回 6 条业务记录及真实 `recordKey`，但模型未引用 `BUSINESS_RECORD`（0 条），尚未达到「日志 + 业务记录」全类型引用；评审后两处文字调整（可选字段豁免、提示文案精简）未再调 LLM 复测（本轮上限 1 次已用）。
2. 多服务高并发上报吞吐与 7 天过期清理实机触发（仅有界清理代码与单元覆盖，未等 7 天实机触发）。
3. 非本机真实生产 TraceId 贯通与多实例并发查询超时/熔断。
4. 1024 / 768 中间断点 UI 实测与读屏器无障碍实测。
5. 自动工单 G2/G3 与知识沉淀（本期不做，状态机不变）。
