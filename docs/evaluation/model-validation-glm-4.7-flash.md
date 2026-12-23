# 模型验证：`glm-4.7-flash` 跑 Q01（两次）

- **运行日期**：2026-12-23（+08:00）
- **被测版本**：`e00f118` 工作区 + 第 3 期改进片（最后一轮强制收尾、单测；未提交 git）
- **目的**：在免费模型 `glm-4.7-flash` 上验证 Q01（快照 #6 `Linjia666/repopilot` 的已知问题：“为什么私有仓库和不存在的仓库在 RepoPilot 中都会返回 `NOT_FOUND`？`NOT_PUBLIC` 在什么情况下才会返回？”），记录收敛 / 证据 / 语义。
- **模型与配置**：以进程环境 `BIGMODEL_MODEL=glm-4.7-flash` 启动重新打包的 jar（`mvn -q -DskipTests package`），其余沿用默认 `max-steps=14`、`max-duration-seconds=120`、`temperature=0.3`、`max-tool-calls-per-step=3`、`max-tool-result-chars=4000`、`max-evidence-items=12`；`MYSQL_ROOT_PASSWORD` / `BIGMODEL_API_KEY` 仅从机器级环境变量注入进程，未打印、未落盘；`application.properties` 占位符未改动。未设置 `BIGMODEL_MODEL=glm-4-plus`、未调用 plus（避免再次触发 1113 余额不足），未尝试其它模型名。
- **后续验证（改进片 2）**：已用 `glm-4-flash` + `max-steps=3` 实机触发强制收尾（task 44 `CONCLUDED`），并在该版本下重跑 `glm-4.7-flash` Q01 一次（自动重试 2 次后仍 1305，task 45），见 [`model-validation-improvement2.md`](model-validation-improvement2.md)；本文记录改进片 1 版本上的两次结果，保持原样不改写。
- **运行方式**：`python docs/evaluation/run_eval.py --only Q01 --expected-model glm-4.7-flash --expected-max-steps 14`，串行执行两次（每次新建时间戳 run 目录，单题、不重试、不补跑）；两次首题配置校验均通过（返回 `modelName=glm-4.7-flash`、`maxSteps=14`、`maxDurationSeconds=120`、`indexJobId=3`）。

## 1. 两次运行结果

| 项目 | 第 1 次 | 第 2 次 |
|---|---|---|
| runId | `20261223-142912` | `20261223-143034` |
| taskId | 42 | 43 |
| status | `FAILED` | `FAILED` |
| errorCode | `LLM_ERROR` | `LLM_ERROR` |
| errorMessage（原文） | `模型调用失败：{"error":{"code":"1305","message":"该模型当前访问量过大，请您稍后再试"}}` | 同左 |
| llmRounds | 2 | 0 |
| stepCount | 8 | 0 |
| toolCallCount | 3 | 0 |
| durationMs | 68273 | 135 |
| report | 无（`null`） | 无（`null`） |
| 收敛 | 否 | 否 |

**第 1 次轨迹（`q01-steps.json`，本地留存）**：
- `#1 THOUGHT`：“我来调查这两个错误码的使用情况。首先搜索 `NOT_FOUND` 和 `NOT_PUBLIC` 在代码中的使用。”
- `#2/#3` `search_code_content {"keyword":"NOT_FOUND","page":1,"size":30}` → `OK`（`total=11, page=1, size=30, totalPages=1, returned=5`）
- `#4/#5` `search_code_content {"keyword":"NOT_PUBLIC","page":1,"size":30}` → `OK`（`total=2, page=1, size=30, totalPages=1, returned=2`）
- `#6 THOUGHT`：模型未输出思考文本，直接发起工具调用（1 个）
- `#7/#8` `search_code_content {"keyword":"NOT_FOUND","page":2,"size":30}` → `OK`（`returned=0, hits=[]`；该关键词 `totalPages=1`，翻到不存在的第 2 页）
- 第 3 次 LLM 调用（此时已完成 2 轮思考 `llmRounds=2`、3 次工具调用）返回业务码 1305，任务 `FAILED / LLM_ERROR`；尚未调用过 `get_source`，无报告。抛异常的调用不递增 `llmRounds`，故记录为 2 轮。

**第 2 次轨迹**：创建任务后第 1 次 LLM 调用即返回 1305，0 步 / 0 轮 / 0 工具 / 135ms，`FAILED / LLM_ERROR`，无报告。

**错误性质**：两次失败均为智谱接口侧业务码 `1305`（“该模型当前访问量过大，请您稍后再试”，上游限流/繁忙），不是“模型名不存在/不支持”错误（首题配置校验与实际请求均被端点接受，任务记录的 `modelName=glm-4.7-flash`）。因此按“跑 Q01 两次”的约定执行了第二次；两次均未调用 plus、未尝试任何其他模型名。

## 2. Q01 评分（确定性 + 人工口径）

| 指标 | 第 1 次 | 第 2 次 | 说明 |
|---|---|---|---|
| 收敛 | 0 | 0 | 两次均 `FAILED / LLM_ERROR`，无 `CONCLUDED` |
| 证据命中 | n/a | n/a | 无报告；步骤中未调用 `get_source`，未产生有效证据报告 |
| 证据有效（submitted/valid/rejected） | n/a | n/a | 无报告 |
| 语义（Q01 4 条要点） | NO_REPORT | NO_REPORT | 无报告不评分（不计 0/4 入汇总）；未人工打勾 |

**结论**：`glm-4.7-flash` 模型名被端点接受，但两次 Q01 验证调用均在上游返回 `1305`（访问量过大）而失败，**无法获得收敛/证据/语义数据**；本次未观察到强制收尾在实机上的行为。

## 3. 强制收尾实机验证状态

- 两次运行分别在第 3 次 LLM 调用（已完成 2 轮后）、第 1 次 LLM 调用中止，均未到达第 14 轮（最后一轮），因此“最后一轮不传 `tools`、强制输出结构化报告”的实机路径**未触发、未实测**。
- 强制收尾逻辑目前仅由单元测试覆盖（`InvestigationWorkerTest` 21 个测试：最后一轮请求无 `toolSpecifications` 且追加收尾提示、仍经 `InvestigationReportValidator` 校验、非法时兜底 `BUDGET_EXCEEDED` 且不再超预算 repair、模型在强制轮仍发工具请求时不执行工具、修复轮恰落在最后一轮时同样按强制收尾处理、强制轮空文本且发工具请求时只记录 THOUGHT 不执行工具、强制轮 LLM 异常仍 `FAILED/LLM_ERROR`）。
- “历史消息含 `tool_calls`/`tool` 结果、当轮请求不带 `tools`” 与智谱接口的兼容性**未实测**（两次都没走到强制轮）；若后续实跑遇到接口拒绝该组合，需按清单约定再决策（例如保留 tools 声明 + 提示禁止调用）。

## 4. 原始产物与脱敏

- `docs/evaluation/runs/20261223-142912/`、`docs/evaluation/runs/20261223-143034/`：
  - 可提交：`results.json`、`run.log`、`q01-create.json`、`q01-report.json`（`null`）
  - 仅本地留存（`.gitignore` 已排除）：`q01-detail-raw.json`、`q01-steps.json`
- 后端日志：`workspace/eval-backend-glm47flash.log`（`workspace/` 已被 `.gitignore` 排除；日志仅含任务状态与脱敏后的错误文案，不含 key/口令）。评测后端进程已停止。

## 5. 未实测与局限

- 仅 `glm-4.7-flash`、仅 Q01、仅 2 次调用，且 2 次均因 1305 失败；无有效语义/证据样本，不能据此判断该模型的调查能力。
- 未调用 `glm-4-plus`（1113 余额不足），未尝试其它模型名（按约定不猜测名字）。
- 强制收尾真实模型路径未触发；接口对“无 tools 但有 tool 历史”的兼容性未验证。
- token/费用未计量；`durationMs` 为服务端任务耗时，含上游等待/重试影响。
