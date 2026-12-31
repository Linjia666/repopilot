# 第 16 期：补丁 PR 创建与 CI 状态回写（G4）验收文档

> 基线：`HEAD aa15e3e`（Phase 16 改动在工作树未提交；本期未做任何 RepoPilot 本仓库 git 写操作）。
> 实机演示日期：2026-12-30。模型：仅 `glm-4-flash`（未调用 `glm-4-plus`）。
> 结论先行：**G4 主链路已实机闭环**——演示仓库 `Linjia666/repopilot-phase16-demo` 的工单 #24 经 `glm-4-flash` 调查命中根因，模型首版补丁因 `originalSnippet` 空白不匹配校验失败（`NO_VALID_EDITS`），随后使用如实标注 `manual-phase16-demo` 的人工构造补丁经**真实 Docker 沙箱** `PASSED`（5/5 测试通过），G2 批准、G3 交付后由 G4 创建 PR #1（提交 `c5aa86d`，非 force），GitHub Actions CI 转绿后手动刷新 `ciStatus=SUCCESS`。负向实测覆盖：409 资格不符、404 无 PR 记录、403 仓库不在白名单、409 远端分支已存在、503 token 未配置、后端不可达前端错误态与幂等 200；补丁冲突 / push 失败 / GitHub 失败回滚 / DB 失败补偿由单元测试覆盖（见 §10）。生产恢复确认**未实现**。

## 1. 范围与边界

- 只新增一张表 `ticket_pull_request`（`CREATE TABLE IF NOT EXISTS`，未 ALTER 既有表，仅 `ticket_id` 外键 `ON DELETE CASCADE`）。
- 新增 API：`GET /api/tickets/{id}/pull-request`（面板视图）、`POST /api/tickets/{id}/pull-request`（创建 PR，`201` 新建 / `200` 幂等返回已有记录）、`POST /api/tickets/{id}/pull-request/refresh`（手动刷新 CI 状态）。
- 新增 8 个错误码：`PULL_REQUEST_NOT_FOUND(404)`、`PULL_REQUEST_NOT_ELIGIBLE(409)`、`PULL_REQUEST_REPO_NOT_ALLOWED(403)`、`PULL_REQUEST_TOKEN_NOT_CONFIGURED(503)`、`PULL_REQUEST_BRANCH_EXISTS(409)`、`PULL_REQUEST_PATCH_CONFLICT(409)`、`PULL_REQUEST_PUSH_FAILED(502)`、`PULL_REQUEST_CONFLICT(409)`。
- G4 **不新增工单状态**（保持 `RESOLVED`），**不改 `lock_version`**；仅写入新表与只追加审计 `PULL_REQUEST_CREATED` / `PULL_REQUEST_STATUS_CHANGED`（状态真正变化才写）。
- 只在白名单仓库写分支/PR；**不 force push、不自动合并、不自动应用补丁到本地仓库**，不修改 RepoPilot 本仓库。
- 目标仓库、基线分支/commit、分支名、补丁 diff、PR 标题/正文全部由服务端解析，客户端只提交本地受信标识 `requestedBy`（`requireActor` ≤64，非登录认证）。
- 前端新增工单详情「G4 Pull Request 与 CI」卡片与二次确认弹窗；CI 状态仅在人工点击刷新或页面加载时 `PENDING` 自动刷新一次，不做 webhook 与后台定时轮询。

## 2. 表设计（只新增）

`ticket_pull_request`：`id`、`ticket_id`、`delivery_id`、`review_id`、`patch_suggestion_id`、`patch_version`、`patch_validation_id`、`diff_hash`、`repository_id`、`base_branch`、`base_commit_sha`、`branch_name`、`commit_sha`、`pr_number`、`pr_url`、`pr_state`、`ci_status`、`ci_summary`、`ci_checked_at`、`created_by`、`created_at`、`updated_at`。

约束与索引：`UNIQUE uk_pr_ticket (ticket_id)`（一工单最多一条 PR 记录）、`UNIQUE uk_pr_repo_branch (repository_id, branch_name)`、`KEY idx_pr_repo (repository_id)`；仅 `ticket_id` 外键 `REFERENCES bug_ticket(id) ON DELETE CASCADE`。

## 3. 校验顺序与错误码（创建 PR）

1. 请求体非空、`requestedBy` 合法（`400`）；工单存在（`404 TICKET_NOT_FOUND`）。
2. 已存在 PR 记录 → **幂等返回 `200`**，不调 GitHub/JGit、不写审计（即使 token 未配置）。
3. 工单必须是 `RESOLVED`、存在 G3 交付、审核记录与交付绑定一致、最新沙箱验证为交付绑定的 `PASSED` 且 `diff_hash` 一致，否则 `409 PULL_REQUEST_NOT_ELIGIBLE`。
4. 未配置 `REPOPILOT_GITHUB_TOKEN` → `503 PULL_REQUEST_TOKEN_NOT_CONFIGURED`（不降级、不伪造成功）。
5. 工单关联仓库不存在、非 GitHub 仓库或不在白名单 → `403 PULL_REQUEST_REPO_NOT_ALLOWED`。
6. 快照或基线 commit 不可用 → `409 PULL_REQUEST_NOT_ELIGIBLE`。
7. 远端分支已存在 → `409 PULL_REQUEST_BRANCH_EXISTS`（不覆盖、不 force）。
8. 补丁应用冲突或空变更 → `409 PULL_REQUEST_PATCH_CONFLICT`（`PullRequestGitService` 在快照临时克隆副本上建分支 `repopilot/ticket-{id}-patch-v{n}`、应用 diff、以 `RepoPilot <repopilot@users.noreply.github.com>` 提交）。
9. push 失败 → `502 PULL_REQUEST_PUSH_FAILED`；GitHub 创建 PR 失败 → 回滚删除远端分支并返回 `502`（含回滚结果说明）。
10. 事务内写 `ticket_pull_request` 与 `PULL_REQUEST_CREATED` 审计；DB 写入失败补偿：关闭 PR + 删除分支并报告回滚结果；并发唯一键冲突回查后幂等返回或 `409 PULL_REQUEST_CONFLICT`；`buildView` 在补偿 `try` 之外执行，提交后视图渲染失败不会回滚已建 PR。

刷新 CI 状态：无记录 `404`；未配置 token `503`；仓库白名单复检 `403`；通过 GitHub REST 查询 check-runs（主）与 combined status（兜底）映射 `PENDING / SUCCESS / FAILURE`；只有状态变化才写 `PULL_REQUEST_STATUS_CHANGED` 审计。

## 4. 凭据与内容安全

- `PullRequestSettings` 只读**进程环境**（`System::getenv` 绑定；Spring PropertySource / `application.properties` 注入不生效，由 `PullRequestSettingsTest` 断言），不读取 `repopilot.github.token`，不落盘、不写日志/审计/PR 正文；`toString()` 脱敏；白名单 `REPOPILOT_PR_ALLOWED_REPOS` 为空即拒绝所有仓库（fail closed）。
- 可选 `REPOPILOT_PUBLIC_BASE_URL` 仅用于 PR 正文回链工单页面（校验 http/https）。
- PR 正文为中文模板：工单号/标题、根因摘要（≤300）、交付/审核/验证信息、diff 哈希、变更文件、证据现场链接（最多 5 条 `blob` 链接）；`filename`、`branch`、证据路径统一经 `sanitizeSingleLine` 与 Markdown 方括号转义，正文总长 ≤8000；不包含 token。
- 发布 PR 前在临时工作区对快照副本操作，快照目录本身只读不改；临时工作区在 `finally` 中清理。
- GitHub REST 固定 `https://api.github.com`，不跟随重定向；JGit/JGit HTTP 经项目既有 `ProxySelector`（`REPOPILOT_PROXY_ENABLED/HOST/PORT` 启动时生效）。

## 5. 前端

- `TicketDetail.vue` 新增 `#pull-request-card`：「G4 Pull Request 与 CI」卡片与「创建 Pull Request（G4）」二次确认弹窗（展示目标仓库、基线 `branch@sha`、新分支名、触发人，并提示不 force、不自动合并、不自动应用补丁、不修改 RepoPilot 本仓库）。
- 面板展示：G4 可触发标记、候选分支、交付/审核/补丁版本/验证状态与验证 id/diff 哈希、不可创建原因（`createBlockReason`/`blockReasons`）、Token 与白名单状态、PR 号与链接、PR 状态、CI 状态徽标与手动刷新按钮、分支/commit、基线、Diff 哈希、CI 摘要与检查时间、创建人/时间。
- 移除伪造操作者 `ui-auto-refresh`：页面加载时仅当 `PENDING` 且本地已填真实操作者才自动刷新一次；创建失败在弹窗内展示错误并提供「重试」；加载/刷新失败保留上次状态并展示可重试错误，错误文案按失败类型如实显示（含 `SERVER_UNAVAILABLE`、`PULL_REQUEST_TOKEN_NOT_CONFIGURED` 等）。
- 新增 `frontend/src/api/pullRequests.ts` 与 `types.ts` 类型；不新增依赖。

## 6. 测试与构建

- 新增 5 个测试类：`PullRequestSettingsTest`、`GitHubPullRequestClientTest`、`PullRequestGitServiceTest`（本地 bare 仓库验证分支/提交/回滚）、`TicketPullRequestServiceTest`、`TicketPullRequestControllerTest`。
- 本轮评审修复后复跑（`-Xmx512m`，不 `clean`，不并行）：后端全量 **694/694** 通过（`Tests run: 694, Failures: 0, Errors: 0, Skipped: 0`，48.795s，`target/scratch/mvn-test-phase16-review.log`）；旧 617 条测试零删改。
- 前端 `npm run build`（`vue-tsc --noEmit && vite build`）通过（`target/scratch/frontend-build-phase16-review.log`，18.16s）。
- 未修改 `application.properties`、`pom.xml`、`frontend/package.json`；本期改动尚未 git 提交/推送，仓库 CI 状态仍以已推送基线 `aa15e3e` 的 run `52665020139` 为准。

## 7. 实机演示（2026-12-30）

### 7.1 环境与前置

- 后端 8083 以进程环境注入 `REPOPILOT_GITHUB_TOKEN`（长度校验非空，不落盘/不打印）、`REPOPILOT_PR_ALLOWED_REPOS=Linjia666/repopilot-phase16-demo`、`REPOPILOT_PROXY_ENABLED=true`、`REPOPILOT_PROXY_HOST=127.0.0.1`、`REPOPILOT_PROXY_PORT=7897`；日志显示 `HTTP proxy enabled for GitHub API and JGit: 127.0.0.1:7897`。
  - 本机直连 `https://github.com` 不可达，必须经本机代理；缺少代理环境变量时首次 clone 失败（clone job #25 `CLONE_FAILED: TransportException: Connection reset`），补齐代理后 `POST /api/repositories/14/sync` → clone job #26 `SUCCESS`，快照 #17。
- `GET /api/tickets/23/pull-request` 返回 `tokenConfigured=true`。
- Docker 镜像 `repopilot-sandbox-maven:17` 可用；演示仓库公开 `main=62aa0c9f6ac2cc53dfd10c384ad47bb029bc0284`（文件 5 个：`DiscountCalculator.java`、`DiscountCalculatorTest.java`、`pom.xml`、`README.md`、`.github/workflows/ci.yml`，工作流仅 `pull_request` 触发 `mvn -B test`）。
- 数据库 `ticket_pull_request` 初始 0 条。

### 7.2 快照、索引与建单

| 步骤 | 接口 | 结果 |
|---|---|---|
| 添加仓库 | `POST /api/repositories` | repo #14 `Linjia666/repopilot-phase16-demo`，首次 clone job #25 失败（缺代理），补代理后 sync job #26 `SUCCESS` → snapshot #17，`commit=62aa0c9...`，`file_count=5` |
| 索引 | `POST /api/snapshots/17/index` → index job #19 | `SUCCESS`，`totalFiles=5 parsed=2 symbolCount=9 callEdgeCount=11` |
| 建工单 | `POST /api/tickets` | 工单 #24 `BUG-20261230-0001`，`status=OPEN`，绑定 repo #14/snapshot #17 |

### 7.3 有限模型调用（仅 `glm-4-flash`）

| 阶段 | 上限 | 实际 |
|---|---|---|
| 调查任务 #60 | 1 个任务 | 1 个任务（`glm-4-flash`，19 步 / 7 轮模型调用 / 5 次工具调用，34037ms，`CONCLUDED`） |
| 首版补丁生成 | 1 次 | 1 次（补丁 #21 v1，`glm-4-flash`，5014ms，`FAILED / NO_VALID_EDITS`） |
| 自动修复循环 | 0 轮（不启动） | 0 轮 |
| `glm-4-plus` | 0 | 0 |

- 调查任务 #60：`POST /api/tickets/24/start-investigation` → `INVESTIGATING` → 轮询结束 `WAITING_REVIEW`；报告根因假说「`DiscountCalculator` 的 `discountedTotalCents` 处理满 100 元折扣存在逻辑错误」（`HIGH`），证据 `src/main/java/com/lin/demo/DiscountCalculator.java:13-19`。
- 首版补丁 v1 失败原因（如实记录）：模型提交 1 条编辑，`originalSnippet` 为 `if (totalCents > 10_000) \n        return totalCents * 90 / 100;`（缺少方法体 `{` 且空白/换行与原文不一致），确定性校验拒绝：`originalSnippet 在文件原文中未找到（必须逐字符精确匹配，含缩进）`，`status=FAILED / NO_VALID_EDITS`。按计划不重试模型、不调用 `glm-4-plus`、不启动自动修复循环。

### 7.4 如实标注的 `manual-phase16-demo` 补丁与真实沙箱验证

- 模型首版失败后，按批准的回退方案写入一条**人工构造**补丁：`patch_suggestion` #22，task #60，`version=2`，`model_name=manual-phase16-demo`（前端显示「人工构造（manual-phase16-demo）」），单文件单行修复 `if (totalCents > 10_000)` → `if (totalCents >= 10_000)`，diff 378 字节，`edits_json`/`validation_json` 与内容一致；写入方式为数据库插入（无对应业务 API），diff 先在临时副本 `git apply --check` 通过。
- 真实沙箱验证（`POST /api/investigations/60/patch/validate?version=2`，镜像 `repopilot-sandbox-maven:17`）：

| 验证 id | 结果 | 说明 |
|---|---|---|
| #27 | `DEPENDENCY_UNAVAILABLE`（exit 12，4810ms） | 离线 `/m2` 缺少 `maven-resources-plugin:3.4.0` |
| #28 | `DEPENDENCY_UNAVAILABLE`（exit 12，4162ms） | 宿主机预热缺少容器内 Maven 所需版本 |
| #29 | **`PASSED`（exit 0，17362ms）** | 用同一镜像 `repopilot-sandbox-maven:17` 挂载 `C:\Users\31351\.m2\repository` 联网预热依赖（`maven-resources-plugin:3.4.0`、junit 5.10.2、surefire 3.2.5 等）后，沙箱离线 `git apply` + `mvn -o test` 成功：`Tests run: 5, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS` |

- 测试质量摘要 #16（validation #29）：`reportStatus=AVAILABLE`，`testVerdict=PASSED`，`totalCount=5 passedCount=5 failedCount=0 skippedCount=0`，`coverageStatus=NOT_AVAILABLE`。

### 7.5 G1 → G2 → G3

| 门禁 | 接口 | 结果 |
|---|---|---|
| G1 | `POST /api/tickets/24/confirm-root-cause`（reviewer `phase16-live`） | `FIXING`，`lock_version=3`，审计 `CONFIRM_ROOT_CAUSE` |
| G2 | `POST /api/tickets/24/patch-review` `{"decision":"APPROVED","reviewer":"phase16-live",...}` | review #4 `APPROVED`，绑定 patch #22 v2 / validation #29 / diffHash `961f992103588ae4ae9aff55c07d4294f24f7620b8eaf8bc53873f51b3b7b14e`；工单 `VERIFYING`，`lock_version=4`，审计 `PATCH_APPROVED`、知识草稿 `KNOWLEDGE_DRAFT_CREATED` |
| G3 | `POST /api/tickets/24/patch-delivery` `{"deliveredBy":"phase16-live"}` | delivery #3，`filename=repopilot-ticket-24-patch-v2.patch`，`diffBytes=378`；工单 `RESOLVED`，`lock_version=5`，审计 `PATCH_DELIVERED` |

G4 前 `GET /api/tickets/24/pull-request`：`tokenConfigured=true`、`repositoryAllowed=true`、`eligible=true`、`canCreate=true`、`blockReasons=[]`、`baseCommitSha=62aa0c9...`、`branchNameCandidate=repopilot/ticket-24-patch-v2`。

### 7.6 G4 创建 PR 与 CI 回写

| 步骤 | 接口/动作 | 结果 |
|---|---|---|
| 创建 PR | `POST /api/tickets/24/pull-request` `{"requestedBy":"phase16-live"}` | **`201`**，PR 记录 #1：branch `repopilot/ticket-24-patch-v2`，commit `c5aa86d9636556a5753d151309f07802fcfee765`，`prNumber=1`，`prUrl=https://github.com/Linjia666/repopilot-phase16-demo/pull/1`，`prState=OPEN`，`ciStatus=PENDING`，`ciSummary=PR 已创建，尚未刷新 CI 状态`；审计 #80 `PULL_REQUEST_CREATED`；工单保持 `RESOLVED / lock_version=5` |
| GitHub 核对 | 公开 GitHub API（无凭据读） | PR #1 `open`，标题 `fix: apply RepoPilot approved patch v2 (BUG-20261230-0001)`，head `repopilot/ticket-24-patch-v2@c5aa86d96365`，base `main`，`mergeable=true`；文件仅 `src/main/java/com/lin/demo/DiscountCalculator.java`（+1 −1） |
| CI 运行 | GitHub Actions run `52758882849`（`pull_request`） | 15:22:32Z 触发，约 22s 后 `completed / success` |
| 刷新 #1 | `POST /api/tickets/24/pull-request/refresh` `{"requestedBy":"phase16-live"}` | `ciStatus=SUCCESS`，`ciSummary=全部 1 项检查通过`，`ciCheckedAt=2026-12-30T21:23:14`；审计 #81 `PULL_REQUEST_STATUS_CHANGED`（`PENDING→SUCCESS`，含 `headSha=c5aa86d...`） |
| 刷新 #2 | 同上 | 返回 `SUCCESS`，`ciCheckedAt` 更新为 `21:23:16`，**无新增审计**（状态未变化） |
| 幂等创建 | 再次 `POST /api/tickets/24/pull-request` | **`200`**，同一条 PR 记录，不调 GitHub/JGit、不新增审计（`PULL_REQUEST_CREATED` 仍 1 条、`STATUS_CHANGED` 仍 1 条） |
| 无 token 幂等 | 重启去掉 token 后再次 `POST` 创建 | 仍 `200` 返回已有记录（幂等路径不触发 token 门禁）；`refresh` 则 `503`（见 §8） |

### 7.7 PR 正文与审计摘录

- 审计 #80 `PULL_REQUEST_CREATED`：`deliveryId=3, reviewId=4, patchSuggestionId=22, patchVersion=2, patchValidationId=29, diffHash=961f...7b14e, repositoryId=14, branchName=repopilot/ticket-24-patch-v2, baseBranch=main, baseCommitSha=62aa0c9..., commitSha=c5aa86d..., prNumber=1, prUrl=https://github.com/Linjia666/repopilot-phase16-demo/pull/1, prState=OPEN, ciStatus=PENDING`。
- 审计 #81 `PULL_REQUEST_STATUS_CHANGED`：`prStateFrom=OPEN, prStateTo=OPEN, ciStatusFrom=PENDING, ciStatusTo=SUCCESS, ciSummary=全部 1 项检查通过, headSha=c5aa86d...`。
- 工单 #24 审计顺序（只追加）：`CONFIRM_ROOT_CAUSE` → `PATCH_APPROVED` → `PATCH_DELIVERED` → `KNOWLEDGE_DRAFT_CREATED` → `PULL_REQUEST_CREATED` → `PULL_REQUEST_STATUS_CHANGED`。`ticket_pull_request` 仅 1 行，工单状态始终 `RESOLVED`、`lock_version` 始终 5。

## 8. 负向与边界实测

| 场景 | 方式 | 实测结果 |
|---|---|---|
| 409 资格不符（非 RESOLVED） | 实机 `POST /api/tickets/23/pull-request`（FIXING）、`/api/tickets/22/pull-request`（WAITING_REVIEW） | `409 PULL_REQUEST_NOT_ELIGIBLE`：「工单尚未 RESOLVED（当前：FIXING/WAITING_REVIEW），须先完成 G2 批准与 G3 交付」；无落库/无审计 |
| 404 刷新无记录 | 实机 `POST /api/tickets/23/pull-request/refresh` | `404 PULL_REQUEST_NOT_FOUND`：「该工单尚未创建 PR，无法刷新 CI 状态」 |
| 403 仓库不在白名单 | 实机 `POST /api/tickets/7/pull-request`（旧工单 #7 已 `RESOLVED` 且有 G3 交付，仓库 `fixture/mall-pay`） | `403 PULL_REQUEST_REPO_NOT_ALLOWED`：「目标仓库 fixture/mall-pay 不在白名单 REPOPILOT_PR_ALLOWED_REPOS 中或不是 GitHub 仓库，拒绝写操作」；无落库/无审计 |
| 409 远端分支已存在 | 实机：构造只读夹具工单 #25（复用 task #60 / patch #22 / validation #29 / 同一 RESOLVED 交付绑定），经 GitHub API 预建远端分支 `repopilot/ticket-25-patch-v2`，`POST /api/tickets/25/pull-request` | `409 PULL_REQUEST_BRANCH_EXISTS`：「远端分支已存在：repopilot/ticket-25-patch-v2，拒绝覆盖（不会强制推送）」，同时前端弹窗内展示该错误+重试（截图 90）；未创建 PR/审计；验证后已删除临时远端分支与夹具工单 #25 行 |
| 503 token 未配置 | 实机：停掉后端并以**不含** `REPOPILOT_GITHUB_TOKEN` 的环境重启（保留白名单与代理） | `GET /api/tickets/24/pull-request` → `tokenConfigured=false`；`POST /api/tickets/25/pull-request` → `503 PULL_REQUEST_TOKEN_NOT_CONFIGURED`「未配置 REPOPILOT_GITHUB_TOKEN，拒绝创建 PR（不降级、不伪造成功）」；`POST /api/tickets/24/pull-request/refresh` → `503 PULL_REQUEST_TOKEN_NOT_CONFIGURED`「未配置 REPOPILOT_GITHUB_TOKEN，无法刷新 PR / CI 状态」；前端刷新 CI 显示错误 Alert + 重试（截图 95） |
| 幂等（无 token） | 实机：无 token 后端下 `POST /api/tickets/24/pull-request` | `200` 返回已有 PR 记录，不调 GitHub/JGit、不写审计（验证幂等在 token 校验之前生效） |
| 后端不可达 | 实机：停止后端后在已打开页面点击 G4 卡片「刷新」 | 前端显示「加载 Pull Request 与 CI 信息失败：SERVER_UNAVAILABLE - 无法连接后端服务，请确认后端已启动（http://localhost:8083）」+「重试」，保留上次成功数据不伪造空态（截图 96） |
| 补丁应用冲突 / 空变更 `409 PULL_REQUEST_PATCH_CONFLICT` | **仅单元测试**（`PullRequestGitServiceTest`/`TicketPullRequestServiceTest`） | 未实机：合法流程下补丁先经真实沙箱在同一不可变快照 `PASSED`，G4 又校验交付/审核/验证三元组与 diff 哈希一致，`PullRequestGitService` 在快照临时克隆的同一基线 commit 上应用；要实机触发冲突只能伪造 `PASSED` 验证或篡改快照工作区，违反「未实测不标通过 / 不伪造」纪律，因此如实标注为单测覆盖 |
| push 失败 `502 PULL_REQUEST_PUSH_FAILED`、GitHub 创建 PR 失败回滚删分支、事务写库失败补偿关 PR+删分支、并发唯一键 `409 PULL_REQUEST_CONFLICT`、提交后视图渲染失败不回滚 | **仅单元测试** | 未实机注入故障（无受控故障注入端点），如实标注 |

## 9. 截图 89–96

| 截图 | 内容 |
|---|---|
| `89-ticket25-pr-confirm-dialog.png` | 二次确认弹窗：目标仓库 `Linjia666/repopilot-phase16-demo`、基线 `main@62aa0c9f...`（完整 SHA）、新分支 `repopilot/ticket-25-patch-v2`、触发人 `phase16-live` 与风险提示（负向夹具工单 #25 复用同一已批准补丁，用于展示弹窗与 409 同名分支） |
| `90-ticket25-pr-branch-exists-409.png` | 提交创建后弹窗内红色错误：`PULL_REQUEST_BRANCH_EXISTS - 远端分支已存在：repopilot/ticket-25-patch-v2，拒绝覆盖（不会强制推送）` + 重试，顶部 ElMessage 提示 |
| `91-ticket24-pr-ci-success.png` | 工单 #24 最终 G4 面板：`RESOLVED`、交付 #3 / 审核 #4 / 补丁 #22 v2 / 验证 PASSED #29、PR #1 链接、`OPEN`、`CI SUCCESS`（全部 1 项检查通过）、分支/commit `c5aa86d96365`、基线、diff 哈希、创建人；下方补丁区可见「人工构造（manual-phase16-demo）」标注 |
| `92-ticket24-pr-audit.png` | 审计日志：`PULL_REQUEST_CREATED` 与 `PULL_REQUEST_STATUS_CHANGED` 两行及操作者 `HUMAN / phase16-live` |
| `93-ticket23-pr-not-eligible-409.png` | 工单 #23（FIXING）G4 卡片「不可创建」及原因（尚未 RESOLVED、未确认 G3 交付等） |
| `94-ticket7-pr-repo-not-allowed-403.png` | 旧工单 #7（RESOLVED 但有交付）G4 卡片提示目标仓库 `fixture/mall-pay` 不在白名单/非 GitHub 仓库，Token 已配置、白名单不允许 |
| `95-ticket24-ci-refresh-token-missing-503.png` | 无 token 重启后：顶部 Token「未配置」，点击「刷新 CI 状态」显示 `刷新 CI 状态失败（保留上次状态）：PULL_REQUEST_TOKEN_NOT_CONFIGURED - 未配置 REPOPILOT_GITHUB_TOKEN，无法刷新 PR / CI 状态` + 重试，原 PR/CI 数据保留 |
| `96-ticket24-pr-backend-unreachable.png` | 停止后端后点击刷新：G4 卡片顶部错误 Alert `加载 Pull Request 与 CI 信息失败：SERVER_UNAVAILABLE - 无法连接后端服务，请确认后端已启动（http://localhost:8083）` + 重试，保留上次 `SUCCESS` 数据 |

## 10. 未实测与已知限制（如实列出）

1. **补丁冲突 409、push 失败 502、GitHub 创建 PR 失败回滚、DB 失败补偿、并发冲突 409、提交后视图失败不回滚**：仅单元测试覆盖，未实机注入故障（原因见 §8）。
2. **不做自动合并**：PR #1 保持 `OPEN`，需人工在 GitHub 审核合并；G4 不修改工单状态与 `lock_version`。
3. **CI 状态不做 webhook、不做后台轮询**：仅人工刷新或页面加载时 `PENDING` 且已填本地操作者时自动刷新一次；`ciStatus` 依赖 GitHub check-runs/combined status 当前值，历史多次运行只取聚合结论。
4. **生产恢复确认**：第 16 期规划中的生产恢复确认仍未实现，本期只交付 PR 创建与 CI 状态回写。
5. **`repopilot.github.token` 不参与 G4**：G4 token 仅来自进程环境变量 `REPOPILOT_GITHUB_TOKEN`，避免配置文件泄漏。
6. 演示环境首次克隆因缺少代理环境变量失败一次（clone job #25），补齐 `REPOPILOT_PROXY_*` 后成功；沙箱离线依赖需预热（validation #27/#28 `DEPENDENCY_UNAVAILABLE`，预热后 #29 `PASSED`），均如实记录。
7. 本期改动仍在工作树未提交，仓库 GitHub Actions 未对本轮改动运行；已推送基线 `aa15e3e` 的 run `52665020139` 为双绿。根 `README.md` 已同步第 16 期状态与流程图；`docs/README-full.md` 作为 RP-104 前的冻结存档保持不变。
