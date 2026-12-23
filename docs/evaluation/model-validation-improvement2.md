# 模型验证：改进片 2（LLM 限流重试 + 强制收尾实机触发）

- **运行日期**：2026-12-23（+08:00）
- **被测版本**：`e00f118` 工作区 + 第 3 期改进片 1（最后一轮强制收尾、单测）+ 第 3 期改进片 2（`InvestigationLlmClient` 瞬时错误退避重试、单测；未提交 git，HEAD 仍为 `e00f118`）
- **目的**：
  1. 实机验证改进片 1 的“最后一轮强制收尾”路径：最后一轮不提供工具、直接输出结构化报告并走现有校验，收敛为 `CONCLUDED` 或 `BUDGET_EXCEEDED` 兜底；
  2. 实机验证改进片 2 的瞬时错误重试：业务码 1305 / 超时自动重试最多 2 次（5s / 15s），重试不占 `llmRounds`，耗尽后错误消息带重试说明；重试 `glm-4.7-flash` 一次，仍 1305 即如实记录停止；
  3. 对收敛的 flash 报告按 Q01 的 4 条要点照常做人工语义评分。
- **安全与约束**：`MYSQL_ROOT_PASSWORD` / `BIGMODEL_API_KEY` 仅从机器级环境变量注入进程，未打印、未落盘；`application.properties` 占位符未改动；未调用 `glm-4-plus`（1113 余额不足，按约定不调用）；未尝试其它模型名；未做任何 git 写操作。
- **运行器**：`python docs/evaluation/run_eval.py --only Q01 --expected-model <model> --expected-max-steps <steps>`（单题、每 3s 轮询、单题 300s 上限、不重试不补跑；首题配置校验不符立即中止整批）。两次 `configCheck.ok=true`。

## 1. 改进片 2 重试实现（`InvestigationLlmClient`）

| 项 | 实现 |
|---|---|
| 触发范围（瞬时） | 业务码 `1305`（智谱“访问量过大”）、`LangChain4j` `RetriableException`（含 `RateLimitException`/`InternalServerException`/`TimeoutException`）、`HttpException` 429/5xx、`HttpTimeoutException`/`SocketTimeoutException`/`TimeoutException`、异常链文本中的 `HTTP/status 429|5xx` 或 timeout/timed out |
| 不重试（永久） | 业务码 `1113`（余额不足）、`NonRetriableException`（鉴权/参数非法）、`HttpException` 其它 4xx、未知错误 |
| 次数与退避 | 最多重试 2 次（共 3 次尝试），等待 5000ms、15000ms（次数由退避数组长度推导，避免两者不同步）；在单次 `chat()` 内完成，**不增加 `llmRounds`**；SDK `maxRetries=0` 保持不变 |
| 留痕 | 每次重试前 `WARN` 日志：`模型调用瞬时错误，第 X/2 次重试前等待 Nms：<脱敏摘要>`；**最后一次仍为瞬时错误**时抛 `RuntimeException(<最后一次错误摘要> + "（瞬时错误，已自动重试 2 次，共 3 次尝试）")`（为后缀预留长度，总长 ≤500），worker 记为 `FAILED / LLM_ERROR`，`errorMessage` 以“模型调用失败：”开头；永久错误（含瞬时重试后遇到 1113/鉴权/参数错误）原样抛出、不加说明 |
| 单测 | `InvestigationLlmClientTest` 共 13 个（新增 8 个：1305 重试后成功、1305 两次重试耗尽与退避/消息/脱敏、1113 不重试、鉴权与参数错误不重试、429/503/超时重试后成功、瞬时与永久分类（含 1113 优先于 1305 与混合异常链）；评审后修正补充 2 个：1305 后遇 1113 原样抛出、超长错误摘要保留重试后缀且 ≤500），注入 `LongConsumer sleeper` 不真实等待；分类单测额外断言 1305 被 `InvalidRequestException` 包装、包装链任一环含 1305/1113 时的优先级 |

## 2. 验证 A：`glm-4-flash` + `max-steps=3` 强制收尾实机触发

- **启动方式**（方案 A：仅本次启动参数覆盖，不改默认配置）：
  `BIGMODEL_MODEL=glm-4-flash java -jar target/repopilot-0.0.1-SNAPSHOT.jar --repopilot.investigation.max-steps=3`
  其余默认：`max-duration-seconds=120`、`temperature=0.3`、`request-timeout-seconds=60`、`max-retries=0`、`max-tool-calls-per-step=3`、`max-tool-result-chars=4000`、`max-evidence-items=12`。后端日志：`workspace/eval-backend-improvement2-flash.log`（`workspace/` 已被 `.gitignore` 排除）。验证后进程已停止。
- **评测命令**：`python docs/evaluation/run_eval.py --only Q01 --expected-model glm-4-flash --expected-max-steps 3`
- **runId / taskId**：`20261223-145905` / **44**
- **配置校验**：`ok=true`，实际 `modelName=glm-4-flash`、`maxSteps=3`、`maxDurationSeconds=120`、`indexJobId=3`（快照 #6 `Linjia666/repopilot`，问题为 Q01“为什么私有仓库和不存在的仓库在 RepoPilot 中都会返回 `NOT_FOUND`？`NOT_PUBLIC` 在什么情况下才会返回？”）。

### 2.1 原始状态（`results.json` 摘要）

| 字段 | 值 |
|---|---|
| status / serverStatus | `CONCLUDED` / `CONCLUDED` |
| errorCode / errorMessage | `null` / `null` |
| modelName / maxSteps | `glm-4-flash` / `3` |
| llmRounds / stepCount / toolCallCount / duplicateCallCount | **3** / **8** / **2** / 0 |
| durationMs / clientElapsedMs | 41101 / 42470 |
| createHttpStatus / httpDetailStatus | 202 / 200 |
| reportPresent | `true`（`q01-report.json`） |
| confidence / confidenceAdjusted | `MEDIUM` / `false` |
| evidenceSummary（submitted/valid/rejected） | **4 / 2 / 2** |
| unresolvedEvidenceCount | 1 |
| warnings | 1 条（见 2.4） |
| stepsFetchError | `null` |

### 2.2 强制收尾实机证据

后端日志（原样）：

```text
2026-12-23T14:59:12.060+08:00  INFO ... InvestigationWorker : Investigation task 44 entering forced conclusion round: llmRounds=2, maxSteps=3, tools=disabled
2026-12-23T14:59:47.015+08:00  INFO ... InvestigationWorker : Investigation task 44 concluded: llmRounds=3, steps=8, toolCalls=2, validEvidence=2
```

轨迹（`q01-steps.json`，本地留存）：

| seq | 类型 | 内容 |
|---|---|---|
| #1 | `THOUGHT` | “模型未输出思考文本，直接发起工具调用（1 个）” |
| #2 | `TOOL_CALL` | `search_code_content {"keyword":"NOT_FOUND","page":1,"size":5}` |
| #3 | `TOOL_RESULT` | `OK`；`total=11, page=1, size=5, totalPages=3, returned=5`，附 `notice` 提示读第 2 页；5 条命中：`ErrorCode.java:7`、`GlobalExceptionHandler.java:31`、`GlobalExceptionHandler.java:36`、`CloneWorker.java:74`（上下文 71-77）、`CloneWorker.java:162`（上下文 159-165，含 `NOT_FOUND → CLONE_FAILED` 改写） |
| #4 | `THOUGHT` | “模型未输出思考文本，直接发起工具调用（1 个）” |
| #5 | `TOOL_CALL` | `search_code_content {"keyword":"NOT_PUBLIC","page":1,"size":5}` |
| #6 | `TOOL_RESULT` | `OK`；`total=2, totalPages=1, returned=2`：`ErrorCode.java:6`、`GitHubApiClient.java:43`（上下文 40-46，含第 40 行 `get("/repos/" + owner + "/" + name)`、第 41 行 `root.path("private").asBoolean(false)`、第 42-44 行 `if (isPrivate) throw ... NOT_PUBLIC`） |
| #7 | `THOUGHT` | 长度约 1975 字符的最终结构化 JSON 报告（强制收尾轮输出，无 `TOOL_CALL`） |
| #8 | `CONCLUSION` | `OK`；摘要含问题复述、首条根因、置信度 `MEDIUM`、有效证据 2/4；证据引用 `GitHubApiClient.java:40-43`、`CloneWorker.java:74` |

**判定**：第 3 轮（`llmRounds=2` 时进入）即最后一轮，Worker 进入强制收尾：请求不携带 `toolSpecifications`、追加 `forcedConclusionPrompt`；模型未再发起工具调用，直接输出结构化报告；报告通过 `InvestigationReportValidator`（含 `SourceReadTracker`、调用边校验），任务 `CONCLUDED`，`llmRounds==maxSteps==3`，未走 `BUDGET_EXCEEDED` 兜底、未走 repair。**强制收尾与“历史含 `tool_calls`/`tool` 消息、当轮不带 `tools`”的接口兼容性均实机通过**（智谱端点正常返回；此前改进片 1 两次 `glm-4.7-flash` 均未触及该路径）。

**重试未触发**：该次后端日志无“模型调用瞬时错误”`WARN`，3 次 LLM 调用全部一次成功（任务耗时 41.1s，均为正常模型响应），无退避等待。

### 2.3 报告摘要

- `problemRestatement`：原题复述。
- `rootCauseHypotheses`（2 条，均 `MEDIUM`）：
  1. “私有仓库和不存在的仓库返回 `NOT_FOUND` 可能是因为仓库信息查询逻辑中未正确处理私有仓库和非存在仓库的情况。”
  2. “`NOT_PUBLIC` 返回可能是在仓库为私有仓库且无法克隆时抛出的异常。”
- `impactScope`：“影响范围可能包括仓库信息查询和克隆操作。”
- `fixSuggestions`（2 条，仅辅助）：检查仓库信息查询逻辑；检查 `GlobalExceptionHandler` 和 `CloneWorker` 异常处理逻辑。
- `uncertainties`（1 条）：“需要进一步检查仓库信息查询的具体实现细节，以确定私有仓库和非存在仓库处理的具体逻辑。”
- `confidence=MEDIUM`，`confidenceAdjusted=false`，`unresolvedEvidenceCount=1`。

### 2.4 证据校验结果

**有效证据（2 条）**：

| 文件:行 | `note` | 校验情况 |
|---|---|---|
| `GitHubApiClient.java:40-43` | “GitHubApiClient 在查询私有仓库时抛出 NOT_PUBLIC 异常，表示仓库为私有且无法克隆。” | 行范围来自步骤 #6 搜索上下文 40-46，落在 `SourceReadTracker` 内；`callEdge`（callLine 43，callee `BizException`，`RESOLVED`）存在；但第 41 行 `asBoolean`/`path` 两条 `UNRESOLVED` 边未解析 → 触发 warning 并标 `unresolved=true` |
| `CloneWorker.java:74-74` | “CloneWorker 在找不到仓库记录时抛出 NOT_FOUND 异常。” | 行范围来自步骤 #3 上下文 71-77；`callEdge`（callLine 74，callee `BizException`，`RESOLVED`）存在 |

`warnings` 原文：“证据 src/main/java/com/lin/repopilot/service/GitHubApiClient.java:40-43 行范围内还存在未解析调用边：asBoolean(第 41 行)、path(第 41 行)，不能作为确定调用关系依据”。

**被剔证据（2 条，均为“引用的调用边不存在”）**：

| 文件:行 | 模型填写的 `callEdge` | 剔除原因 |
|---|---|---|
| `ErrorCode.java:6` | callLine 43，caller `GitHubApiClient.get`，callee `BizException`，`RESOLVED` | `ErrorCode.java` 第 43 行不存在该调用边（把 `GitHubApiClient` 的调用边挪用到枚举常量上） |
| `GlobalExceptionHandler.java:31` | callLine 31，caller `GlobalExceptionHandler.handleNoResource`，callee `ResponseEntity`，`RESOLVED` | `callLine=31` 处调用边不存在（第 31 行是 `ResponseEntity.status(404)...` 调用，不是 `handleNoResource` 方法的调用边） |

**证据命中与有效率**：有效证据含期望文件 `GitHubApiClient.java`，且 `40-43` 落在期望区间 `39-44` 内 → **证据命中（是）**；期望区间 `101-111` **未被读取、未引用**（两次搜索均只取第 1 页，从未调用 `get_source`）。证据有效率 **2/4（50.0%，被剔 2）**——这是免费模型验证中首次出现实机被剔证据，说明调用边校验确实在拦截虚构/张冠李戴的 `callEdge`。

### 2.5 人工语义评分（Q01 4 条要点，严格口径）

评分文件：`docs/evaluation/runs/20261223-145905/manual-semantic.json`；用 `python docs/evaluation/score_eval.py --run-dir docs/evaluation/runs/20261223-145905 --questions workspace/questions-q01.json`（`workspace/questions-q01.json` 为从 `questions.json` 过滤出的 Q01 单题副本，`workspace/` 已忽略）校验：**校验通过**，汇总已生成 `summary.json` / `summary.md`（单题口径：收敛 1/1、证据命中 1/1、证据有效 2/4、语义档 `WRONG`、失败分类“读了没读懂”）。

| # | 标准要点（摘要） | 判定 | 依据 |
|---|---|---|---|
| 1 | `fetchRepo` 请求 `GET /repos/{owner}/{name}`，仅响应 `private=true` 才抛 `NOT_PUBLIC`（`GitHubApiClient.java:39-44`） | **未覆盖** | 报告只写“在查询私有仓库时抛出 NOT_PUBLIC…表示仓库为私有且无法克隆”（evidence[0].note）与“私有且无法克隆时抛出”（rootCauseHypotheses[1]）；未写 `fetchRepo` 方法名、`GET /repos/{owner}/{name}`、`private=true` 字段（第 40-42 行就在步骤 #6 的搜索上下文里），且把条件误述为“无法克隆” |
| 2 | `get()` 统一映射 HTTP 状态，404 无条件抛 `NOT_FOUND`，文案“仓库不存在或不可访问（未认证请求无法区分私有仓库与不存在仓库）”（`GitHubApiClient.java:101-111`） | **未覆盖** | 报告未提 `get()`、404 映射、`101-111` 行与文案；rootCauseHypotheses[0] 仅笼统猜“查询逻辑中未正确处理私有仓库和非存在仓库” |
| 3 | 未认证访问私有仓库 GitHub 返回 404（不暴露存在性/`private` 字段），与不存在仓库同走 404 分支故同为 `NOT_FOUND`；`NOT_PUBLIC` 仅 API 成功返回 `private=true`（如带可访问 token）时触发 | **未覆盖** | 报告未说明未认证 404 与 404 统一分支；反而猜测“未正确处理”，并误述 `NOT_PUBLIC` 条件为“私有且无法克隆” |
| 4 | `CloneWorker` 找不到仓库记录时抛 `NOT_FOUND`（72-75），但 catch 中改为 `CLONE_FAILED`（158-163），不是对外 API 返回 `NOT_FOUND` 主因 | **未覆盖** | 仅 evidence[1].note 覆盖前半句（`CloneWorker.java:74`）；未提第 162 行 `NOT_FOUND → CLONE_FAILED`（该行已在步骤 #3 搜索上下文中）及“不是对外 API 主因” |

**语义：0/4 → `WRONG`；综合通过：否。** 证据校验通过（结构、行范围、调用边均合法）但结论未回答题目关键事实，再次印证“证据校验不能替代语义正确性”。

**观察（供后续改进参考，本次未改代码）**：

- `max-steps=3` 预算过紧：模型 2 次搜索后即进入强制收尾，`NOT_FOUND` 搜索第 1 页只含 `ErrorCode`/`GlobalExceptionHandler`/`CloneWorker` 命中，`GitHubApiClient.java` 的 404 分支（101-111）在后续页从未进入上下文；强制收尾按设计基于“已有步骤证据”成文，因此只能给出猜测性根因。
- `search_code_content` 的 ±3 行上下文会被 `SourceReadTracker` 记为“已实际返回范围”，模型无需 `get_source` 即可让证据通过溯源校验；提示词中“证据引用前必须 `get_source` 读过”仍是软约束，本报告 `evidence[0].note` 即对 40-43 行给出了不准确的描述。
- 搜索结果附带的翻页 `notice` 未被模型遵守（两次搜索均只读第 1 页）。
- 模型在强制收尾轮能按格式输出合法 JSON（`CONCLUDED`），但结构合法不代表内容正确；`MEDIUM` 置信度与 `uncertainties` 如实反映了证据不足。

## 3. 验证 B：`glm-4.7-flash` 重试后仍 1305（按约定停止）

- **启动方式**：`BIGMODEL_MODEL=glm-4.7-flash java -jar target/repopilot-0.0.1-SNAPSHOT.jar`（其余默认，`max-steps=14`）。后端日志：`workspace/eval-backend-improvement2-glm47flash.log`（该日志为 GBK 编码，下表按 GB18030 解码后抄录）。验证后进程已停止。
- **评测命令**：`python docs/evaluation/run_eval.py --only Q01 --expected-model glm-4.7-flash --expected-max-steps 14`
- **runId / taskId**：`20261223-150024` / **45**
- **配置校验**：`ok=true`，实际 `modelName=glm-4.7-flash`、`maxSteps=14`、`maxDurationSeconds=120`、`indexJobId=3`。

### 3.1 原始状态（`results.json` 摘要）

| 字段 | 值 |
|---|---|
| status / serverStatus | `FAILED` / `FAILED` |
| errorCode | `LLM_ERROR` |
| errorMessage（原文） | `模型调用失败：{"error":{"code":"1305","message":"该模型当前访问量过大，请您稍后再试"}}（瞬时错误，已自动重试 2 次，共 3 次尝试）` |
| llmRounds / stepCount / toolCallCount | **0** / **0** / **0** |
| durationMs / clientElapsedMs | 80844 / 81707 |
| reportPresent | `false`（`q01-report.json` 为 `null`） |
| evidenceSummary / confidence / warnings | `null` / `null` / `null` |

### 3.2 重试时间线与日志（原样）

```text
15:00:24  POST /api/investigations 创建 task 45（run_eval 记录 startedAt=15:00:24）
2026-12-23T15:00:25.520+08:00  WARN ... InvestigationLlmClient : 模型调用瞬时错误，第 1/2 次重试前等待 5000ms：{"error":{"code":"1305","message":"该模型当前访问量过大，请您稍后再试"}}
2026-12-23T15:01:30.554+08:00  WARN ... InvestigationLlmClient : 模型调用瞬时错误，第 2/2 次重试前等待 15000ms：request timed out
2026-12-23T15:01:45.705+08:00  WARN ... InvestigationWorker    : Investigation task 45 ended with FAILED (LLM_ERROR): 模型调用失败：{"error":{"code":"1305","message":"该模型当前访问量过大，请您稍后再试"}}（瞬时错误，已自动重试 2 次，共 3 次尝试）
```

- 第 1 次尝试：快速返回业务码 1305（创建后约 1s）→ 判定瞬时 → 等待 **5000ms**。
- 第 2 次尝试：请求超时（`request timed out`，按 `request-timeout-seconds=60` 约 60s）→ 判定瞬时（超时文本/超时异常）→ 等待 **15000ms**。
- 第 3 次尝试：再次返回业务码 1305 → 重试次数用尽，抛出带说明的 `RuntimeException`，worker 记 `FAILED / LLM_ERROR`；`errorMessage` 中的错误摘要取**最后一次尝试**的 1305，第 2 次尝试的 `request timed out` 只出现在重试 `WARN` 日志中。
- 总耗时 80844ms ≈ 1s（第 1 次）+ 5s + 60s（第 2 次超时）+ 15s + 1s（第 3 次）。
- **`llmRounds=0`、`stepCount=0`、`toolCallCount=0`**：3 次尝试都在单次 `chat()` 内完成，重试不占轮数预算、不产生步骤。

**结论**：重试机制按设计实机生效（1305 与超时均触发、退避 5s/15s、最多 2 次重试共 3 次尝试、耗尽后 `errorMessage` 带“已自动重试 2 次，共 3 次尝试”且不泄漏 key）；`glm-4.7-flash` 仍受上游 1305 限流，按约定**如实记录并停止**，未补跑、未换模型名、未调用 `glm-4-plus`。无报告 → 收敛 0/1、证据 n/a、语义 `NO_REPORT`（不计 0/4）。

## 4. 原始产物与脱敏

- `docs/evaluation/runs/20261223-145905/`（验证 A）：
  - 可提交：`results.json`、`run.log`、`q01-create.json`、`q01-report.json`、`manual-semantic.json`、`summary.json`、`summary.md`
  - 仅本地留存（`.gitignore` 已排除）：`q01-detail-raw.json`、`q01-steps.json`
- `docs/evaluation/runs/20261223-150024/`（验证 B）：
  - 可提交：`results.json`、`run.log`、`q01-create.json`、`q01-report.json`（`null`）
  - 仅本地留存：`q01-detail-raw.json`、`q01-steps.json`
- 后端日志：`workspace/eval-backend-improvement2-flash.log`、`workspace/eval-backend-improvement2-glm47flash.log`（`workspace/` 已被 `.gitignore` 排除；仅含任务状态、重试 WARN 与脱敏错误文案，不含 key/口令）。
- 两个后端进程均已停止；`application.properties` 未改动（密码行仍为 `${MYSQL_ROOT_PASSWORD:}` 占位符）。
- 评分产物：`manual-semantic.json.scoredAt=2026-12-23T15:05:25+08:00`（评审后按实际评分时刻更正），随后重跑 `score_eval.py` 生成 `summary.json`/`summary.md`（`generatedAt=2026-12-23T15:15:02+08:00`，数字未变）；`summary.json` 的 `questionsFile`/`manualFile` 为本机绝对路径（可移植性噪声，与基线同类）；用于校验的 Q01 单题过滤副本在 `workspace/questions-q01.json`（已忽略、本地留存）。

## 5. 测试与构建

- 评审前全量 `mvn test`（含需 MySQL 的 `RepoPilotApplicationTests`）：`Tests run: 120, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS`（45.227s；日志 `workspace/mvn-test-improvement2.log`），验证 A/B 使用的 14:58 打包 jar 即基于该构建。
- **评审后修正**全量 `mvn test`：`Tests run: 122, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS`（58.359s；`Finished at: 2026-12-23T15:14:46+08:00`，日志 `workspace/mvn-test-improvement2-review-fix.log`），其中 `InvestigationLlmClientTest` 13 个、`InvestigationWorkerTest` 21 个。随后重新打包 jar（`mvn -q -DskipTests package`）并核验内嵌 `application.properties` 占位符与默认配置未变（`${MYSQL_ROOT_PASSWORD:}`、`${BIGMODEL_API_KEY:}`、`${BIGMODEL_MODEL:glm-4-plus}`、`max-steps=14`）。
- 评审后修正仅涉及 `InvestigationLlmClient` 的边界行为（永久错误/混合异常链/超长错误摘要/退避常量同源）及对应单测、文档；验证 A（无异常、3 次调用全部成功）与验证 B（3 次均为瞬时错误、最终仍 1305）所经路径行为不变，但**修正后的最终 jar 未重跑实机模型验证**（见 §6 与 §7）。

## 6. 未实测与局限

- **强制收尾兜底实机路径未触发**：本次 flash 强制收尾报告合法 → `CONCLUDED`；`BUDGET_EXCEEDED` 兜底（强制轮仍输出非法报告/空文本/仍请求工具）仅由 `InvestigationWorkerTest` 单测覆盖。
- **只验证了 `max-steps=3`**：强制收尾触发点（`llmRounds >= max-steps - 1`）与默认 `14` 同一代码路径，但默认配置下的真实触发未在本轮实测；`max-steps=3` 下模型没有足够轮次读到 404 分支，语义 0/4 不代表 `glm-4-flash` 在 `max-steps=14` 的表现（改进片二复测 `glm-4-flash` + 10 步为 3/3 收敛、0/3 语义，见 README 限制表）。
- **永久错误不重试未实机验证**：1113（余额不足）、鉴权/参数错误不重试仅由 `InvestigationLlmClientTest` 单测覆盖（本轮未调用 plus、未构造非法 key/参数请求）。
- **评审后修正未重跑实机验证**：code-review 后修正了 `InvestigationLlmClient` 的边界行为（永久错误原样抛出、混合异常链优先级、超长错误摘要保留后缀、退避次数与数组同源）并重新打包 jar；按“flash 仅跑一次、`glm-4.7-flash` 仍 1305 即停”的约定未追加模型调用，修正后行为仅由单测覆盖（13 个客户端单测、122 个全量测试）。验证 A/B 的原始状态与日志对应 14:58 打包版本（评审前构建），两条路径（A 全成功、B 全瞬时）行为不受修正影响。
- **`max-retries>0` 未实测且会突破 3 次尝试上限**：默认 `0` 下仅客户端重试；若配置 `max-retries>0`，SDK 自身先重试，实际尝试次数可超过 3 次且无 5s/15s 退避（已在 README 注明互斥，未修改该配置项范围与默认值）。
- **重试耗时与时长预算**：重试等待（最多 5s+15s）与超时请求耗时发生在单次 `chat()` 内，`max-duration-seconds` 不中断进行中的调用与等待，只在 LLM 返回后检查（本次 task 45 总耗时 80.8s 超过 120s 预算的一半以上，但最终以 `LLM_ERROR` 结束）；若重试后 LLM 成功返回但累计超过 `max-duration-seconds`，将按既有规则记 `BUDGET_EXCEEDED`。
- **单次样本**：flash 仅 1 次、`glm-4.7-flash` 仅 1 次（仍 1305）；LLM 输出与上游限流均有随机性，不能据此估计收敛率/答对率。
- **语义评分**：人工单评审，严格全事实口径，可对照 `manual-semantic.json` 与 `q01-report.json` 复核；`summary.json/summary.md` 为 Q01 单题口径（非 10 题基线口径），不可与基线汇总混算。
- token/费用未计量；`durationMs` 为服务端任务耗时（含重试等待与超时耗时）。

## 7. 交付前 code-review 双轴与评审后修正

按 `code-review` skill 以固定点 `e00f118` 发起两并行只读子代理评审（7 个 tracked 改动文件 + `docs/evaluation/` 未跟踪产物；未做 git 写操作）。

**Standards 轴**：2 HARD / 6 judgement。**Spec 轴**：2 PARTIAL / 3 WRONG / 0 scope creep（无越界；重试行为、两次验证数字、测试、配置与安全约束均与原始证据一致）。逐项处置：

| 来源 | 发现 | 处置 |
|---|---|---|
| Standards HARD / Spec WRONG | 瞬时重试后遇到永久错误（如 1305 后返回 1113/鉴权/参数错误）仍被包装为“瞬时错误，已自动重试 N 次”，违反 README“永久错误原样抛出”；长错误摘要拼接后缀后会被 500 字符截断丢掉后缀 | **已修**：`chat()` 先判 `isTransient(e)`，非瞬时直接原样抛出（不再看 `retriesUsed`）；仅瞬时重试耗尽才加后缀，且摘要为后缀预留长度（总长 ≤500）；补 2 个单测（1305→1113 原样抛出且只等待 5000ms；超长错误仍保留后缀且长度 500） |
| Standards judgement | `isTransient` 多次遍历链、1305 与 1113 同时在链中时 1305 先返回 true | **已修**：改单遍遍历；`1113` 优先于一切（含 1305），`1305` 仍优先于 4xx/`NonRetriableException` 类型信号（保持对“提供方把 1305 包在 4xx 异常中”的兼容，实机 task 45 的 1305 重试路径不变）；分类单测补充混合链与包装断言 |
| Standards judgement | `MAX_TRANSIENT_RETRIES` 与退避数组长度靠人工一致 | **已修**：次数由 `TRANSIENT_BACKOFF_MS.length` 推导 |
| Spec PARTIAL | `README.md` 配置表 `max-retries` 行仍写“默认不重试，失败直接 `FAILED / LLM_ERROR`”，与客户端 2 次退避重试矛盾 | **已修**：配置表改为默认 `0` 不启用 SDK 重试、瞬时错误由客户端按规则重试 2 次后再失败 |
| Spec WRONG（低） | `max-retries>0` 时 SDK 先重试 + 客户端再重试，尝试次数可超过 3 次；README“重试只由本客户端执行”仅在默认 0 成立 | **已说明并注明互斥**：README 重试规则与限制改为“默认 `max-retries=0` 时仅客户端重试；设为 >0 时 SDK 先按其自身策略重试，实际可超过 3 次且无 5s/15s 退避”；不改默认值与校验范围（实测均在 0 下） |
| Standards HARD / Spec WRONG（低） | `manual-semantic.json.scoredAt=15:10:00` 晚于 `summary.json.generatedAt=15:05:32`，时间线矛盾 | **已修**：`scoredAt` 更正为实际评分时刻 `2026-12-23T15:05:25+08:00`，重跑 `score_eval.py` 生成 `summary.*`（`generatedAt=15:15:02`），汇总数字与校验结果不变 |
| Spec PARTIAL | 交付文档缺 code-review 双轴章节 | **已修**：本节 |
| Standards judgement | README 验证行写“仅启动参数 `--max-steps=3`”与实际完整属性名/环境变量不符 | **已修**：统一为 `--repopilot.investigation.max-steps=3` 与 `BIGMODEL_MODEL=glm-4-flash` |
| 其余 judgement（接受留待后续） | 测试内多场景循环、Worker 强制收尾测试弱断言/样板重复、sleeper 中断路径无单测、`summary.json` 含本机绝对路径、基线 `q05-report.json` 内嵌被评测公开仓库自身 `application.yml` 字段（非本机密钥，基线已记录） | 接受；本次不改测试/评分脚本/基线产物，仅在本节与 §4/§6 注明 |

**评审后验证**：`mvn test` 全量 122/122 通过（`BUILD SUCCESS`，`workspace/mvn-test-improvement2-review-fix.log`），重新打包 jar 并核验占位符与默认配置未变；未追加任何模型调用（A/B 原始状态保持原样，见 §5/§6）。

## 8. 关联文档

- 基线评测报告：[`report.md`](report.md)
- 改进片 1 验证（`glm-4.7-flash` Q01×2，1305 失败，强制收尾未触发）：[`model-validation-glm-4.7-flash.md`](model-validation-glm-4.7-flash.md)
- 项目主文档（重试规则、强制收尾、评测小节、测试说明）：[`README.md`](../../README.md)
