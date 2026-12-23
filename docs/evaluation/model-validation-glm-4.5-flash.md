# 免费模型验证：`glm-4.5-flash` 跑 Q01（修复前 1 次 + 时长预算修正后复测 1 次）

- **运行日期**：2026-12-23（+08:00）
- **被测版本**：
  - 验证 1（修复前）：`94e6acb`（第 3 期已提交推送，工作区干净），重新打包的 `target/repopilot-0.0.1-SNAPSHOT.jar`
  - 验证 2（修复后复测）：`94e6acb` + 本地未提交的“时长预算截杀报告”修正（`InvestigationWorker` 强制收尾轮超时仍先校验报告，`InvestigationWorkerTest` +2 单测；未 git 写），重新打包 jar
- **目的**：验证免费模型 `glm-4.5-flash` 在 Q01（快照 #6 `Linjia666/repopilot`：“为什么私有仓库和不存在的仓库在 RepoPilot 中都会返回 `NOT_FOUND`？`NOT_PUBLIC` 在什么情况下才会返回？”）上是否满足“答对”标准：**`CONCLUDED` + 证据命中 + 四要点严格 4/4**（部分覆盖不算）；修复后复测验证“强制收尾轮已返回报告文本时不再被 `max-duration-seconds` 丢弃”的实机行为。
- **模型与配置**：两次均仅以进程环境 `BIGMODEL_MODEL=glm-4.5-flash` 启动重新打包的 jar，其余默认：`max-steps=14`、`max-duration-seconds=120`、`temperature=0.3`、`request-timeout-seconds=60`、`max-retries=0`、`max-tool-calls-per-step=3`、`max-tool-result-chars=4000`、`max-evidence-items=12`；未传 `--max-steps`；`application.properties` 未改动（`model=${BIGMODEL_MODEL:glm-4-plus}`、密码/密钥占位符保持原样）。`MYSQL_ROOT_PASSWORD` / `BIGMODEL_API_KEY` 仅从机器级环境变量注入进程，未打印、未落盘。
- **运行方式**：两次均执行 `python docs/evaluation/run_eval.py --only Q01 --expected-model glm-4.5-flash --expected-max-steps 14`（单题、每 3s 轮询、单题上限 300s、不重试不补跑）。前置检查与首题配置校验均通过（`modelName=glm-4.5-flash`、`maxSteps=14`、`maxDurationSeconds=120`、`indexJobId=3`）。未调用 `glm-4-plus`、未试其他模型名。

## 0. 代码修正：时长预算截杀强制收尾报告（验证 2 前完成）

**问题（验证 1 暴露）**：强制收尾轮 LLM 已返回结构化报告文本，但 `InvestigationWorker` 在 LLM 返回后的时长检查（原 `InvestigationWorker.java:239`）先于报告校验执行；若任务累计耗时已超过 `max-duration-seconds`，直接 `BUDGET_EXCEEDED` 丢弃报告（task 46：累计 150.3s，报告草稿仅在步骤 #40 THOUGHT）。

**修正**：
- 强制收尾轮（`forcedConclusion`）且模型返回**非空 `aiMessage.text()`**（`forcedReportReturned`）时，LLM 返回后即使已超过 `max-duration-seconds` 也不再终止：追加一条 `THOUGHT` 步骤记录超时事实（“强制收尾轮模型返回时已超过任务总时长预算（max-duration-seconds=N，已用时 Xms）：不再因时长丢弃，继续校验报告文本”），并记 `WARN` 日志 `Investigation task <id> forced conclusion report returned after max-duration-seconds=<N> exceeded (elapsed=<X>ms); validating report anyway`；随后照常交 `InvestigationReportValidator` 校验——通过则正常 `CONCLUSION` + `CONCLUDED`（`durationMs` 如实记录超时后的实际耗时），不通过则走原有强制收尾兜底 `BUDGET_EXCEEDED`。
- 非强制轮的时长检查不变（LLM 返回后仍按原逻辑 `BUDGET_EXCEEDED`、不执行工具/不校验）；强制收尾轮返回空文本（纯工具请求/无文本）仍按原逻辑随时长终止。
- 单测（`InvestigationWorkerTest` +2，共 23）：`forcedConclusionReportReturnedAfterDurationBudgetIsStillValidatedAndConcluded`（`max-steps=1`、5s 预算、LLM 返回时已用 6s → 仍校验并 `CONCLUDED`，步骤 `THOUGHT(报告文本) → THOUGHT(超时事实) → CONCLUSION`，`durationMs=6000`）与 `nonForcedReportTextAfterDurationBudgetStillTerminatesWithBudgetExceeded`（非强制轮同样超时 → 仍 `BUDGET_EXCEEDED`、不调用校验器）。
- 全量 `mvn test`：`Tests run: 124, Failures: 0, Errors: 0, Skipped: 0`、`BUILD SUCCESS`（21.842s，`Finished at 2026-12-23T15:55:51+08:00`，日志 `workspace/mvn-test-duration-fix.log`；`InvestigationWorkerTest` 23、`InvestigationLlmClientTest` 13）；随后 `mvn -q -DskipTests package` 并核验 jar 内占位符/默认配置未变。

## 1. 验证 1（修复前）：task 46，run `20261223-153657`

- taskId **46**，`taskId=46`，`startedAt=15:36:57.598`，`finishedAt=15:39:27.875`。
- **原始状态**：`status=BUDGET_EXCEEDED`，`errorCode=BUDGET_EXCEEDED`，`errorMessage=达到任务总时长预算（max-duration-seconds=120 秒），已保留 40 条步骤与已有证据，未生成结论`；`llmRounds=14`、`stepCount=40`、`toolCallCount=11`、`duplicateCallCount=0`、`durationMs=150281ms`；`reportPresent=false`、`evidenceSummary=null`、`confidence=null`。
- **过程**：3 次智谱 `1305`（15:37:36、15:37:45、15:38:28）均等待 5000ms 后重试成功（仅 `1/2` WARN，无重试耗尽）；15:38:35 进入强制收尾轮（`llmRounds=13, maxSteps=14, tools=disabled`），模型于 15:39:27 返回 1863 字符 JSON 草稿（步骤 #40，`llmMs=52181`），但累计 150.28s 已超过 `max-duration-seconds=120`，被 LLM 返回后的时长检查终止，草稿未校验、未生成 `CONCLUSION`/`report_json`。
- **轨迹**：40 步（14 THOUGHT / 13 TOOL_CALL / 13 TOOL_RESULT，11 次执行 + 2 次 `get_source` 参数畸形 `INVALID_PARAMETER`）；`NOT_FOUND` 翻完 3 页、`NOT_PUBLIC` 1 页；读了 `GitHubApiClient.java` 1-56 / 57-108 / 109-120、`ErrorCode.java` 1-24、`RepositoryService.java` 50-70；**未读 `CloneWorker.java`**。
- **正式评分**：无报告 → 证据命中 `n/a`、证据有效率 `n/a`、语义 `NO_REPORT`（`manual-semantic.json` + `score_eval.py` Q01 单题口径校验通过，`summary.*` 已生成）。
- **补充评估（非正式，草稿仅在步骤 #40 `THOUGHT`）**：严格口径仅 **1/4**，要点 3 覆盖（未认证时私有/不存在均返回 404 无法区分 → 统一 `NOT_FOUND`；`NOT_PUBLIC` 仅在带 token 且 API 成功识别 `private` 时返回）；要点 1 缺 `GET /repos/{owner}/{name}`、要点 2 缺 `get()` 与完整文案、要点 4 完全未提 `CloneWorker`（草稿证据仅 `GitHubApiClient.java:109-111`、`40-44`、`RepositoryService.java:56-58`）；草稿 `confidence=HIGH`、3 条 `fixSuggestions`（其中“403 返回 NOT_PUBLIC”与源码枚举值相混，不准确）。即即使通过校验也达不到 4/4。
- **判定**：不满足“答对”标准（非 `CONCLUDED`、无证据命中、正式语义 `NO_REPORT`）。

## 2. 验证 2（修正后复测）：task 47，run `20261223-155614`

- **配置校验**：通过（`modelName=glm-4.5-flash`、`maxSteps=14`、`maxDurationSeconds=120`、`indexJobId=3`）；前置检查通过。
- **原始状态**：

| 字段 | 值 |
|---|---|
| status / serverStatus | `BUDGET_EXCEEDED` / `BUDGET_EXCEEDED` |
| errorCode | `BUDGET_EXCEEDED` |
| errorMessage（原文） | `达到任务总时长预算（max-duration-seconds=120 秒），已保留 7 条步骤与已有证据，未生成结论` |
| modelName / maxSteps / maxDurationSeconds | `glm-4.5-flash` / `14` / `120` |
| llmRounds / stepCount / toolCallCount / duplicateCallCount | **3** / **7** / **2** / 0 |
| durationMs / clientElapsedMs | **120825** / 123870 |
| startedAt / finishedAt（任务） | `15:56:14.807` / `15:58:15.631` |
| reportPresent / report | `false` / `null`（`q01-report.json` 为 `null`） |
| evidenceSummary / confidence / warnings / rejectedEvidence | `null` / `null` / `null` / `[]` |

- **后端日志（`workspace/eval-backend-glm45flash-retest.log`，GBK 编码按 GB18030 解码；进程已停止，8083 无监听）**：

```text
2026-12-23T15:57:36.940+08:00  WARN ... InvestigationLlmClient : 模型调用瞬时错误，第 1/2 次重试前等待 5000ms：{"error":{"code":"1305","message":"该模型当前访问量过大，请您稍后再试"}}
2026-12-23T15:58:15.634+08:00  WARN ... InvestigationWorker    : Investigation task 47 ended with BUDGET_EXCEEDED (BUDGET_EXCEEDED): 达到任务总时长预算（max-duration-seconds=120 秒），已保留 7 条步骤与已有证据，未生成结论
```

- **轨迹（7 步）**：

| seq | 类型 | 内容 / 耗时 |
|---|---|---|
| #1 | `THOUGHT` | “我来调查这个问题。首先搜索 `NOT_FOUND` 错误码在代码中的使用情况。”（`llmMs=34954`） |
| #2/#3 | `TOOL_CALL` / `TOOL_RESULT` | `search_code_content {"keyword":"NOT_FOUND","page":1,"size":5}` → `OK`（`total=11,totalPages=3,returned=5`；491ms） |
| #4 | `THOUGHT` | “模型未输出思考文本，直接发起工具调用（1 个）”（`llmMs=46276`） |
| #5/#6 | `TOOL_CALL` / `TOOL_RESULT` | `search_code_content {"keyword":"NOT_FOUND","page":2,"size":5}` → `OK`（`returned=5`；205ms） |
| #7 | `THOUGHT` | “模型未输出思考文本，直接发起工具调用（1 个）”（`llmMs=38807`，其中第 3 轮首次请求 15:57:36.940 遇 1305、等待 5000ms 后重试成功） |

- **为何 `BUDGET_EXCEEDED`（未触达修正路径）**：3 轮 LLM 调用耗时约 34.95s / 46.28s / 38.81s（第 3 轮含 5s 重试等待），到第 3 轮返回时累计约 **120.8s**，已超过 `max-duration-seconds=120`。此时 `llmRounds=2`（本轮成功后记 3）且 `maxSteps=14`，第 3 轮属于**非强制轮**（进入强制收尾需 `llmRounds >= 13`）；第 3 轮返回的是工具调用请求（文本为空），Worker 在 LLM 返回后的时长检查按修正后仍保留的“非强制轮/无报告文本”逻辑终止任务 → `BUDGET_EXCEEDED`，步骤 #7 仅记录“模型未输出思考文本，直接发起工具调用（1 个）”（未记录工具名/参数），该工具请求未执行；日志无 `entering forced conclusion round`，**本次复测未进入强制收尾轮，修正后的“强制轮超时仍校验报告”路径未被实机触发**（仅由 2 个新单测覆盖）。
- **证据与正式评分**：无 `report_json` → 证据命中 `n/a`、证据有效率 `n/a`、语义 **`NO_REPORT`**（`docs/evaluation/runs/20261223-155614/manual-semantic.json`，`score_eval.py` Q01 单题口径校验通过，`summary.json/summary.md` 已生成；失败分类“预算耗尽”）。
- **判定**：不满足“答对”标准（非 `CONCLUDED`、无证据命中、正式语义 `NO_REPORT`）。

## 3. 判定与分支状态

- 两次验证均**未答对**（严格标准：`CONCLUDED` + 证据命中 + 四要点 4/4）：
  - 验证 1：模型名被接受、3 次 1305 重试恢复、进入强制收尾并返回草稿，但被总时长预算截杀且草稿本身仅 1/4；
  - 验证 2：模型 3 轮非强制调用耗时约 120s（含 1 次 1305 重试等待 5s），在到达强制收尾轮前就被总时长预算终止，无报告；修正路径未被实机触发。
- **修复已验证**：`InvestigationWorkerTest` 新增 2 个单测覆盖“强制轮返回时已超时仍校验出报告/`CONCLUDED`”与“非强制轮时长检查不变”；全量 124/124 通过；最终 jar 已重新打包（`application.properties` 未动）。
- **分支裁定已执行（后续轮次）**：两次验证均未答对后，用户裁定“默认切 `glm-4-flash` 保底（`max-steps` 保持 14）、README 写明免费模型能力边界、`glm-4-plus` 保留为付费可选配置说明”并已落地——`application.properties` 默认模型改为 `${BIGMODEL_MODEL:glm-4-flash}`（密码占位符、`max-steps=14`、`max-duration-seconds=120` 未动），未重跑 10 题；本文件 §0–§2 的验证过程发生在切换前（当时默认仍为 `glm-4-plus`）。

## 4. 原始产物与脱敏

- 验证 1：`docs/evaluation/runs/20261223-153657/` — 可提交 `results.json`、`run.log`、`q01-create.json`、`q01-report.json`（`null`）、`manual-semantic.json`、`summary.json`、`summary.md`；仅本地留存（`.gitignore` 已排除）`q01-detail-raw.json`、`q01-steps.json`。
- 验证 2：`docs/evaluation/runs/20261223-155614/` — 可提交 `results.json`、`run.log`、`q01-create.json`、`q01-report.json`（`null`）、`manual-semantic.json`、`summary.json`、`summary.md`；仅本地留存 `q01-detail-raw.json`、`q01-steps.json`。
- 后端日志：`workspace/eval-backend-glm45flash.log`、`workspace/eval-backend-glm45flash-retest.log`（`workspace/` 已忽略；仅含任务状态、重试 WARN 与脱敏错误文案，不含 key/口令）；测试日志 `workspace/mvn-test-duration-fix.log`。
- 两次后端进程均已停止，8083 无监听；`application.properties` 无改动。

## 5. 未实测与局限

- **修正后的强制收尾超时路径未实机触发**：两次验证中验证 1 发生在修复前；验证 2 在非强制轮即超时终止，未到强制收尾轮。该路径仅由 2 个 `InvestigationWorkerTest` 单测覆盖；未验证真实 `glm-4.5-flash` 在强制收尾轮超时后通过 `InvestigationReportValidator`（证据溯源/调用边）校验并落 `CONCLUDED` 的行为。
- 验证 2 仅 1 次；模型响应明显变慢（3 轮 35s/46s/39s），且 1 次 1305 重试；不能据此估计该模型稳定性或收敛率，也不代表更大时长预算下的表现。
- 两次均无 `report_json`：证据命中/有效率为 `n/a`，正式语义 `NO_REPORT`；验证 1 的草稿评估为人工严格口径补充，不能替代已校验报告。
- 本轮验证未调用 `glm-4-plus`、未试其他模型名、未重跑 10 题；验证期间未改默认模型与预算（`max-steps=14`、`max-duration-seconds=120` 保持；默认模型随后按分支裁定切为 `glm-4-flash`，见 §3）；token/费用未计量。
- `durationMs` 为服务端任务耗时（含重试等待与慢响应）；验证 1 的草稿评估、验证 2 的失败归因为人工结合步骤/日志核对。

## 6. 关联文档

- 基线评测报告：[`report.md`](report.md)
- 改进片 1 验证（`glm-4.7-flash` Q01×2，1305 失败）：[`model-validation-glm-4.7-flash.md`](model-validation-glm-4.7-flash.md)
- 改进片 2 验证（强制收尾实机触发 + 重试）：[`model-validation-improvement2.md`](model-validation-improvement2.md)
- 项目主文档（强制收尾/时长预算规则、重试、评测小节、测试说明）：[`README.md`](../../README.md)
