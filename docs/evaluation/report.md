# RepoPilot 调查 Agent 评测报告（第 3 期基线）

- **运行日期**：2026-12-23（+08:00）
- **runId**：`20261223-134536`（产物目录 `docs/evaluation/runs/20261223-134536/`）
- **被测版本**：`e00f118`（第 2 期 Agent 调查收尾，代码未改动），以 `mvn -q -DskipTests package` 重新打包后的 `target/repopilot-0.0.1-SNAPSHOT.jar` 启动
- **模型与预算（默认配置，无环境覆盖；基线运行时默认）**：`glm-4-plus`，`max-steps=14`，`max-duration-seconds=120`，`temperature=0.3`，`request-timeout-seconds=60`，`max-retries=0`，`max-tool-calls-per-step=3`，`max-tool-result-chars=4000`，`max-evidence-items=12`，调查线程池 `1/1` 串行（当前默认模型已切为 `glm-4-flash`，见 §12）
- **运行方式**：`python docs/evaluation/run_eval.py`，按 Q01→Q10 串行创建任务（每题 POST 一次），每 3 秒轮询，单题上限 300 秒；**整批只跑一遍，不重跑、不补跑**；`aborted=false`，首题配置校验通过（返回 `modelName=glm-4-plus`、`maxSteps=14`、`maxDurationSeconds=120`、`indexJobId=3`）
- **重要事件**：Q08 运行到第 8 轮后，智谱接口开始返回业务错误 `{"error":{"code":"1113","message":"余额不足或无可用资源包,请充值。"}}`；Q08 因此 `FAILED / LLM_ERROR`，Q09、Q10 创建后首轮调用即失败（0 步）。按“不重跑、不补跑”口径如实记录，未更换 key、未改配置。
- **版本说明**：本基线运行于 `e00f118`（尚未包含第 3 期改进片的“最后一轮强制收尾”改动）；强制收尾后的模型验证见 [`model-validation-glm-4.7-flash.md`](model-validation-glm-4.7-flash.md)；第 3 期改进片 2（LLM 瞬时错误重试 + 强制收尾实机触发）验证见 [`model-validation-improvement2.md`](model-validation-improvement2.md)；免费模型 `glm-4.5-flash` Q01 验证（`94e6acb` 首测 `BUDGET_EXCEEDED`/NO_REPORT；随后修正“强制收尾轮报告文本被时长预算截杀”并在修正后构建复测 task 47 仍 `BUDGET_EXCEEDED`/NO_REPORT；两次均未答对 → 最终默认模型切为 `glm-4-flash` 保底，`glm-4-plus` 保留为付费可选，见 §12）见 [`model-validation-glm-4.5-flash.md`](model-validation-glm-4.5-flash.md)；第 4 期修复建议 Patch 在 task 30 的实机验证（v1/v2 生成、确定性校验、下载、历史版本、只读边界、`glm-4-flash` 语义质量边界）见 [`patch-validation-task30.md`](patch-validation-task30.md) 与 §13。
- **脱敏与原始轨迹**：逐题原始轨迹 `qXX-steps.json`、`qXX-detail-raw.json` **仅本地留存，已被 `.gitignore` 排除、不入 git**（含原始工具输出，例如被评测公开仓库自身 `application.yml` 的字段）；`questions.json`、`report.md`、脚本、`results.json`、`summary.json`、`summary.md`、`manual-semantic.json`、`qXX-create.json`、`qXX-report.json`、`run.log` 保留可提交。

## 1. 核心结果（失败全列）

| 指标 | 分子 / 分母 | 数值 | 说明 |
|---|---|---|---|
| 收敛率 | 2 / 10 | **20.0%** | `CONCLUDED`：Q02、Q05 |
| 语义全对率（总题数口径） | 0 / 10 | **0.0%** | 无任何题覆盖全部标准要点 |
| 语义全对率（CONCLUDED 口径） | 0 / 2 | **0.0%** | Q02 为 0/5、Q05 为 2/5 |
| 答对分档（分母 10） | FULL 0 / PARTIAL 1 / WRONG 1 / NO_REPORT 8 | — | 部分对 Q05，错 Q02，其余 8 题无报告 |
| 证据命中率（总题数口径） | 2 / 10 | **20.0%** | 仅 Q02、Q05 有报告，且都命中期望文件 |
| 证据命中率（CONCLUDED 口径） | 2 / 2 | **100.0%** | 有效证据含期望文件；行范围亦与期望区间重叠 |
| 证据有效率（CONCLUDED 报告） | 9 / 9 | **100.0%** | 提交 9 条、有效 9 条、被剔 0 条（Q02 3/3，Q05 6/6） |
| 综合通过率（收敛 ∧ 证据命中 ∧ 全对） | 0 / 10 | **0.0%** | — |

**任务状态分布**：`CONCLUDED` 2（Q02、Q05）、`BUDGET_EXCEEDED` 5（Q01、Q03、Q04、Q06、Q07）、`FAILED` 3（Q08、Q09、Q10，全部 `LLM_ERROR`，业务码 1113 余额不足）、`CLIENT_TIMEOUT` 0、`NOT_RUN` 0。

**失败分类（确定性 + 人工核对）**：预算耗尽 5、读了没读懂 2（Q02、Q05）、其他失败 3（Q08/Q09/Q10 外部余额中断）、未运行 0。

**结论（直说）**：

1. 本轮 10 题 **没有一道“综合通过”**；基线运行时默认 `glm-4-plus` + `max-steps=14` 在本评测集上未达到可交付的诊断质量（当前默认模型已切为 `glm-4-flash`，见 §12）。
2. 两道 `CONCLUDED` 题都出现了“证据校验通过（文件/行号/实际读取均有效）但报告没有回答完整问题”的情况：Q02 要点覆盖 **0/5**、Q05 **2/5**；说明当前代码层证据校验**不能替代语义正确性判断**。
3. 5 道题在 14 轮内耗尽步数预算；其中 Q01 已读到 `GitHubApiClient.java` 的 39-44、109-111 两处关键代码，Q06 在 2 次 `search_keyword` 后连续 5 次 `get_source`（总第 7 次工具调用、步骤 #20）就已读完全部 5 个期望文件，仍未收敛出结论——预算与“何时停止探索并成文”是当前主要卡点。
4. 3 道题（Q08/Q09/Q10）因**外部账户余额不足（1113）**未能完成有效评测，本轮数字不能代表这 3 题的模型能力；按规范未补跑，需充值后另行评测。

## 2. 评测集（10 题，五类各 2 题）

快照核对（运行前置检查已确认索引 `status=SUCCESS` 且无活跃调查任务）：

| snapshotId | 仓库 | commit | indexJobId | 索引覆盖 |
|---|---|---|---|---|
| 1 | `spring-guides/gs-spring-boot` | `38a8f98…` | 2 | 54 文件 / 15 符号 / 25 边 |
| 4 | `Linjia666/login-diagnosis-agent` | `2a423e4…` | 4 | 221 文件 / 1132 符号 / 3938 边 |
| 6 | `Linjia666/repopilot`（阶段 0/1 版本） | `f116d2b…` | 3 | 71 文件 / 257 符号 / 972 边 |

难度分布：易 2（Q05、Q06）、中 5（Q02、Q04、Q07、Q08、Q10）、中难 1（Q09）、难 2（Q01、Q03）；总标准要点 50 条。

| 题号 | 类别 | 难度 | 快照 | 问题 | 期望证据文件（标准要点与行范围全量见 `questions.json`） |
|---|---|---|---|---|---|
| Q01 | 错误码/异常处理 | 难 | #6 | 为什么私有仓库和不存在的仓库在 RepoPilot 中都会返回 `NOT_FOUND`？`NOT_PUBLIC` 在什么情况下才会返回？ | `GitHubApiClient.java`（39-44,101-111）；备选 `CloneWorker.java`（72-75,158-163）；4 要点 |
| Q02 | 错误码/异常处理 | 中 | #4 | `auth-service` 的 `AuthService.login` 按什么顺序裁决登录？各失败分支对应哪些 `failReason`，哪些失败会写登录记录/发事件？ | `auth-service/.../AuthService.java`（47-173）；5 要点 |
| Q03 | 调用链/数据流 | 难 | #4 | auth-service 一次登录失败后，事件如何跨服务传到 login-diagnosis 并触发自动处理？完整链路与跨模块连接方式？ | `AuthService.java`、`LoginEventSender.java`、`LoginEventController.java`、`LoginEventService.java`、`LoginEventProcessor.java`、`LoginEventMapper.xml`；5 要点 |
| Q04 | 调用链/数据流 | 中 | #6 | 从 `RepositoryService.createRepository` 出发，到克隆任务创建/复用与快照生成，流程是什么？何种情况不会真正克隆？ | `RepositoryService.java`、`GitHubApiClient.java`、`CloneWorker.java`、`CloneJobMapper.java`；5 要点 |
| Q05 | 配置与默认值 | 易 | #4 | `LoginEventSender` 的默认配置与投递参数是什么？（接收地址、内部鉴权默认 key、轮询周期、批量大小、重试上限、连接/请求超时） | `auth-service/.../LoginEventSender.java`（41-69,79-133,199-205）；5 要点 |
| Q06 | 配置与默认值 | 易 | #1 | `gs-spring-boot` 的 `complete` 模块使用哪些构建配置与依赖？启动与访问 `/` 发生什么？测试如何验证？ | `complete/pom.xml`、`Application.java`、`HelloController.java`、`HelloControllerTest.java`、`HelloControllerIntegrationTest.java`；5 要点 |
| Q07 | 安全边界 | 中 | #6 | 快照 #6 中敏感文件如何识别？`.env.example`/`.env.sample` 是否会被标为敏感？规则在树遍历哪个环节生效？ | `SensitiveRules.java`、`GitTreeInspector.java`（67-78）；5 要点 |
| Q08 | 安全边界 | 中 | #4 | login-diagnosis 控制台 `/api/**` 的鉴权拦截规则是什么？（白名单、未登录、未标注角色、角色不足、审计与上下文清理） | `ConsoleAuthInterceptor.java`、`ConsoleWebConfig.java`、`ConsoleRole.java`；5 要点 |
| Q09 | 状态机 | 中难 | #4 | `login_event.process_status` 有哪些状态与流转？什么情况建单/忽略/失败/跳过？防风暴与重处理如何处理？ | `LoginEventProcessor.java`、`LoginEventMapper.xml`、`LoginEventService.java`、`LoginEventController.java`；5 要点 |
| Q10 | 状态机 | 中 | #6 | 快照 #6 中 `clone_job` 状态有哪些、如何流转？启动恢复如何处理未完成克隆？ | `CloneJobMapper.java`、`CloneWorker.java`、`StartupRecovery.java`、`RepositoryService.java`；6 要点 |

**清单路径修正（已按快照源码核对）**：清单中 Q03/Q05 把 `LoginEventSender.java` 写作 `src/main/java/com/lin/logindiagnosis/service/LoginEventSender.java`；#4 快照实际路径为 `auth-service/src/main/java/com/lin/authservice/service/LoginEventSender.java`（package `com.lin.authservice.service`）。`questions.json` 已按实际路径记录，其余题目路径与行号核对一致。

## 3. 逐题结果

| 题号 | taskId | 状态 | 步数 | 轮数 | 工具数 | 重复拦截 | durationMs | errorCode | 证据 submitted/valid/rejected | 证据命中 | 语义档（覆盖要点） | 综合通过 | 失败分类 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Q01 | 32 | BUDGET_EXCEEDED | 42 | 14 | 14 | 0 | 17479 | BUDGET_EXCEEDED | —（无报告） | 否 | NO_REPORT | 否 | 预算耗尽 |
| Q02 | 33 | CONCLUDED | 29 | 10 | 9 | 0 | 13667 | — | 3 / 3 / 0 | 是 | WRONG（0/5） | 否 | 读了没读懂 |
| Q03 | 34 | BUDGET_EXCEEDED | 42 | 14 | 14 | 0 | 25471 | BUDGET_EXCEEDED | —（无报告） | 否 | NO_REPORT | 否 | 预算耗尽 |
| Q04 | 35 | BUDGET_EXCEEDED | 42 | 14 | 14 | 0 | 15256 | BUDGET_EXCEEDED | —（无报告） | 否 | NO_REPORT | 否 | 预算耗尽 |
| Q05 | 36 | CONCLUDED | 35 | 12 | 11 | 0 | 22653 | — | 6 / 6 / 0 | 是 | PARTIAL（2/5） | 否 | 读了没读懂 |
| Q06 | 37 | BUDGET_EXCEEDED | 42 | 14 | 14 | 0 | 9891 | BUDGET_EXCEEDED | —（无报告） | 否 | NO_REPORT | 否 | 预算耗尽 |
| Q07 | 38 | BUDGET_EXCEEDED | 42 | 14 | 13 | 0 | 15205 | BUDGET_EXCEEDED | —（无报告） | 否 | NO_REPORT | 否 | 预算耗尽 |
| Q08 | 39 | FAILED | 24 | 8 | 8 | 0 | 16297 | LLM_ERROR | —（无报告） | 否 | NO_REPORT | 否 | 其他失败（1113 余额不足） |
| Q09 | 40 | FAILED | 0 | 0 | 0 | 0 | 113 | LLM_ERROR | —（无报告） | 否 | NO_REPORT | 否 | 其他失败（1113 余额不足） |
| Q10 | 41 | FAILED | 0 | 0 | 0 | 0 | 101 | LLM_ERROR | —（无报告） | 否 | NO_REPORT | 否 | 其他失败（1113 余额不足） |

补充：

- 全部 10 个任务均成功创建（`POST /api/investigations` 返回 202），`taskId` 32→41 连续；无任务被客户端超时中断（无 `CLIENT_TIMEOUT`）。
- Q02、Q05 的 `confidence=HIGH`，`confidenceAdjusted=false`；报告中分别带 2 条、1 条“行范围内存在未解析调用边”的 warning，`unresolvedEvidenceCount` 分别为 2、1；有效证据未被剔除（`rejected=0`）。
- 失败分析均基于 `qXX-steps.json`（工具调用参数、结果证据引用）与 `results.json` 原文。

## 4. 汇总指标与计算过程

评分口径（确定性优先，无 LLM 裁判）：

- **收敛** = 任务终态 `status == CONCLUDED`。
- **证据命中** = `report.evidence`（通过校验的有效证据）中任一 `file` 等于该题 `expectedFiles` 之一；辅助记录行范围与 `expectedEvidence.lineRanges` 是否重叠、期望文件是否出现在 `rejectedEvidence`。
- **语义答对** = 人工对每题 `answerPoints` 逐条打勾（`covered`），每条附报告原文 `quote`（来源限 `problemRestatement` / `rootCauseHypotheses[].hypothesis` / `evidence[].note`；`fixSuggestions` 仅辅助、不计覆盖）。**判定标准：一条要点中列出的关键事实须全部在报告中出现才计 covered**（缺文件名/字段名/具体状态名/行为细节即记未覆盖，并在 `manual-semantic.json` 写明缺哪一项）。比例 = covered 数 / 要点数；全对 = 100%、部分对 = (0,100%)、错 = 0；未收敛无报告记 `NO_REPORT`，不评语义。
- **综合通过** = 收敛 ∧ 证据命中 ∧ 全对。

| 指标 | 计算式 | 分子 | 分母 | 数值 |
|---|---|---|---|---|
| 收敛率 | CONCLUDED 题数 / 总题数 | 2 | 10 | 2/10 = 0.20 → **20.0%** |
| 语义全对率（总题数口径） | FULL 题数 / 总题数 | 0 | 10 | 0/10 = 0.0% |
| 语义全对率（CONCLUDED 口径） | FULL 题数 / CONCLUDED 题数 | 0 | 2 | 0/2 = 0.0% |
| 答对分档（总题数口径） | FULL / PARTIAL / WRONG / NO_REPORT | 0 / 1 / 1 / 8 | 10 | 0% / 10% / 10% / 80% |
| 证据命中率（总题数口径） | 证据命中题数 / 总题数 | 2（Q02、Q05） | 10 | 2/10 = **20.0%** |
| 证据命中率（CONCLUDED 口径） | 证据命中题数 / CONCLUDED 题数 | 2 | 2 | 2/2 = 100.0% |
| 证据有效率 | Σ report.evidenceSummary.valid / Σ report.evidenceSummary.submitted（仅 CONCLUDED 报告） | 9（Q02 3 + Q05 6） | 9（Q02 3 + Q05 6） | 9/9 = **100.0%**；被剔除 0 条 |
| 综合通过率 | （收敛 ∧ 证据命中 ∧ 全对）题数 / 总题数 | 0 | 10 | 0.0% |

**平均值计算过程**（分母 = 有任务记录的题数 10；所有任务均有 `stepCount/llmRounds/toolCallCount/durationMs` 数值；`durationMs` 为任务表服务端耗时）：

- 平均步数 = (42 + 29 + 42 + 42 + 35 + 42 + 42 + 24 + 0 + 0) / 10 = 298 / 10 = **29.8**
- 平均轮数 = (14 + 10 + 14 + 14 + 12 + 14 + 14 + 8 + 0 + 0) / 10 = 100 / 10 = **10.0**
- 平均工具数 = (14 + 9 + 14 + 14 + 11 + 14 + 13 + 8 + 0 + 0) / 10 = 97 / 10 = **9.7**
- 平均 durationMs = (17479 + 13667 + 25471 + 15256 + 22653 + 9891 + 15205 + 16297 + 113 + 101) / 10 = 136133 / 10 = **13613.3 ms**
- 平均客户端耗时 = (18338 + 15202 + 27249 + 18164 + 24185 + 12133 + 18211 + 18142 + 3087 + 3078) / 10 = 157789 / 10 = **15778.9 ms**（含 POST 创建与轮询等待）
- 仅 CONCLUDED 子集（分母 2）：步数 (29 + 35)/2 = **32.0**；轮数 (10 + 12)/2 = **11.0**；工具数 (9 + 11)/2 = **10.0**；durationMs (13667 + 22653)/2 = **18160.0 ms**

机器可读版本：`runs/20261223-134536/summary.json`、`summary.md`（由 `docs/evaluation/score_eval.py` 生成，校验通过：covered 要点引用 2/2 在报告原文中精确匹配，无分类冲突）。

## 5. 人工语义评分明细（Q02 / Q05）

非 Q02/Q05 的 8 题均未收敛或无报告，不评分（`NO_REPORT`）；对应 40 条要点在 `manual-semantic.json` 逐条标记为未覆盖并写明状态。Q02/Q05 共 10 条要点中 2 条 covered、8 条未覆盖。

### Q02（task 33，CONCLUDED，证据 3/3 有效，语义 0/5 → WRONG）

报告性质：`problemRestatement` 是问题复述；根因假设仅一句“AuthService.login 方法按照严格的顺序进行登录裁决，每个失败分支都有对应的 failReason，所有失败都会写登录记录，部分失败会发送事件”；两条有效证据 note 分别描述 login（51-120）与 recordAndEmit（160-173），第三条是 LoginOutcome 模型。**通篇没有出现任何 `failReason` 名称。**

| 要点 | 判定 | 报告原文依据 / 未覆盖原因 |
|---|---|---|
| 1. 裁决顺序与各分支 `failReason`（USER_NOT_FOUND → ACCOUNT_LOCKED（到期 unlock 继续）→ ACCOUNT_DISABLED → ACCOUNT_EXPIRED → PASSWORD_EXPIRED → 密码比对） | 未覆盖 | evidence[0].note 仅称“按顺序检查账号存在性、锁定状态、禁用状态、过期状态、密码正确性，每个分支都有明确的 failReason 和返回值”；无具体 failReason 名称、未区分账号过期与密码过期、未提 LOCKED 到期 unlock 清计数 |
| 2. DISABLED/账号过期/密码过期命中即拒，不校验密码、不累加 failed_count | 未覆盖 | 报告未提及 |
| 3. 密码错误：`failedCount+1>=3` 时 lock 并记 ACCOUNT_LOCKED；否则 updateFailedCount 并记 PASSWORD_WRONG | 未覆盖 | 报告未提及 |
| 4. 成功：清失败计数、插入 token、recordAndEmit(success=true) 不写事件 | 未覆盖 | 报告未提及 |
| 5. recordAndEmit 每次尝试都写 auth_login_record；仅 `!success && failReason != "TOKEN_INVALID"` 才在同一事务写 login_event_outbox 的 LOGIN_FAILED；TOKEN_INVALID 仅留记录不发事件 | 未覆盖（部分） | evidence[1].note 有“recordAndEmit 方法确保所有登录失败都会写入记录，且除 TOKEN_INVALID 外的所有失败都会发送 LOGIN_FAILED 事件”，但缺“每次尝试（含成功）都写记录”“同一事务写 login_event_outbox”“TOKEN_INVALID 仅留记录不发事件”的完整表述 |

步骤佐证：`get_source` 已读到 `AuthService.java` 50-120（步骤 #11，返回截断到 105 行；#14 补读 106-120）与 160-173（#20），说明相关源码确实进入上下文，失败原因是**报告没有把读到的事实写出来**（分类：读了没读懂）。

### Q05（task 36，CONCLUDED，证据 6/6 有效，语义 2/5 → PARTIAL）

| 要点 | 判定 | 报告原文依据 / 未覆盖原因 |
|---|---|---|
| 1. `agent.event-url` 默认 `http://localhost:8081/api/events/login-failed`；`internal.api-key` 默认 `dev-internal-key`；请求头 `X-Internal-Key` | 未覆盖（部分） | evidence[1].note 有“接收地址和内部鉴权密钥的配置注入：agent.event-url 默认 http://localhost:8081/api/events/login-failed，internal.api-key 默认 dev-internal-key”；未提请求头 `X-Internal-Key` |
| 2. 每 5 秒一轮（`fixedDelay=5000, initialDelay=5000`），每轮最多取 `BATCH_SIZE=20` 条 | **覆盖** | evidence[3].note：“轮询周期配置：@Scheduled(fixedDelay = 5000, initialDelay = 5000)，即每5秒执行一次”；evidence[0].note：“批量大小和重试上限的硬编码常量定义：BATCH_SIZE=20，MAX_RETRY=10” |
| 3. 重试上限 `MAX_RETRY=10`：达到 10 次置 `DEAD`，否则保持 `PENDING` | 未覆盖（部分） | 仅 evidence[0].note 写出 `MAX_RETRY=10`，未说明达到 10 次置 DEAD、否则保持 PENDING 的流转 |
| 4. HttpClient 连接超时 3 秒；单次请求超时 5 秒 | **覆盖** | evidence[2].note：“HttpClient 连接超时配置：connectTimeout(Duration.ofSeconds(3))”；evidence[4].note：“请求超时配置：timeout(Duration.ofSeconds(5))” |
| 5. 2xx 视为成功（含 duplicate:true）；非 2xx 记 HTTP 状态+响应体前 200 字符，异常记目标地址与异常链描述；`last_error` 截断 500 | 未覆盖 | 报告未涉及投递成功/失败处理与截断口径 |

步骤佐证：`get_source` 分 5 段读完 `LoginEventSender.java` 1-240（步骤 #5-#17），并读了 `application.yml`（#29）；默认 URL/key、轮询、批量、两个超时在报告中出现，请求头、DEAD/PENDING 流转与投递失败处理未出现。

## 6. 失败分析（逐题）

### Q01（task 32，BUDGET_EXCEEDED，难）
14 轮 / 42 步耗尽 `max-steps=14`，无报告。轨迹：9 次 `search_code_content`（NOT_FOUND、NOT_PUBLIC、私有仓库、不存在、认证、Token、未认证、403、fetchRepo）+ 5 次 `get_source`（`GitHubApiClient.java` 100-120、35-50、80-100；`AppProperties.java` 30-42；`RepositoryService.java` 50-70）。其中 **100-120 与 35-50 已实际返回 `NOT_FOUND`（109-111）与 `NOT_PUBLIC`（39-44）代码**；未在预算内收敛。分类：预算耗尽。

### Q02（task 33，CONCLUDED，中）
10 轮 / 29 步 / 9 工具，13667ms。报告收敛且证据命中，但要点 0/5（详见第 5 节）。分类：读了没读懂。

### Q03（task 34，BUDGET_EXCEEDED，难）
14 轮 / 42 步耗尽，无报告。轨迹：`get_source` 读完 `LoginEventSender.java` 1-240（5 段：#17-#30）与 `LoginEventController.java` 1-102（请求 1-60 / 56-110 两段，返回截断到 55 / 102 行；步骤 #35-#39；关键 54-78 已覆盖）；检索 login-diagnosis、auth-service、登录失败、LoginEventSender、login-failed、LoginEventProcessor（其中 "login failure" 0 命中）。预算结束时尚未读到 `AuthService.recordAndEmit`、`LoginEventService.receive`、`LoginEventProcessor.processOne` 与 `LoginEventMapper.xml`，跨服务链路未走到消费端。分类：预算耗尽。

### Q04（task 35，BUDGET_EXCEEDED，中）
14 轮 / 42 步耗尽，无报告。轨迹：`get_source` 读完 `RepositoryService.java` 56-200（4 段）与 `CloneWorker.java` 1-308（6 段，存在重叠分段读取）；`search_keyword` CloneWorker、`search_code_content` SnapshotMapper、读 `SnapshotMapper.java` 1-31；未读 `GitHubApiClient.java`、`CloneJobMapper.java`。`createRepository → refreshMetadataAndStartJob → startOrReuseJob → CloneWorker` 主体代码已进上下文，但未成文。分类：预算耗尽。

### Q05（task 36，CONCLUDED，易）
12 轮 / 35 步 / 11 工具，22653ms。报告收敛且证据命中，要点 2/5（详见第 5 节）。分类：读了没读懂。

### Q06（task 37，BUDGET_EXCEEDED，易）
14 轮 / 42 步耗尽，无报告。在 2 次 `search_keyword`（步骤 #2、#5）之后，连续 5 次 `get_source`（步骤 #8、#11、#14、#17、#20，完成时是总第 7 次工具调用、第 7 轮）已读完 `complete/pom.xml` 1-50、`Application.java` 1-33、`HelloController.java` 1-14、`HelloControllerTest.java` 1-29、`HelloControllerIntegrationTest.java` 1-23——**全部 5 个期望文件在第 7 轮读完**。随后 `search_code_content "application.properties"` 命中 0（该工具只搜 Java，不搜配置）、`list_files complete/src/main/resources` 返回 `NOT_FOUND`（该目录不存在），之后又做 4 次 `list_files` 逐层列目录，直到预算耗尽仍未输出报告。分类：预算耗尽（定位完成，未收敛）。

### Q07（task 38，BUDGET_EXCEEDED，中）
14 轮 / 42 步耗尽，无报告。轨迹：`search_keyword` sensitive/env；`search_code_content ".env"` 1 次 + `"sensitive"` 手动翻 6 页（每页 4-5 条，共 26 条命中）；`get_source` 读 `SensitiveRules.java` 1-32、`SensitiveRulesTest.java` 1-31、`GitTreeInspector.java` 1-60；步骤 #32 出现 1 次畸形工具参数（`get_source` 的 `endLine` 值混入 `<arg_value>110</arg_value>`，返回 `INVALID_PARAMETER`）。未读到 `GitTreeInspector.java:67-78` 即耗尽预算。分类：预算耗尽。

### Q08（task 39，FAILED / LLM_ERROR，中）
8 轮 / 24 步 / 8 工具后模型调用返回智谱业务错误 `1113 余额不足或无可用资源包,请充值。`，任务 16297ms 后 `FAILED / LLM_ERROR`，无报告。此前已用 `search_code_content` 检索 `/api/**`、白名单、RequireRole、Authorization、X-Internal-Key，并用 `get_source` 读取 `ConsoleAuthInterceptor.java` 1-59、60-116 与 `ConsoleWebConfig.java` 1-29（主要实现已读到）。**该题未生成结论是外部账户余额耗尽所致，不是推理或工具故障。**

### Q09（task 40，FAILED / LLM_ERROR，中难）
创建后首轮 LLM 调用即返回 1113 余额不足，0 步 / 0 轮 / 0 工具 / 113ms，`FAILED / LLM_ERROR`；未执行任何调查步骤。

### Q10（task 41，FAILED / LLM_ERROR，中）
创建后首轮 LLM 调用即返回 1113 余额不足，0 步 / 0 轮 / 0 工具 / 101ms，`FAILED / LLM_ERROR`；未执行任何调查步骤。

### 外部中断说明
- 后端日志 `workspace/eval-backend.log` 同步记录任务 39/40/41 均以 `LLM_ERROR: 模型调用失败：{"error":{"code":"1113","message":"余额不足或无可用资源包,请充值。"}}` 结束；`error_message` 由服务端 `sanitize` 处理，不含任何 key 字面量。
- 运行器不重试创建、不重跑；本轮 10 题按顺序全部创建并记录终态，未因业务错误中止批次（中止条件仅限配置校验失败/创建失败/客户端 300 秒超时）。
- 因此 **Q08 只有 8 轮轨迹、Q09/Q10 为 0 步**，三题在 `summary.json` 计入 `FAILED / 其他失败`，但不应据此评价模型在这三题上的能力。

## 7. 模型与配置（运行时核对）

- `.jar` 内 `BOOT-INF/classes/application.properties` 核对结果（基线 `e00f118` 构建时；当前已切默认模型为 `${BIGMODEL_MODEL:glm-4-flash}`，见 §12）：
  - `spring.datasource.password=${MYSQL_ROOT_PASSWORD:}`（占位符，未写明文）
  - `repopilot.investigation.api-key=${BIGMODEL_API_KEY:}`
  - `repopilot.investigation.model=${BIGMODEL_MODEL:glm-4-plus}`
  - `repopilot.investigation.max-steps=14`
- 启动方式：先停止占用 8083 的旧 IDEA 进程，`mvn -q -DskipTests package` 重新打包，再 `java -jar target/repopilot-0.0.1-SNAPSHOT.jar`（工作目录 `E:\ai_dmeo\RepoPilot`）；`MYSQL_ROOT_PASSWORD`、`BIGMODEL_API_KEY` 来自机器级环境变量、仅注入进程环境（只确认存在，未打印、未落盘）；`BIGMODEL_MODEL` 未设置，未传 `--max-steps`。
- 首题配置校验（`results.json.configCheck`）：`expected={modelName: glm-4-plus, maxSteps: 14}`，`actual={modelName: glm-4-plus, maxSteps: 14, maxDurationSeconds: 120, indexJobId: 3}`，`ok=true`。
- 基线运行期间不改 Agent 逻辑与提示词，不生成 Patch，不执行目标仓库脚本/构建/测试，不做 git 写操作；第 3 期改进片（最后一轮强制收尾、瞬时错误重试）的代码改动发生在本基线之后，本报告数字对应改动前版本（见文首版本说明、`model-validation-glm-4.7-flash.md` 与 `model-validation-improvement2.md`）。

## 8. 局限与未实测

- **样本量小、单模型、单次运行**：10 题、1 个模型（`glm-4-plus`）、1 次基线，无重复试验，不能给出方差或稳定的收敛率/答对率估计。
- **外部余额中断**：Q08 在 8 轮后、Q09/Q10 在第 0 轮因智谱 1113 余额不足失败；三题未完成有效评测。此外余额紧张持续影响后半批，整批数字不能外推为模型在 10 题上的真实能力上限。
- **语义评分偏严且为单评审**：采用“要点内全部关键事实均出现才 covered”的口径，Q02 0/5、Q05 2/5 的逐条判定与原文引用保存在 `manual-semantic.json`，脚本已校验 2/2 条 covered 引用为报告原文精确子串；`covered` 本身仍是人工判断，欢迎对照 `qXX-report.json` 复核。
- **未计量 token/费用**；`durationMs` 为服务端任务耗时，客户端耗时含轮询间隔（3s），均不代表成本。
- **证据校验的边界**：`InvestigationReportValidator` 只校验路径/敏感/索引存在/行号/实际读取/调用边，不校验结论语义；Q02、Q05 的 9 条证据全部有效（未剔除），但报告语义仍不达标。
- **未实测项**：多模型对比（如 `glm-4-flash` 或更高预算）、提高 `max-steps` 后的收敛变化、充值后对 Q08–Q10 的补测、温度/超时敏感性、token 成本统计、多轮重复评测的稳定性。
- **路径修正**：Q03/Q05 的 `LoginEventSender.java` 实际位于 `auth-service` 子模块（见第 2 节），已在 `questions.json` 修正；其余题目路径行号经源码核对一致。

## 9. 复现步骤

```bash
# 1. 重新打包（使默认配置生效；application.properties 占位符不变）
mvn -q -DskipTests package

# 2. 启动后端（进程环境需已有 MYSQL_ROOT_PASSWORD 与 BIGMODEL_API_KEY；不设 BIGMODEL_MODEL）
java -jar target/repopilot-0.0.1-SNAPSHOT.jar

# 3. 运行唯一一遍基线（串行 Q01→Q10，每 3 秒轮询，单题上限 300 秒；默认按当前时间生成新 run-id，
#    目录已存在会拒绝执行。本次 runId 20261223-134536 即由默认时间戳生成，未手工指定）
python docs/evaluation/run_eval.py

# 4. 人工逐题语义评分后（manual-semantic.json 在 run 目录）运行确定性汇总
python docs/evaluation/score_eval.py --run-dir docs/evaluation/runs/20261223-134536
```

## 10. 产物清单

- `docs/evaluation/questions.json`：10 题、50 条标准要点、期望证据文件与行范围、运行与评分口径。
- `docs/evaluation/run_eval.py`：串行运行器（前置检查、首题配置校验、轮询、300 秒超时中止、原文落盘；不重跑）。
- `docs/evaluation/score_eval.py`：确定性汇总 + 人工语义引用校验（无 LLM 裁判）。
- `docs/evaluation/runs/20261223-134536/`：
  - `results.json`、`run.log`、`summary.json`、`summary.md`、`manual-semantic.json`（可提交）
  - 逐题 `qXX-create.json`、`qXX-report.json`（可提交）
  - 逐题 `qXX-detail-raw.json`、`qXX-steps.json`（**仅本地留存，`.gitignore` 已排除，不入 git**；需要完整工具轨迹时请在本地复跑或向维护者索取脱敏后的轨迹）

## 11. 交付前 code-review 双轴与处置

> 以下为**第 3 期基线交付时**的评审记录，不包含后续改进片（强制收尾、脱敏、`glm-4.7-flash` 验证、`run_eval.py` 单题参数）的变更与评审。

- **Standards 轴（只读评审子代理）**：硬违规 0、judgement call 11。已核对 README/report/summary/results 数字口径一致，未发现真实 API key 或 `sk-*` 落盘。主要 judgement call 与处置：
  - `run_eval.py` 的未使用 `logger` 形参、`Logger` 未用 `try/finally` 关闭、`fetch_steps` 200 页上限静默截断/错误载荷 `code=OK`、冗余条件分支、`main()` 过长、两脚本重复抽取报告字段，以及 `score_eval.py` 的宽 `except` 可能把损坏产物静默记为 `NO_REPORT`、`questions.json` 的 `backupFiles/backupEvidence/passRule` 未被评分器使用——均为 judgement call，**接受并留待后续加固**（本次不重跑，避免改动运行路径后产物不可复现）。
  - **产物卫生提示**：`q05-steps.json` 步骤 30 含被评测公开仓库 `Linjia666/login-diagnosis-agent` 自身 `auth-service/src/main/resources/application.yml`（1-25 行）的 `username/password/api-key` 字段（由 `get_source` 读取所得，属被测仓库快照内容，**不是本机 `BIGMODEL_API_KEY` / `MYSQL_ROOT_PASSWORD`**；本报告中不复述其值）。原始产物为证据完整性未作涂改；若对外发布原始 JSON，建议先脱敏该步骤内容。
  - `run.log` 含本机工作目录绝对路径、`results.json.questionsFile` 为 Windows 相对路径；仅可移植性噪声，无密钥。
- **Spec 轴（只读评审子代理）**：4 项发现（1 项潜在偏差 + 3 项不一致），均已处理；核心要求（10 题映射、50 要点、32 个文件存在、行号、配置校验、唯一一遍、数字可复算、Q08–Q10 1113 如实记录且未补跑、无 git 写）核对通过。处置明细：
  1. `run_eval.py` 首题配置校验不符时原先会继续把 Q01 轮询到终态再停后续题（本次 `configCheck.ok=true` 未触发）→ 已改为不符时**不轮询、立即中止整批**（`ABORTED_CONFIG_MISMATCH` + 后续题 `NOT_RUN`），改动仅在此未触发分支。
  2. Q03 失败分析（报告 + `manual-semantic.json`）原写 `LoginEventController.java` 读到 1-110，实际两段返回截断为 1-55、56-102 → 已据 `q03-steps.json` 修正为 1-102（关键 54-78 仍已覆盖，分类与汇总不变）。
  3. Q06 原文写“前 5 次工具调用读完 5 个期望文件”，实际为 2 次 `search_keyword` 后的连续 5 次 `get_source`（总第 7 次工具调用、第 7 轮） → 已修正报告、`manual-semantic.json` 与 README。
  4. 复现命令原写 `--run-id 20261223-134536` 与 `os.makedirs(exist_ok=False)` 冲突、README 小节指引不精确 → 已改为默认时间戳运行并注明目录已存在会拒绝执行；README 改为指向第 6 节（语义明细第 5 节）。
- **评审后动作**：仅修改 `run_eval.py` 的未触发分支与文档/人工评分说明文字；随后重跑 `score_eval.py` 复核（确定性、无 LLM 调用），断言所有汇总数字与校验结果保持不变（收敛 2/10、证据命中 2/10、有效 9/9、均值 29.8/10.0/9.7/13613.3ms、FULL 0 / PARTIAL 1 / WRONG 1 / NO_REPORT 8、失败分类 5/2/3）。**未重跑任何调查任务、未调用任何 LLM。**

## 12. 最终模型决策（2026-12-23）

- **结论**：默认配置从 `glm-4-plus` + `14` 切为 **`glm-4-flash` + `max-steps=14`**（`application.properties` 为 `repopilot.investigation.model=${BIGMODEL_MODEL:glm-4-flash}`；`max-duration-seconds=120`、密码占位符 `${MYSQL_ROOT_PASSWORD:}` 未动）。`glm-4-plus` 保留为付费可选配置。
- **依据**（均为快照 #6 的 Q01 实测，样本量小、未计量 token）：免费模型中 `glm-4-flash` 收敛稳定（改进片二最终构建 3/3 `CONCLUDED`，18.6–26.0s，强制收尾验证 task 44 亦 `CONCLUDED`）但语义准确率低（0/3、task 44 0/4，均误读 `NOT_PUBLIC`/`NOT_FOUND`）；`glm-4.5-flash` 过慢超总时长预算（task 46/47 均 `BUDGET_EXCEEDED`/`NO_REPORT`，单轮 35–46s）；`glm-4.7-flash` 被上游 1305 限流（task 42/43 `FAILED / LLM_ERROR`）；`glm-4-plus` 2 次中 1 次 `CONCLUDED` 且语义答对（task 30），但需付费余额（Q08–Q10 曾因 1113 余额不足失败）。
- **能力边界与切换方式**：见 README「免费模型能力边界与模型切换」；评测文档见 `model-validation-glm-4.5-flash.md`、`model-validation-glm-4.7-flash.md`、`model-validation-improvement2.md`。
- **范围**：本次仅改默认模型配置与文档，未重跑 10 题评测（§1–§6 的 `glm-4-plus` 基线数字仍为历史基线，不代表当前免费默认模型表现），未做 git 写操作。

## 13. 第 4 期修复建议 Patch 实机验证（task 30，2026-12-23）

- **范围**：本节仅记录第 4 期「修复建议 Patch 生成与校验」在既有 `CONCLUDED` 任务 30（快照 #6，索引 #3，证据涉及 `GitHubApiClient.java:109-111`、`RepositoryService.java:58/97`、`CloneWorker.java:73-74`）上的实机验证，**不属于第 3 期调查评测数字**（§1–§7 的 10 题基线结果不变，未重跑调查）。
- **配置**：第 4 期未提交工作区重新打包，`BIGMODEL_MODEL=glm-4-flash` 启动（`application.properties` 未改动，未调用 `glm-4-plus`）。详细原始输出见 [`patch-validation-task30.md`](patch-validation-task30.md)。
- **结果**：
  - v1（`POST /api/investigations/30/patch` → `202`，轮询 `PENDING → GENERATING → READY`，9125ms）：`submitted=3 / accepted=2 / rejected=1`，第 3 条因 `originalSnippet 在文件原文中未找到（必须逐字符精确匹配，含缩进）` 被拒绝；`filesChanged` 2 个文件；下载 `200`、`filename="repopilot-investigation-30-patch-v1.patch"`、`Content-Type: text/x-diff;charset=UTF-8`、1156 字节且与 `diff` 字段逐字节一致。
  - v2（再次 POST 验证新版本与历史保留）：`version=2`、`READY`（10507ms），`submitted=3 / accepted=3 / rejected=0`（匹配行 110/79/74），1754 字节；`GET /patches` 同时返回 v2 与 v1，v1 下载 sha256 不变。
  - 错误分支：非 `CONCLUDED` 任务 POST → `409 PATCH_NOT_ALLOWED`；`version=99` → `404 PATCH_NOT_FOUND`；`version=0` → `400 INVALID_PARAMETER`；不存在任务 → `404 NOT_FOUND`。
  - 只读边界：快照 #6 工作区 `HEAD`、`git status --porcelain`（0 行）与 3 个文件 sha256 前后一致；v1/v2 两份 diff 均通过该工作区 `git apply --check`（只读检查，未应用）；日志无源码路径/错误文案/API key 字面量；未执行目标仓库代码/构建/测试、未 git 写；前端 `npm run build` 通过，截图 `docs/screenshots/17-investigation-patch.png`。
  - **语义质量边界**：`glm-4-flash` 两次生成的建议只改写错误提示文案（v1 还删去“无法区分”的说明），未实现报告 `fixSuggestions` 的“区分 `NOT_PUBLIC` 与 `NOT_FOUND`”方案；即代码校验与 diff 链路可用，但免费模型生成的 Patch **语义修复正确性不可靠**，需人工审阅。
- **未实测**：`NO_VALID_EDITS` / `PATCH_INVALID` / `LLM_ERROR` / `LLM_NOT_CONFIGURED` / `PATCH_FAILED` / `PATCH_NO_ELIGIBLE_FILES` / `PATCH_NOT_READY`、进行中复用、重启恢复与前端失败/轮询态的实机路径均由单元测试覆盖，未在实机触发（完整清单见验证文档 §6）。

## 14. 第 5 期沙箱验证与密钥扫描实机记录（2026-12-23 首测 / 2026-12-24 Docker 补测）

- **范围**：本节仅记录第 5 期「Patch 沙箱验证 + 内容级密钥扫描」在未提交工作区（固定点 HEAD `3c15aa2`，未 git 写）上的实机验证，**不属于第 3 期调查评测数字**（§1–§7 基线与此前验证结果不变，未重跑调查、未调用任何模型）。原始输出与未实测清单见 [`phase5-sandbox-secret-scan.md`](phase5-sandbox-secret-scan.md)。
- **Docker 与镜像（2026-12-24）**：daemon 就绪（client/server `29.7.2`），基于本地 `maven:3.9-eclipse-temurin-17` 按 `docker/sandbox/Dockerfile` 实机构建 `repopilot-sandbox-maven:17`（800MB，`git 2.43.0`、`mvn 3.9.16`、uid 1000）。补测期间真实运行暴露并修复 4 处适配问题：`cp -a` 在 Windows 只读挂载保留时间戳失败 → `cp -R` + `find chmod u+w`；快照 #6 为 CRLF 工作区而补丁为 LF → 容器内 `git config core.autocrlf true`；本机 `.m2` 的 `_remote.repositories` 来源 id（`central-<hash>`）导致离线误判缺包 → `-Daether.enhancedLocalRepository.trackingFilename=_repopilot_untracked`；夹具 `maven-resources-plugin:3.4.0` 不在缓存 → 夹具 pom 固定 `3.3.1`。
- **task 30（快照 #6，旧版 repopilot）v1/v2**：`POST .../validate?version=1` → `id=5 TEST_FAILED, exitCode=14, durationMs=122522`；`version=2` → `id=6 TEST_FAILED, exitCode=14, durationMs=125787`。两份均 `git apply` 与 `mvn -o compile` 成功（v1 编译 `BUILD SUCCESS` 38.8s），5 个非 Spring 测试类共 10 个测试通过，`RepoPilotApplicationTests` 因无 MySQL 在离线容器内失败导致 `TEST_FAILED`（预期环境性失败）；日志按 12000 字符上限截断保留开头（v1 原始 158202 字符），失败摘要落在截断之后未保留。
- **夹具（快照 #10，全部假凭据）**：v1 合法 diff → `id=8 PASSED, exitCode=0, durationMs=40846`（`BUILD SUCCESS`，`Tests run: 1, Failures: 0`）；v2 语法错误 → `id=9 COMPILE_FAILED, exitCode=12, durationMs=15597`（javac 4 错，如 `';' expected`）；v3 上下文不匹配 → `id=11 APPLY_FAILED, exitCode=10, durationMs=3411`（`error: patch failed: README.md:1`）。v3 最初构造的 diff 上下文实际匹配 README 而误 `PASSED`（`id=10`），已改为真正不匹配重测；夹具提交 amend 为 `bca76739…` 并同步 DB 快照 #10 `commit_sha`；`patch_validation` 的 `id 1–11` 保留补测迭代记录（修复前 `id=1 FAILED/SANDBOX_ERROR exit 30`、`id=2/3 APPLY_FAILED`、`id=4/7 DEPENDENCY_UNAVAILABLE`）。
- **Docker 不可用降级验证（2026-12-23 首测）**：daemon 未运行时对 task 30 v1/v2 与夹具 patch 的 `POST .../patch/validate` 均返回 `503 SANDBOX_UNAVAILABLE`（“沙箱不可用，已拒绝执行（不会在宿主机执行构建/测试）：Docker 不可用（无法连接 Docker daemon）”）；`patch_validation` 不建记录、未执行宿主机 mvn/脚本、未降级；`version=0 → 400 INVALID_PARAMETER`、`version=99 → 404 PATCH_NOT_FOUND`、未知任务 `404 NOT_FOUND`、未验证查询 `404 PATCH_VALIDATION_NOT_FOUND` 实机通过。
- **密钥扫描（合成夹具，全部为假凭据）**：夹具仓库 `fixture/secret-scan-fixture` / 快照 #10（10 文件，commit `bca76739…`；初始 `d1106e84…` 后仅因固定 resources 插件版本 amend），索引 job #11 `SUCCESS`（`totalFiles=10, parsed=2, skipped=6, skippedSensitive=2`）；`GET /api/snapshots/10/secret-findings` 返回 `scanned=true, filesScanned=7, filesSkippedSensitive=2, findingCount=8, truncated=false`，命中覆盖 `API_KEY/TOKEN/PASSWORD/SECRET/PRIVATE_KEY`（`sk***GH`、`gh***ij`、`Fa***YZ`、`Fa***34`、`Fa***ef`、`Fa***90`、`Fa***56`、`-----BEGIN ***PRIVATE KEY-----`）；占位符（`${DB_PASSWORD:}`、`<your-token>`、`.env.example` 的占位值）不命中；README 不扫描；`.env`、`docs/fake-private.pem` 不读不命中。12 个完整假密钥字面量在 API 响应、DB `secret_scan`/`secret_finding`、后端日志中 `grep -F` 均 0 命中。未重索引快照 #6：其扫描查询返回 `scanned=false`（`indexJobId=3` 未变）。
- **边界与清理**：快照 #6 `HEAD=f116d2b…` 与夹具 `HEAD=bca76739…` 验证前后不变、`git status --porcelain` 0 行、关键文件 sha256 未变；`docker ps -a --filter label=repopilot.sandbox=true` 为空；无沙箱临时目录；E 盘可用空间验证前后均为 1.1G；验证后 8083/5174/9223 无监听；未 git 写。
- **测试/截图**：全量 `mvn test` **190/190** 通过（补测修正后重跑，`workspace/mvn-test-phase5-final.log`，`Total time: 31.189 s`）；前端 `npm run build` 通过；截图 `docs/screenshots/18-investigation-sandbox.png` 已重拍为真实 `TEST_FAILED` 结果（task 30 patch v2：耗时 125.79s、退出码 14、折叠日志），`19-repo-secret-scan.png`、`20-repo-secret-scan-table.png` 沿用首测（仓库详情页「密钥扫描」列 `命中 8`）。
- **首测评审后修正**：code-review 双轴（Standards HARD 5 项、Spec 文档/边界偏差）已处置：preflight 移出仓库互斥锁、stdin 异步写入、容器清理/输出收集不阻塞、多行私钥体掩码、日志总长 ≤ `max-log-chars`、OSC 控制序列清理、切版本清空旧结果、README 失实表述修正（详见验证文档 §8）。
- **仍未实测（如实）**：阶段超时/硬超时强杀与 `TIMEOUT`、`--cpus/--pids-limit/--memory` 触顶与对抗性隔离验证、重启 `SANDBOX_INTERRUPTED` 与残留容器清理、队列已满/`409 PATCH_NOT_READY`/`FAILED/SANDBOX_ERROR` 实机触发、非本机 `.m2` 缓存或非 Maven 仓库的沙箱表现、日志头尾同时保留、密钥扫描 `truncated=true` 等边界与索引失败事务回滚（由单元测试覆盖；完整清单见验证文档 §7.2）。

## 附录 A：逐题任务原文状态（`results.json` 摘要）

| 题号 | snapshotId | indexJobId | taskId | status | stepCount | llmRounds | toolCallCount | durationMs | errorCode / errorMessage |
|---|---|---|---|---|---|---|---|---|---|
| Q01 | 6 | 3 | 32 | BUDGET_EXCEEDED | 42 | 14 | 14 | 17479 | BUDGET_EXCEEDED / 达到最大思考轮数预算（max-steps=14），已保留 42 条步骤与已有证据，未生成结论 |
| Q02 | 4 | 4 | 33 | CONCLUDED | 29 | 10 | 9 | 13667 | — |
| Q03 | 4 | 4 | 34 | BUDGET_EXCEEDED | 42 | 14 | 14 | 25471 | BUDGET_EXCEEDED / 达到最大思考轮数预算（max-steps=14），已保留 42 条步骤与已有证据，未生成结论 |
| Q04 | 6 | 3 | 35 | BUDGET_EXCEEDED | 42 | 14 | 14 | 15256 | BUDGET_EXCEEDED / 达到最大思考轮数预算（max-steps=14），已保留 42 条步骤与已有证据，未生成结论 |
| Q05 | 4 | 4 | 36 | CONCLUDED | 35 | 12 | 11 | 22653 | — |
| Q06 | 1 | 2 | 37 | BUDGET_EXCEEDED | 42 | 14 | 14 | 9891 | BUDGET_EXCEEDED / 达到最大思考轮数预算（max-steps=14），已保留 42 条步骤与已有证据，未生成结论 |
| Q07 | 6 | 3 | 38 | BUDGET_EXCEEDED | 42 | 14 | 13 | 15205 | BUDGET_EXCEEDED / 达到最大思考轮数预算（max-steps=14），已保留 42 条步骤与已有证据，未生成结论 |
| Q08 | 4 | 4 | 39 | FAILED | 24 | 8 | 8 | 16297 | LLM_ERROR / 模型调用失败：{"error":{"code":"1113","message":"余额不足或无可用资源包,请充值。"}} |
| Q09 | 4 | 4 | 40 | FAILED | 0 | 0 | 0 | 113 | LLM_ERROR / 模型调用失败：{"error":{"code":"1113","message":"余额不足或无可用资源包,请充值。"}} |
| Q10 | 6 | 3 | 41 | FAILED | 0 | 0 | 0 | 101 | LLM_ERROR / 模型调用失败：{"error":{"code":"1113","message":"余额不足或无可用资源包,请充值。"}} |

- 运行时间：`2026-12-23T13:45:36+08:00` → `2026-12-23T13:48:14+08:00`；`aborted=false`、`completedAll=true`、`CLIENT_TIMEOUT=0`、`NOT_RUN=0`。
- 前置检查全部通过：快照 1/4/6 索引 `SUCCESS`（`latestSuccessJobId` 2/4/3），三个快照均无 `PENDING/INVESTIGATING` 调查任务。
