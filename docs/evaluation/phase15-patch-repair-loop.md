# 第 15 期：补丁自动修复闭环（Patch Repair Loop）验收文档

> 基线：`HEAD 43b3ed4`（Phase 15 实现已提交）；code-review 双轴修复、验收文档与 README 更新留在工作树未提交（未做任何 git 写操作）。
> 实机演示日期：2026-12-29。模型：仅 `glm-4-flash`（未调用 `glm-4-plus`）。
> 结论先行：**闭环代码、前端、测试与负向路径已实机验证；主链路工单 #23 首版补丁编译失败，自动修复 3 轮均 `COMPILE_FAILED`，最终 `EXHAUSTED`（模型修复成功率 0/3 轮），未取得 `PASSED` 或 `TEST_FAILED` 实机证据，不伪造。评审修复（脱敏 fail-closed、`VALIDATING` 状态写入、`maxRounds` 400 拒绝、跨实例唯一键幂等、符号校验收紧、普通首版不注入运行时证据）由单测与构建验证，未重新实机演示。**

## 1. 范围与边界

- 目标：补丁生成 → Docker 沙箱验证 → 结构化失败反馈 → 有限轮次（最多 3 轮）自动修复的闭环；**不是**把补丁回写业务仓库，不自动推进 G2/G3。
- 仅新增两张表 `patch_repair_loop` / `patch_repair_round`（`CREATE TABLE IF NOT EXISTS`，未 ALTER 旧表）。
- 新增 API：`POST /api/tickets/{id}/patch-repair`（202，异步启动，幂等）、`GET /api/tickets/{id}/patch-repair`（轨迹视图）。
- 新增错误码：`PATCH_REPAIR_NOT_ALLOWED(409)`。
- 循环自身只写两张新表 `patch_repair_loop` / `patch_repair_round`（每轮的新补丁、沙箱验证、测试质量行经既有 `PatchGenerationService` / `PatchValidationService` / `TestQualityService` 写入既有表）；不修改工单状态与 `lock_version`、不写 `ticket_audit`、不调用 G2/G3；最终 PASSED 后仍由人工走 G2。
- 沙箱红线不变：Docker/镜像/preflight 不可用直接停止，0 次 LLM 调用，绝不在宿主机执行目标代码。
- 旧 556 测试零删改；本期新增 61 条测试（原 50 + code-review 修复新增 11），全量 **617/617** 通过（评审修复前 606/606）。

## 2. 表设计（只新增）

### 2.1 `patch_repair_loop`

一次自动修复循环。字段：`id`、`ticket_id`、`investigation_task_id`、`initial_patch_suggestion_id`、`initial_patch_version`、`initial_validation_id`（生成阶段失败触发时可为 NULL）、`status`（`PENDING / RUNNING / PASSED / EXHAUSTED / FAILED`）、`max_rounds`、`rounds_used`、`final_patch_suggestion_id`、`final_patch_version`、`final_validation_id`、`error_code`、`error_message`、`created_at`、`started_at`、`finished_at`。

约束：`UNIQUE (ticket_id, investigation_task_id, initial_patch_suggestion_id)` 保证同一初始补丁只启动一次、重复 POST 幂等不重复消耗额度；`KEY (ticket_id, id)`、`KEY (investigation_task_id, id)`、`KEY (status)`；仅 `ticket_id` 外键 `REFERENCES bug_ticket(id) ON DELETE CASCADE`。

### 2.2 `patch_repair_round`

每轮留痕。字段：`id`、`loop_id`、`ticket_id`、`investigation_task_id`、`round_no`、`status`（`PENDING / GENERATING / VALIDATING / PASSED / FAILED`）、`failure_stage`（`GENERATION / VALIDATION / PREFLIGHT / INFRA`）、`source_patch_suggestion_id`、`source_patch_version`、`source_validation_id`、`feedback_summary`、`feedback_json`、`generated_patch_suggestion_id`、`generated_patch_version`、`patch_model_name`、`validation_id`、`validation_status`、`validation_error_code`、`validation_error_message`、`test_quality_summary_id`、`llm_call_count`、`error_code`、`error_message`、`created_at`、`started_at`、`finished_at`。

约束：`UNIQUE (loop_id, round_no)`、`KEY (ticket_id, id)`、`KEY (loop_id, round_no)`；仅 `loop_id` 外键 `REFERENCES patch_repair_loop(id) ON DELETE CASCADE`。

## 3. 编排状态机与轮次上限

- 轮次上限：`AppProperties.Patch.maxAutoRepairRounds` 代码默认 **3**（校验 0–3，未改 `application.properties`）；首版补丁之外最多 3 轮（版本最多 v1–v4）。
- 启动条件（`PatchRepairService.evaluateTrigger`）：
  1. 工单 `FIXING`；
  2. 最新关联调查任务 `CONCLUDED`；
  3. 最新补丁存在且 `model_name` 非空、非 `manual-*`、非 `glm-4-plus`；
  4. 最新补丁 `READY` 且最新验证终态为 `COMPILE_FAILED` 或 `TEST_FAILED`；或最新补丁 `FAILED` 且 `error_code` 为 `NO_VALID_EDITS` 或 `PATCH_INVALID`。
- 不可修复/环境失败直接停止、不进入下一轮、不耗 LLM：`APPLY_FAILED`、`TIMEOUT`、`DEPENDENCY_UNAVAILABLE`、`SANDBOX_UNAVAILABLE/SANDBOX_ERROR`、`LLM_NOT_CONFIGURED`、`LLM_ERROR`、`PATCH_FAILED`、预算超限。
- 每轮流程：`PENDING → GENERATING`（同步生成新版本，最多 2 次 `chat()`）→ 生成成功进入 `VALIDATING`（同步走既有 Docker 沙箱管线）→ `PASSED` 则循环 `PASSED`；可重试失败且未达上限进入下一轮；达上限 `EXHAUSTED`。
- 启动前与每轮生成前均执行 `sandboxRunner.preflight`；失败则循环 `FAILED / SANDBOX_UNAVAILABLE`，本轮 0 次 LLM 调用、不建轮次、不在宿主机执行。
- 预算护栏：每轮最多 2 次 `chat()`、循环总预算 `maxRounds × 2`；超过立即 `LLM_BUDGET_EXCEEDED` 停止。
- 重启恢复：`StartupRecovery` 将 `PENDING/RUNNING` 循环与 `PENDING/GENERATING/VALIDATING` 轮次标记 `FAILED / REPAIR_INTERRUPTED`，保留已完成轮次（旧 12 参构造器兼容，可选 setter 注入新 Mapper）。
- 幂等：同一初始补丁已有循环（含终态）时返回已有轨迹，不新建循环、不调用 LLM；跨实例并发 POST 命中唯一键（`DuplicateKeyException`）时回查已有循环并幂等返回，不返回 500；`EXHAUSTED` 后再次启动返回 `409 PATCH_REPAIR_NOT_ALLOWED`。

## 4. 失败反馈结构

`PatchRepairFeedback`（落 `feedback_json` 并返回前端）：
- `round`、`sourcePatchVersion`、`sourceValidationId`、`sandboxStatus`、`errorCode`、`errorMessage`；
- `compileErrors[]`（`file/line/message`，从 `patch_validation.log_text` 提取、去重、≤10 条）；
- `failedTests[]`（优先 `test_case_result` 的 FAILED/ERROR，≤10 条，摘要不可用回退日志解析）；
- `baselineCompare`（基线验证、对比状态、新增/修复/持续失败数；无测试质量摘要或报告不可用时返回 `compareStatus=NOT_COMPARED` 对象，`baselineValidationId` 与计数为 `null`，`compareNote` 说明原因，不伪造计数）；
- `editRejections[]`（生成阶段被 `PatchEditValidator`/`PatchSymbolValidator` 拒绝的原因）；
- `logExcerpt`（有界日志摘录）。

所有文本经 `SecretScanner` 脱敏与长度截断，作为「不可信数据」注入下一轮提示词；脱敏异常时 fail-closed（返回固定占位符 `[脱敏失败，内容已丢弃]`，绝不落库/注入原文）；轮次与循环的 `error_message` 落库前同样经脱敏与截断。仅 `ACCEPTED` 运行时证据注入自动修复轮次，普通首版生成不注入，知识库不注入。

## 5. 补丁生成增强与方法存在性校验

- `PatchPromptBuilder` 新增重载（旧 3 参保留）：输入根因/证据/修复方向、仅 `ACCEPTED` 运行时证据（仅 `repairContext != null` 的自动修复轮次注入，普通首版生成路径保持原提示不变）、失败反馈、上一轮 diff；约束只改证据涉及 Java 文件、每版 diff 独立应用到原始快照、禁止调用不存在的方法。
- 小文件整文件上下文：证据文件行数 ≤ `maxFileContextLines(200)` 且字符 ≤ `maxFileContextChars(12000)` 时提供整文件，否则沿用证据区间 ± radius；仍受 `maxInputChars(32000)` 总预算约束。
- `PatchSymbolValidator` 只检查编辑**新增**调用（按出现次数做差集，同名方法新增调用也检查；每编辑 ≤30 个）；判定存在任一命中：编辑内新增定义、`code_symbol` 同名 `METHOD/CONSTRUCTOR`、JRE 反射可解析（按调用名+接收者文本+参数个数匹配到候选调用并成功解析；仅无接收者调用保留按名回退）、基线 `call_edge` 已存在同名 `callee_name`；`java.lang` 类型兜底使用 `Class.forName(name, false, ...)` 且限制名称格式（不触发静态初始化）；否则拒绝该编辑。保留旧 6 参 `PatchEditValidator.validate` 兼容旧单测，新增带 `indexJobId + PatchSymbolValidator` 重载。
- 每轮生成成功进入验证前调用 `PatchRepairRoundMapper.markGenerated` 写入 `VALIDATING` 与生成补丁/模型/`llm_call_count`，再执行沙箱验证并 `markFinished`。

## 6. API

| 方法 | 路径 | 行为 |
|---|---|---|
| `POST` | `/api/tickets/{id}/patch-repair` | 启动自动修复循环，`202` 返回轨迹视图；同初始补丁已有循环幂等返回；工单不存在 `404 TICKET_NOT_FOUND`；非 `FIXING`/manual/已 PASSED/运行中/不可修复/已 `EXHAUSTED` → `409 PATCH_REPAIR_NOT_ALLOWED` |
| `GET` | `/api/tickets/{id}/patch-repair` | `200` 返回 `PatchRepairTrajectoryView`：工单状态、最新任务/补丁/验证、`canStart`、`startBlockReason`、`maxRounds`、`loop`、`rounds` 时间线（含反馈、diff、验证结论、测试质量、来源模型、LLM 调用次数）；无循环返回空轨迹 |

客户端不得传 `maxRounds`：query 参数 `maxRounds` 或非空请求体 → `400 INVALID_PARAMETER`（轮次上限只由服务端 `repopilot.patch.max-auto-repair-rounds` 决定）；不修改既有 `PatchCandidateView` / `TicketPatchReviewView` record 组件。

## 7. 前端

- 新增 `frontend/src/components/PatchRepairPanel.vue`，挂载在工单详情「补丁审核与交付」之后：轮次时间线、每轮失败反馈（可展开编译错误/失败用例/基线对比/被拦截编辑/日志摘录）、diff、验证结论、测试质量、来源标签（`manual-*` 显示人工构造，模型显示 `模型生成 · glm-4-flash`）、运行中 2 秒轮询、空态/错误态（`el-alert` + 重试）、骨架屏，沿用 `design-system/repopilot` 令牌。
- 新增 `frontend/src/api/patchRepair.ts`、`frontend/src/utils/patchRepair.ts`、`types.ts` 类型；不新增依赖，现有 G2/G3 按钮逻辑不改。

## 8. LLM 调用上限与实际计数

预算按 `chat()` 调用计数（`InvestigationLlmClient` 默认 `max-retries=0`，本期不新增重试；若提供方返回 429/5xx 按现有客户端策略处理，本次实机未触发重试日志）。仅 `glm-4-flash`。

| 阶段 | 上限 | 实际 |
|---|---|---|
| 调查 | 复用任务 #59，0 次 | **0 次** |
| 首版补丁 v1 | ≤2 次 `chat()` | **1 次**（一次解析成功 READY，未触发 JSON 格式 repair；该计数未单独落库，按代码路径确认） |
| 自动修复循环 | ≤3 轮 × 2 次 = 6 次 | **3 次**（每轮 `patch_repair_round.llm_call_count=1`，共 3 轮） |
| 主链路合计 | ≤8 次 | **4 次** |
| 沙箱不可用负向验证（工单 #3） | — | **0 次**（preflight 失败在生成前停止） |
| 合计（本轮全部实机） | — | **4 次** |

> 未触发“首版直接 PASSED 后用既有工单 #3 补跑循环”的分支（主链路首版 `COMPILE_FAILED` 并已进入自动修复循环），因此未消耗额外 ≤6 次额度；工单 #3 用于沙箱不可用负向验证（0 次 LLM）。

## 9. 实机演示：工单 #23 / 调查任务 #59 主链路

### 9.1 预检（只读）

- Docker：Server `29.7.2`；镜像 `repopilot-sandbox-maven:17` 存在（`sha256:1ef893e6...`）。
- `patch_repair_loop` / `patch_repair_round` 两表已创建，初始 0 条记录。
- 工单 #23 `BUG-20261228-0004`：`WAITING_REVIEW`，`snapshot_id=16`，`commit=53b02b55...`，`lock_version=2`。
- 调查任务 #59：`snapshot_id=16`，`index_job_id=18`，`CONCLUDED`，`glm-4-flash`，14 步 / 5 轮。
- 快照 #16 工作区 `snapshots/fc88030e-...` 干净停在 `53b02b5`；索引 job #18 `SUCCESS`；任务 #59 初始无补丁。
- 夹具 `target/scratch/phase6-payment-demo` 干净停在 `53b02b5`（本期无新 commit）。

### 9.2 G1 与首版补丁

- `POST /api/tickets/23/confirm-root-cause`（reviewer `phase15-live`）→ `FIXING`，`lock_version=3`，审计新增 `CONFIRM_ROOT_CAUSE WAITING_REVIEW→FIXING`。
- `POST /api/investigations/59/patch` → 补丁 #17 v1 `READY`，`glm-4-flash`，10495ms，3 条编辑全部 ACCEPTED（文件 `src/main/java/com/mall/pay/service/PayCallbackService.java`）。编辑内容把 `accountService.credit(...)`、`repository.appendNotifyRecord(...)`、`reportDuplicateCreditIfPresent(...)` 改成 `if (!...) { return "ERROR"; }`，但三者均为 `void`/`NotifyRecord` 返回值，语义错误。
- `POST /api/investigations/59/patch/validate?version=1` → 验证 #23 `COMPILE_FAILED`（exit 12，18173ms）：
  - `PayCallbackService.java:[70,35] 'void' type not allowed here`
  - `PayCallbackService.java:[76,17] bad operand type com.mall.pay.model.NotifyRecord for unary operator '!'`
  - `PayCallbackService.java:[77,48] 'void' type not allowed here`

### 9.3 自动修复循环（loop #1）

`POST /api/tickets/23/patch-repair` → loop #1 `RUNNING`（maxRounds=3）。运行中重复 POST 返回同一 loop #1（幂等，未新建循环/未追加 LLM）。

| 轮次 | 源补丁 → 生成补丁 | 模型 | LLM 调用 | 沙箱验证 | 结果 | 失败反馈摘要 |
|---|---|---|---|---|---|---|
| 第 1 轮 | v1 → v2（#18，10419ms） | glm-4-flash | 1 次 `chat()` | #24 `COMPILE_FAILED`（exit 12） | FAILED | v1 COMPILE_FAILED：编译错误 3 条（`PayCallbackService.java:70 'void' type not allowed here` 等） |
| 第 2 轮 | v2 → v3（#19，3327ms） | glm-4-flash | 1 次 `chat()` | #25 `COMPILE_FAILED`（exit 12） | FAILED | v2 COMPILE_FAILED：编译错误 2 条（line 70 `'void' type not allowed here`）；编辑被拦截：#2 `originalSnippet` 在文件原文中未找到（必须逐字符精确匹配，含缩进） |
| 第 3 轮 | v3 → v4（#20，3383ms） | glm-4-flash | 1 次 `chat()` | #26 `COMPILE_FAILED`（exit 12） | FAILED | v3 COMPILE_FAILED：编译错误 1 条（line 70 `'void' type not allowed here`） |

- 循环最终：`EXHAUSTED`，`roundsUsed=3`，`final_patch_version=4`，`final_validation_id=26`，`error_code=REPAIR_ROUNDS_EXHAUSTED`，`error_message=已达最大自动修复轮次 3，最终验证状态：COMPILE_FAILED（mvn -o compile 失败（退出码 12））`，耗时约 93s（21:04:41 → 21:06:14）。
- 每轮测试质量：`reportStatus=NOT_AVAILABLE`、`reasonCode=NOT_EXECUTED`、`testVerdict=NOT_AVAILABLE`、计数全 `NULL`、`compareStatus=NOT_COMPARED`（编译未通过，未执行到测试；未伪造测试结果）。因此 `duplicateNotifyCreditsOnlyOnce` 等业务测试本次未执行，**未取得 PASSED 或 TEST_FAILED 实机证据**。
- 模型修复行为：3 轮均重复在 `void` 方法前加 `!`，未根据编译错误修正；第 2 轮还有 1 条编辑因 `originalSnippet` 不匹配被确定性校验拦截。**模型修复成功率 0/3 轮（0/1 案例），如实记录，不美化。**
- 门禁与状态核对：工单 #23 仍 `FIXING / lock_version=3`；审计仍为 4 行（无循环新增审计）；G2 总览 `canApprove=false`、`approvalBlockReason=沙箱验证未通过（当前状态：COMPILE_FAILED），不得批准/返工（无豁免）；可驳回`、`canReject=true`；未自动批准/交付。

## 10. 负向路径实机结果

| 负向项 | 实机操作 | 结果 |
|---|---|---|
| 超限停止 | 主链路 loop #1 连续 3 轮失败 | `EXHAUSTED`，`roundsUsed=3`，只生成 v1–v4，无第 4 轮、无额外 LLM；再次 POST 返回 `409 PATCH_REPAIR_NOT_ALLOWED`（已 `EXHAUSTED` 不会自动重试；界面按钮禁用） |
| 沙箱不可用不降级 / 0 LLM | 以进程环境 `REPOPILOT_SANDBOX_IMAGE=repopilot-sandbox-maven:missing-p15` 重启后端（Docker daemon 仍运行，未改配置文件），对工单 #3（`FIXING`、v5 `READY`、验证 #18 `COMPILE_FAILED`、`glm-4-flash`）POST `/api/tickets/3/patch-repair` | loop #2 `FAILED / SANDBOX_UNAVAILABLE`，`roundsUsed=0`，`rounds=0`，错误信息「沙箱不可用，已拒绝执行（0 次 LLM 调用，不会在宿主机执行）：沙箱镜像不可用：repopilot-sandbox-maven:missing-p15（请先构建或拉取）」；任务 #50 补丁仍 5 条（maxId=12）、验证仍 5 条，无新补丁/验证；工单 #3 仍 `FIXING / lock_version=3` |
| manual 补丁拒绝 | 对工单 #8（最新补丁 `manual-pay-idempotency-fix`、验证 `PASSED`、`FIXING`）POST `/api/tickets/8/patch-repair` | `409 PATCH_REPAIR_NOT_ALLOWED`，消息「manual-* 人工补丁拒绝进入自动修复，保持人工来源明示」；未创建循环 |
| 重复启动幂等 | loop #1 `RUNNING` 时再次 POST `/api/tickets/23/patch-repair` | 返回同一 loop #1（`rounds=1`，无新循环、无额外 LLM） |
| 幻觉方法被拦 | 单测 `PatchSymbolValidatorTest` / `PatchEditValidatorPhase15Test` 覆盖（`isCreditProcessed` 等索引/JRE/基线均不存在的方法被拒绝；旧 6 参不触发校验兼容） | 单测通过；实机主链路模型未生成“不存在的方法”调用，而是 `void` 误用，由沙箱编译拦截并进入下一轮反馈 |
| 重启中断恢复 | 单测 `PatchRepairRecoveryTest` 覆盖 `PENDING/RUNNING` 循环与 `PENDING/GENERATING/VALIDATING` 轮次标记 `FAILED / REPAIR_INTERRUPTED`，旧 12 参构造器兼容 | 单测通过 |
| 门禁不变 | 循环后查询 G2 总览 | `canApprove=false`、无豁免、可驳回；未自动推进 G2/G3；循环未改工单状态/锁版本/审计 |

> 说明：沙箱不可用实机验证采用「进程级覆盖镜像为不存在镜像」制造真实 preflight 失败（避免停止 Docker Desktop 影响同机其它容器）；Docker daemon 不可用分支（`docker` 连接失败）由既有单测与 Phase 5 实机记录覆盖，本轮未停 daemon。

## 11. 截图清单（83–88，均为真实结果）

| 编号 | 文件 | 内容 |
|---|---|---|
| 83 | `docs/screenshots/83-ticket23-repair-ready.png` | 工单 #23 `FIXING`，最新补丁 #17 v1 `READY` / 验证 #23 `COMPILE_FAILED`，修复面板空态、启动按钮可用（`canStart=true`） |
| 84 | `docs/screenshots/84-ticket23-repair-running.png` | loop #1 `RUNNING`，第 1 轮生成中，失败反馈摘要与运行说明（2 秒轮询） |
| 85 | `docs/screenshots/85-ticket23-repair-round-feedback.png` | loop #1 `EXHAUSTED`，第 1 轮失败反馈展开：3 条编译错误、基线对比 `NOT_COMPARED`、脱敏日志摘录、diff v2 |
| 86 | `docs/screenshots/86-ticket23-repair-exhausted.png` | loop #1 最终 `EXHAUSTED` 完整三轮时间线：v1→v2→v3→v4 均 `COMPILE_FAILED`，每轮 LLM 1 次 `chat()`；**如实以 EXHAUSTED 替换原计划的 PASSED 截图** |
| 87 | `docs/screenshots/87-ticket3-sandbox-unavailable.png` | 工单 #3 loop #2 `FAILED / SANDBOX_UNAVAILABLE`：0 次 LLM 调用、不宿主机执行、无轮次；启动按钮禁用 |
| 88 | `docs/screenshots/88-ticket23-repair-backend-unreachable.png` | 停后端后点击修复面板「刷新」：面板顶部错误 Alert `加载/启动自动修复失败：无法连接后端服务…` + 重试按钮 |

## 12. 测试与构建（原始结果）

- 后端全量（评审修复前）：`MAVEN_OPTS=-Xmx512m ./mvnw -o -DargLine=-Xmx512m test`（未跑 `mvn clean`，不并行）
  - `Tests run: 606, Failures: 0, Errors: 0, Skipped: 0`
  - `BUILD SUCCESS`
  - 日志：`target/scratch/mvn-test-p15-final.log`
- 后端全量（code-review 双轴修复后重跑）：同命令
  - `Tests run: 617, Failures: 0, Errors: 0, Skipped: 0`
  - `BUILD SUCCESS`（`Total time: 48.533 s`）
  - 新增 11 条：`PatchRepairFeedbackBuilderTest` +3（`NOT_COMPARED` 回退、脱敏异常 fail-closed、沙箱验证错误码/消息来源）、`PatchRepairServiceTest` +3（跨实例唯一键幂等、`markGenerated` 写 `VALIDATING`、异常消息落库前脱敏）、`PatchRepairControllerTest` +2（query/body 传 `maxRounds` → 400）、`PatchSymbolValidatorTest` +2（同名 JRE 调用但接收者不可解析被拒绝、同名替换调用被拒绝）、`PatchGenerationRepairTest` +1（普通首版不注入运行时证据）
  - 日志：`target/scratch/mvn-test-p15-review-fix.log`
- 前端（评审修复前）：`cd frontend && npm run build`
  - `✓ 1694 modules transformed.`
  - `✓ built in 25.76s`
  - 仅有既有 chunk >500kB 提示
  - 日志：`target/scratch/p15-frontend-build-final.log`
- 前端（评审修复后重跑）：同命令
  - `✓ 1694 modules transformed.`
  - `✓ built in 15.99s`
  - 仅有既有 chunk >500kB 提示
  - 日志：`target/scratch/p15-frontend-build-review-fix.log`
- 夹具：未新增 commit，停在 `53b02b5`；本轮未在宿主机执行夹具测试（沙箱内编译均失败于 `PayCallbackService.java:70` 等，未执行到测试阶段）。

## 13. 未实测项（不可宣称通过）

1. **模型修复成功率**：主链路 3 轮均 `COMPILE_FAILED`，最终 `EXHAUSTED`；未实测到模型自动修复 `PASSED` 的案例。
2. **`TEST_FAILED` 修复路径**：主链路均在编译阶段失败，未触发测试失败反馈（失败用例/基线差集）与后续修复；`failedTests` 提取与测试失败轮次由单测覆盖。
3. **真实业务测试判定**：`duplicateNotifyCreditsOnlyOnce` 在本次修复循环中未执行（编译失败 → 测试质量 `NOT_AVAILABLE`），不能宣称已用业务测试证明修复有效。
4. **生成阶段 `NO_VALID_EDITS / PATCH_INVALID` 触发循环**：单测覆盖；实机主链路走的是 `COMPILE_FAILED` 分支。
5. **Docker daemon 停止场景**：本轮用缺失镜像制造 preflight 失败，未实际停止 Docker daemon（避免影响同机其它容器）。
6. **`manual-*` 实机拒绝**：已验证 409；`glm-4-plus` 拒绝分支由单测覆盖。
7. **重启中断恢复**：单测覆盖，未实机杀进程验证。
8. **方法存在性校验对真实模型输出的误拦/漏拦比例**：仅单测；实机模型未生成“不存在的方法”调用（历史 Phase 10 工单 #3 v5 的 `isCreditProcessed` 为旧版本产物）。
9. **前端 1024/768 中间断点与读屏器无障碍**：未实测；截图均为 1440 宽度。
10. **并发/多实例**：未实测；单测覆盖同初始补丁唯一约束与幂等。
11. **G2 批准/G3 交付在循环后的真实走通**：本轮未推进（非 PASSED 不可批准，无豁免）。
12. **code-review 双轴修复后的实机复跑**：未重新执行实机演示/截图（修复新增 `VALIDATING` 状态写入、异常消息脱敏、`maxRounds` 400 拒绝、跨实例唯一键幂等、符号校验精确解析、普通首版不注入运行时证据；均由单测与构建覆盖）。实机证据（§8–§11）基于 `HEAD 43b3ed4` 代码；修复不改变修复循环的 LLM 调用次数与最终 `EXHAUSTED` 结论，但修复后的界面/接口行为未再次实机确认。

## 14. 实机后的数据状态与收尾

- 工单 #23：`FIXING / lock_version=3`；补丁 #17 v1、#18 v2、#19 v3、#20 v4（均 `glm-4-flash`）；验证 #23–#26 均 `COMPILE_FAILED`；loop #1 `EXHAUSTED`；无 G2/G3 记录；审计 4 行（仅 G1 新增 1 行）。
- 工单 #3：`FIXING / lock_version=3`；loop #2 `FAILED / SANDBOX_UNAVAILABLE`（0 轮、0 LLM）；补丁仍 5 条（v5 `glm-4-flash`），验证仍 5 条。
- 工单 #8：未变化（manual 补丁拒绝，无循环）。
- 后端 8083、前端 5174、浏览器 9223 已停止；端口无监听；无 `glm-4-plus` 调用；未改 `application.properties`；未做 RepoPilot git 写操作。
- 评审修复后工作树：`HEAD` 仍为 `43b3ed4`；未提交改动为 `README.md`、`docs/evaluation/phase15-patch-repair-loop.md`、截图 83–88，以及评审修复涉及的 11 个文件（`PatchRepairFeedbackBuilder.java`、`PatchRepairService.java`、`PatchRepairController.java`、`PatchSymbolValidator.java`、`PatchGenerationService.java`、`PatchRepairPanel.vue` 及 5 个测试类）。后端/前端/浏览器进程未重新启动，端口仍无监听。

## 15. code-review 双轴评审与修复记录

评审固定点：`d1f7747..HEAD`（`43b3ed4`）+ 未跟踪文档/截图；评审后发现项先修，再复跑测试/构建：

| 轴 | 发现 | 修复 |
|---|---|---|
| Standards（硬性） | `PatchRepairFeedbackBuilder.sanitize()` 捕获脱敏异常后返回原文（fail-open） | 改为 fail-closed：异常返回固定占位符 `[脱敏失败，内容已丢弃]`；`PatchRepairService` 所有落库 `error_message` 经同一 `sanitize` 脱敏截断 |
| Standards（硬性） | `PatchRepairService` 将 `e.getMessage()`/`failureText(e)` 直接写入轮次/循环 `error_message` | 新增 `safeMessage` 统一脱敏截断，`finishLoop` 兜底再脱敏 |
| Spec | 每轮 `VALIDATING` 状态从未写入（`markGenerated` 未被调用） | 生成 `READY` 后、沙箱验证前调用 `markGenerated` 写入生成补丁/模型/调用次数与 `VALIDATING` |
| Spec | `baselineCompare` 在无测试质量摘要时返回 `null` 而非 `NOT_COMPARED` | 返回 `NOT_COMPARED` 对象（基线/计数为 null，附说明），不伪造计数 |
| Spec | 客户端传 `maxRounds` 被静默忽略 | 控制器对 query `maxRounds` 或非空请求体返回 `400 INVALID_PARAMETER` |
| Spec | 跨实例并发 POST 命中唯一键会返回 500 | 捕获 `DuplicateKeyException`，回查已有循环并幂等返回轨迹 |
| Spec | 普通首版生成路径也注入运行时证据（scope creep） | 仅 `repairContext != null` 的修复轮次注入；普通首版保持原提示 |
| Spec | `PatchSymbolValidator` 文件级调用名差集漏拦同名方法、JRE 按名放行、`Class.forName` 触发初始化 | 改为出现次数差集 + 按调用名/接收者/参数个数精确解析；`Class.forName(..., false, ...)` 且名称受限 |
| Spec | `EXHAUSTED` 409 语义/文档表述（工作树干净、循环只写两表） | 文档改为「循环自身只写两张新表；补丁/验证/测试质量走既有服务」；工作树状态如实记录；`EXHAUSTED` 按任务最新循环判定，不依赖补丁是否变化 |
| 判断项 | 前端硬编码「循环上限 3 轮」、魔法值 `×2`、未用常量 | 前端改用 `data.maxRounds`（加载前占位 `…`）；新增 `LLM_CALLS_PER_ROUND`/`maxLlmCalls()`；移除未用常量 |
| 复审（Spec） | 沙箱失败时反馈 `errorCode/errorMessage` 取自 `sourcePatch`（READY 时为空），丢失验证侧错误 | 优先取 `sourceValidation` 的错误码/消息，生成阶段失败回退 `sourcePatch` |
| 复审（Spec） | 符号校验仅按方法名计数，同名替换调用（`s.length()` → `unknownThing.length()`）漏检 | 差集键改为「方法名 + 接收者文本 + 参数个数」；构造器键加入类型 scope |
| 复审（Spec/Standards） | `PatchRepairService` 类注释仍称“只写两张表”；前端 `?? 3` 回退 | 类注释与文档对齐；前端占位改 `…` |

保留项（有意为之）：拒绝 `glm-4-plus`（用户硬约束）；对象创建类型校验（「禁止调用不存在的方法或类型」要求）；`runLoop` 较长与轮次收尾样板重复留待后续重构，不影响本期正确性。复审结论：**Standards PASS / Spec PASS**（无硬性违规；剩余为判断项与既有遗留）。
