# 第 8 期（影响范围分析）实机验收、双轴评审与未实测清单

日期：2026-12-24（实机验收）；2026-12-25（code-review 修复、最终测试/构建与实机冒烟复验）  
基线：`a69a5f0682e3949f3ca4ea2a001b2509a57f0e40`（第 7 期）；本期未做任何 git 写操作，HEAD 保持 `a69a5f0`。  
范围：`impact_analysis` / `impact_item` 两张新表；确定性静态影响分析（仅 `RESOLVED` 调用边、模块/资产映射、代码关联命中、测试/配置路径匹配，每条附证据位置或业务引用）；可选异步 LLM 推断（单独标注 `LLM_INFERENCE`、无 key `SKIPPED_NO_LLM` 不伪造、校验/脱敏/丢弃伪造引用并记 note）；人工确认推断（`HUMAN_CONFIRMED` + 确认人 + 只追加审计）；工单详情双分区前端（静态事实 / 模型推断、轮询、错误态）。

> 密钥说明：`MYSQL_ROOT_PASSWORD`、`BIGMODEL_API_KEY` 仅通过进程环境注入，不写入项目文件；无 key 验证使用 `env -u BIGMODEL_API_KEY` 启动的独立后端进程。本文与所有日志均不记录真实密码或 key。LLM 仅以默认 `glm-4-flash` 发起 1 次真实推断调用（未调用 `glm-4-plus`）。

---

## 1. 实机环境与夹具

| 项 | 值 |
|---|---|
| 后端 | `java -jar target/repopilot-0.0.1-SNAPSHOT.jar`，端口 8083；无 key 阶段以 `env -u BIGMODEL_API_KEY` 启动，LLM 阶段以进程环境注入的 `BIGMODEL_API_KEY` 启动 |
| 前端 | Vite dev server，端口 5174（`/api` 代理到 8083） |
| 浏览器 | Chrome headless，调试端口 9223；截图脚本 `target/scratch/cdp-shot2.mjs`（导航+动作）与 `target/scratch/cdp-actions-shot.mjs`（不导航，驱动已加载页面） |
| 夹具仓库 | 本地独立 git 仓库 `target/scratch/phase6-payment-demo`（`fixture/mall-pay`，HEAD `560cb84e…`），工作区 `git status --porcelain` 0 行 |
| 数据库记录 | `repository` id=13、`repository_snapshot` id=11（commit `560cb84eb0c9367d9098e9f04d3a5ac3a2d9f51f`）、`index_job` id=12 `SUCCESS`；业务模块 3「支付回调」（已关联工单 1，4 资产，3 条代码关联：`notify` / `handle` `FOUND`、`missingMethod` `NOT_FOUND`）、模块 4「支付订单」（1 资产，代码关联 `PayCallbackService.handle` `FOUND`） |
| 工单 | id=1 `BUG-20261224-0001`，操作前 `FIXING / lockVersion=3`，原审计 7 行；操作者 `taylor` |
| 演示脚本 | `target/scratch/phase8-demo.mjs`（`static` / `inference` / `confirm` 三步）、`target/scratch/Phase8Verify.java`（数据库直查，`mysql-connector-j-9.4.0.jar`） |

夹具快照文件：`PayNotifyController.java`（`notify` 16 行，17 行调用 `callbackService.handle`）、`PayCallbackService.java`（`handle` 15 行，17 行调用 `accountService.credit`）、`PayAccountService.java`（`credit` 7 行）、`pom.xml`；无测试文件。

---

## 2. 实机原始结果

### 2.1 静态事实生成（`POST /api/tickets/1/impact-analysis`）

- 生成前 `GET /api/tickets/1/impact-analysis` → `404 IMPACT_ANALYSIS_NOT_FOUND`（`p8-latest-before.json`）。
- 缺请求体 `{}` → `400 INVALID_PARAMETER`（`p8-neg-generate-no-operator.json`）。
- `{"operator":"taylor"}` → `201 OK`（`p8-generate-static.json`）：`id=1, ticketId=1, repositoryId=13, baseSnapshotId=11, baseSnapshotCommitSha=560cb84e…, baseIndexJobId=12, generatedBy=taylor, inferenceStatus=NOT_REQUESTED, staticCount=10, inferenceCount=0, confirmedCount=0`，10 条全部 `STATIC_FACT`。
- 类别分布：`MODULE=2, API=2, DATA_TABLE=1, PROCESS=1, DOC_LINK=1, UPSTREAM=1, DOWNSTREAM=1, CONFIG_FILE=1`，`TEST_FILE=0`（夹具无测试文件）。

| # | 类别 | 标题 | 证据 / 引用 | 相关 | 关键 detail |
|---|---|---|---|---|---|
| 1 | MODULE | 支付回调 | `PayNotifyController.java:16-18`，job 12 | 模块 3 | 工单关联业务模块：处理支付渠道异步回调并驱动订单与账户入账（第二轮更新）（负责人：payment-team） |
| 2 | MODULE | 支付订单 | `PayCallbackService.java:15-19`，job 12 | 模块 4 | 代码关联命中受影响符号：`com.mall.pay.service.PayCallbackService.handle` |
| 3 | API | 支付回调通知接口 | `PayNotifyController.java:16-18`，job 12 | 模块 3 / 资产 9 | 所属模块：支付回调；标识：`POST /api/pay/notify`；说明：参数 notifyId/orderId/amount，返回 SUCCESS |
| 4 | DATA_TABLE | pay_order | `PayNotifyController.java:16-18`，job 12 | 模块 3 / 资产 10 | 所属模块：支付回调；标识：pay_order；说明：支付订单表 |
| 5 | PROCESS | 支付回调处理流程 | `PayNotifyController.java:16-18`，job 12 | 模块 3 / 资产 11 | 所属模块：支付回调；说明：验签 → 幂等校验 → 更新订单 → 账户入账 → 返回 SUCCESS |
| 6 | DOC_LINK | 支付回调接入文档 | `PayNotifyController.java:16-18`，job 12 | 模块 3 / 资产 12 | 所属模块：支付回调；链接：`https://example.com/docs/pay/notify` |
| 7 | API | 订单查询接口 | `PayCallbackService.java:15-19`，job 12 | 模块 4 / 资产 13 | 所属模块：支付订单；标识：`GET /api/pay/order/{orderId}`；说明：查询支付订单状态（含渠道流水号） |
| 8 | UPSTREAM | `com.mall.pay.controller.PayNotifyController.notify` | `PayNotifyController.java:17`，job 12 | - | notify → handle（上游第 1 层） |
| 9 | DOWNSTREAM | `com.mall.pay.service.PayAccountService.credit` | `PayCallbackService.java:17`，job 12 | - | handle → credit（下游第 1 层） |
| 10 | CONFIG_FILE | pom.xml | `pom.xml:1`，job 12 | - | 构建配置文件（仅记录路径，未读取内容） |

- 断言脚本逐项通过：上游 `PayNotifyController.notify`（证据 `PayNotifyController.java:17`，job 12，detail 含 `PayCallbackService.handle` 与「上游第 1 层」）、下游 `PayAccountService.credit`（证据 `PayCallbackService.java:17`，job 12，detail 含「下游第 1 层」）、支付回调模块（工单关联，含负责人）与支付订单模块（代码关联命中 `handle`）、5 个资产、`pom.xml`、无 `TEST_FILE`、全部 `STATIC_FACT`。
- 唯一脚本断言失败为 `skipped message` 字段名写错（检查了 `inferenceErrorMessage`，实际实现把跳过说明写在 `inferenceNote`，见 2.2）；修正脚本断言字段后核对既有响应 JSON 通过（`p8-inference-nokey.json`），未改动业务代码。
- 工单状态不变：生成后 `GET /api/tickets/1`（`p8-ticket-after.json`）`FIXING / lockVersion=3`；审计新增 1 行（`p8-audits-new-static.json`）：`IMPACT_ANALYSIS_GENERATED`, `entity_type=IMPACT_ANALYSIS`, `entity_id=1`, `FIXING→FIXING`, `HUMAN/taylor`, `detail={"analysisId":1,"baseSnapshotId":11,"baseIndexJobId":12,"staticCount":10,"inferenceStatus":"NOT_REQUESTED"}`。

### 2.2 无模型配置（`env -u BIGMODEL_API_KEY` 后端）

`POST /api/impact-analyses/1/inference {"operator":"taylor"}` → **HTTP 200**（`p8-inference-nokey.json`）：

- `inferenceStatus=SKIPPED_NO_LLM`、`modelName=glm-4-flash`、`inferenceErrorCode=null`、`inferenceErrorMessage=null`、`inferenceGeneratedAt=null`；
- `inferenceNote=未配置 BIGMODEL_API_KEY，未调用模型，未生成任何推断项；静态事实保持不变`；
- `staticCount=10, inferenceCount=0`，条目仍只有 10 条 `STATIC_FACT`，无任何伪造推断项；随后 `GET` 仍为 `SKIPPED_NO_LLM`（`p8-latest-after-nokey.json`）。

### 2.3 真实模型推断（含 `BIGMODEL_API_KEY` 后端，默认 `glm-4-flash`）

- `POST /api/impact-analyses/1/inference {"operator":"taylor"}` → **202**（`p8-inference-request.json`），立即状态 `PENDING`、`modelName=glm-4-flash`；随后重复请求 → **202**（`p8-inference-request-again.json`，幂等不入队）。
- 轮询（2s，共约 18s）至终态 **`READY`**（`p8-inference-final.json`）：`inferenceGeneratedAt=2026-12-24T23:51:25`、`modelName=glm-4-flash`、`inferenceErrorCode=null`、`inferenceErrorMessage=null`、`inferenceNote=null`、`inferenceCount=8`，静态事实仍为 10 条且 id/内容不变（`STATIC=10 INFERENCE=8 CONFIRMED=0`）。
- 8 条 `LLM_INFERENCE`（id 11–18；真实模型未输出 `filePath`，故引用位置为空，未伪造）：

| id | 类别 | 标题 | detail（节选） |
|---|---|---|---|
| 11 | UPSTREAM | PayNotifyController.notify 调用 PayCallbackService.handle | 可能存在逻辑错误，影响 handle 的执行结果 |
| 12 | DOWNSTREAM | PayCallbackService.handle 调用 PayAccountService.credit | 调用可能存在异常处理不足，导致账户入账失败 |
| 13 | PROCESS | 支付回调处理流程中验签环节 | 验签环节可能存在安全漏洞，导致支付回调被恶意篡改 |
| 14 | API | 支付回调通知接口参数验证 | `POST /api/pay/notify` 接口可能存在参数验证不严，导致注入攻击风险 |
| 15 | DATA_TABLE | 支付订单表数据一致性 | pay_order 表数据更新可能存在不一致性 |
| 16 | MODULE | 支付回调模块依赖性 | 依赖多个组件，可能存在版本兼容性问题 |
| 17 | DOC_LINK | 支付回调接入文档更新 | 文档可能未及时更新，导致接入方使用错误信息 |
| 18 | CONFIG_FILE | pom.xml 配置文件依赖关系 | pom.xml 中可能存在依赖关系配置错误，影响构建过程 |

- `inferenceStatus` 断言：请求瞬间 `PENDING/GENERATING`、终态 `READY`；重复请求幂等 `202`；静态事实 id 与内容完全保留。

### 2.4 人工确认推断（`POST /api/impact-analyses/1/items/11/confirm`）

- `{"operator":"taylor"}` → **200**（`p8-confirm-inference-item.json`）：id=11 条目 `itemStatus=HUMAN_CONFIRMED`、`confirmedBy=taylor`、`confirmedAt=2026-12-24T23:51:52`；计数 `static:10 / inference:8 / confirmed:1`（`inferenceCount` 仍包含已确认项）；`inferenceStatus` 仍 `READY`；其余 7 条仍 `LLM_INFERENCE`。
- 重复确认 → **200** 幂等（`p8-confirm-inference-item-again.json`），不新增审计。
- 工单仍 `FIXING / lockVersion=3`（`p8-ticket-after-confirm.json`）；审计新增恰 1 行（`p8-audits-new-confirm.json`）：`IMPACT_INFERENCE_CONFIRMED`, `entity_type=IMPACT_ITEM`, `entity_id=11`, `FIXING→FIXING`, `HUMAN/taylor`, `detail={"analysisId":1,"itemId":11,"category":"UPSTREAM","title":"PayNotifyController.notify 调用 PayCallbackService.handle"}`；重复确认未产生第 2 行。

### 2.5 负向路径

| 请求 | 结果 | 原始文件 |
|---|---|---|
| `POST /api/tickets/1/impact-analysis` `{}` | `400 INVALID_PARAMETER` | `p8-neg-generate-no-operator.json` |
| `POST /api/impact-analyses/1/inference` `{}` | `400 INVALID_PARAMETER` | `p8-neg-inference-no-operator.json` |
| `POST /api/impact-analyses/1/items/1/confirm` `{}` | `400 INVALID_PARAMETER` | `p8-neg-confirm-no-operator.json` |
| `GET /api/impact-analyses/999999` | `404 IMPACT_ANALYSIS_NOT_FOUND` | `p8-neg-analysis-not-found.json` |
| `POST /api/impact-analyses/999999/inference` | `404 IMPACT_ANALYSIS_NOT_FOUND` | `p8-neg-inference-analysis-not-found.json` |
| `GET /api/tickets/999999/impact-analysis` | `404 TICKET_NOT_FOUND` | `p8-neg-ticket-not-found.json` |
| `POST /api/impact-analyses/1/items/1/confirm {"operator":"taylor"}`（静态项） | `409 IMPACT_ITEM_NOT_CONFIRMABLE` | `p8-neg-confirm-static.json` |
| `POST /api/impact-analyses/1/items/999999/confirm {"operator":"taylor"}` | `404 IMPACT_ITEM_NOT_FOUND` | `p8-neg-confirm-item-not-found.json` |

### 2.6 数据库直查（`Phase8Verify.java`，`target/scratch/p8-db-verify.log`）

- 表计数：`impact_analysis=1`、`impact_item=18`。
- `impact_analysis`：`id=1, ticket=1, repo=13, baseSnap=11, baseJob=12, generatedBy=taylor, status=READY, model=glm-4-flash, errCode=null, errMsg=null, note=null, generatedAt=2026-12-24T23:51:25, static=10, inference=8, confirmed=1, createdAt=2026-12-24T23:49:40, updatedAt=2026-12-24T23:51:52`。
- `impact_item`：10 条 `STATIC_FACT`（证据文件/起止行/job 12 与 2.1 一致；模块/资产引用 id 正确）+ 7 条 `LLM_INFERENCE` + 1 条 `HUMAN_CONFIRMED`（id=11，`confirmedBy=taylor`, `confirmedAt=2026-12-24T23:51:52`）。
- `ticket_audit` 本期新增：id=12 `IMPACT_ANALYSIS_GENERATED`（entity `IMPACT_ANALYSIS`/1，`FIXING→FIXING`，`HUMAN/taylor`）、id=13 `IMPACT_INFERENCE_CONFIRMED`（entity `IMPACT_ITEM`/11，`FIXING→FIXING`，`HUMAN/taylor`）；工单 1 审计总数 7→9。
- `bug_ticket` id=1：`status=FIXING, lock_version=3`（未变）。
- 合成假密钥明文（`ABCDEF1234567890`）命中：`analysis=0, item=0, audit=0`；后端日志未出现 `BIGMODEL_API_KEY` 字面量（`grep` 计数 0），也未打印 `MYSQL_ROOT_PASSWORD`。

### 2.7 前端页面与截图（真实页面渲染）

| 截图 | 页面状态与实测内容 |
|---|---|
| `docs/screenshots/29-ticket-impact-static.png` | 工单 1 详情滚动到「影响范围分析」卡片：标题「（静态事实 10 · 模型推断 0）」、基准快照 #11（`560cb84e…`）/索引 job 12/生成人 taylor；静态事实 10 行（2 模块、2 API、1 数据表、1 流程、1 文档链接、上游、下游、pom.xml），每行证据 `file:行` + `索引 job 12`；推断区显示 `SKIPPED_NO_LLM`（未配置模型）提示与空表，无错误 Alert |
| `docs/screenshots/30-ticket-impact-inference.png` | 模型推断 `READY`：`推断已生成`、`glm-4-flash`、生成时间 `2026-12-24T23:51:25`、推断项 8 · 已确认 0；8 行 `LLM_INFERENCE`（标签「模型推断」）与每行「确认为事实」按钮；静态事实保持 10 条不变 |
| `docs/screenshots/31-ticket-impact-confirmed.png` | 首条 `人工已确认` + `确认人 taylor · 2026-12-24T23:51:52`、操作列「无需确认」；其余 7 条仍「模型推断」；页面内审计日志（9 行）首行可见 `IMPACT_INFERENCE_CONFIRMED` / `FIXING→FIXING` / `HUMAN/taylor` |
| `docs/screenshots/32-ticket-impact-backend-unreachable.png` | 页面已加载后停止后端并点击影响分析卡片「刷新」：卡片显示红色 `加载影响分析失败：SERVER_UNAVAILABLE - 无法连接后端服务，请确认后端已启动（http://localhost:8083）` + 「重试」；未渲染任何空表格或“尚未生成影响分析”占位（未冒充空数据）；其他区块保留已加载内容 |

截图验证方式：`cdp-shot2.mjs` / `cdp-actions-shot.mjs` 在页面内 `Runtime.evaluate` 断言关键文本与行数（见 `p8-shot29.log`–`p8-shot32.log`），并用图像查看逐张核对；`rows=10`（静态表）与 `hasLlmInferenceCount=8`、`confirmButtons=7`、`retryButtons=1` 等与预期一致。

### 2.8 前端口禁/构建与自动测试

- 前端构建（评审修复后最终）：`cd frontend && npm run build` → `vue-tsc --noEmit && vite build` 通过，`✓ 1657 modules transformed`、`✓ built in 13.80s`（仅既有 chunk >500 kB 提示；日志 `target/scratch/frontend-build-phase8.log`）。
- 后端测试：见 §3。

### 2.9 code-review 修复后实机冒烟（最终构建）

- 最终 `target/repopilot-0.0.1-SNAPSHOT.jar`（含只读事务、敏感文件拒绝、下游测试调用方补采、确认/推断 active 校验、有效项上限累计等修复）以 `env -u BIGMODEL_API_KEY` 启动（日志 `target/scratch/backend-phase8-postfix-smoke.log`），运行 `target/scratch/p8-smoke.mjs`（日志 `target/scratch/p8-smoke-step.log`，原始响应 `target/scratch/p8-smoke-*.json`）：
  - `POST /api/tickets/1/impact-analysis {"operator":"taylor"}` → `201 OK`，生成 `analysis id=2`：`baseSnapshotId=11, baseIndexJobId=12, staticCount=10`，10 条全部 `STATIC_FACT`，类别分布仍为 `MODULE=2, API=2, DATA_TABLE=1, PROCESS=1, DOC_LINK=1, UPSTREAM=1, DOWNSTREAM=1, CONFIG_FILE=1, TEST_FILE=0`；上游 `PayNotifyController.notify`（`PayNotifyController.java:17`，job 12）、下游 `PayAccountService.credit`（`PayCallbackService.java:17`，job 12）、模块「支付回调」「支付订单」、5 资产、`pom.xml` 均与 2.1 一致。
  - `POST /api/impact-analyses/2/inference {"operator":"taylor"}` → `200`，`SKIPPED_NO_LLM`、`modelName=glm-4-flash`、`inferenceCount=0`、`inferenceNote` 含「未配置 BIGMODEL_API_KEY」、静态事实仍 10 条；工单 1 仍 `FIXING / lockVersion=3`。`FAILURES=0`、`POSTFIX_SMOKE_OK`。
- 冒烟写入的 `analysis id=2`、10 条静态项与新增审计随后通过 `target/scratch/Phase8DbSnapshot.java` 从冒烟前快照恢复：`Phase8Verify` 复核（`target/scratch/p8-db-verify-after-smoke.log`）恢复为 `impact_analysis=1`（id=1 `READY/glm-4-flash/static=10/inference=8/confirmed=1`）、`impact_item=18`（10 `STATIC_FACT` + 7 `LLM_INFERENCE` + 1 `HUMAN_CONFIRMED`）、工单 1 审计 9 行、`FIXING/lockVersion=3`、假密钥命中 0，与 2.6 与截图 29–32 对应状态完全一致。冒烟日志未出现 `BIGMODEL_API_KEY` 字面量或假密钥明文。

---

## 3. 自动化验证

- 最终全量 `./mvnw -o test`（评审修复后）：**342/342** 通过（`Tests run: 342, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS`，`Total time: 01:04 min`；含需 MySQL 的 `RepoPilotApplicationTests`；日志 `target/scratch/mvn-test-phase8.log`）。
- 较第 7 期 296 增加 46 个测试：`ImpactStaticAnalyzerTest` 13、`ImpactInferenceServiceTest` 17、`ImpactAnalysisServiceTest` 10、`ImpactAnalysisControllerTest` 5、`StartupRecoveryTest` 1。其中评审修复新增 7 个用例（只读事务、删除工单仍 404、下游测试调用方、敏感文件引用丢弃、第 10 条后有效项补足、重启恢复调用与 SQL 契约），并扩展无 key 不覆盖 `READY/PENDING/GENERATING` 断言。
- 评审修复前基线：`target/scratch/mvn-test-phase8-pre-review.log` 335/335 通过（`Total time: 55.988 s`）；`target/scratch/mvn-test-phase8-initial.log` 为开发期首轮 335/335（`Total time: 36.865 s`）。
- 最终打包：`./mvnw -o -DskipTests package` → `BUILD SUCCESS`（日志 `target/scratch/mvn-package-phase8.log`；`target/repopilot-0.0.1-SNAPSHOT.jar` 用于 2.9 冒烟）。
- 前端构建（评审修复后最终）：`vue-tsc --noEmit && vite build` 通过（`✓ 1657 modules transformed`、`✓ built in 13.80s`；日志 `target/scratch/frontend-build-phase8.log`）。
- 实机脚本：`target/scratch/p8-static-step.log`（静态 + 无 key + 负向；1 条脚本字段名断言失误已修正并针对响应复核）、`p8-inference-step.log`（真实推断）、`p8-confirm-step.log`（确认/幂等）、`p8-db-verify.log`（数据库直查）、`p8-smoke-step.log`（修复后最终构建冒烟）。

---

## 4. 技能加载记录（mattpocock 系列）

- `setup-mattpocock-skills`：前序阶段已核对，仓库已有 `CLAUDE.md` 与 `docs/agents/{domain,issue-tracker,triage-labels}.md`；本轮未重复执行 setup。
- `code-review`：已加载并执行双轴评审（基线 `a69a5f0`，规格 `target/scratch/phase8-spec.md`，两个独立子代理分别执行 Standards 与 Spec 轴，只读评审）；结论与修复见 §5。
- `diagnosing-bugs`：本轮未加载（单元测试开发期的 6 个失败均为 Mock/断言与实现字段不匹配，直接按堆栈定位修正，未进入需要该技能的疑难排障流程）。

---

## 5. code-review 双轴（Standards + Spec）结论与修复情况

评审方式：加载 `code-review` 技能，固定点 `a69a5f0`，规格 `target/scratch/phase8-spec.md`，两名独立子代理分别执行 Standards 轴与 Spec 轴只读评审；由主代理逐条复核、修复并重跑测试/构建/实机冒烟。结论：**Standards 1 项 HARD + 12 组判定项；Spec 轴 Missing 1 / Partial 1 / Scope creep 1 / Wrong 4**。全部 HARD 与 Wrong 已修复并补测，Scope creep 已收敛，Partial 已补测，Missing 已补文档；其余判定项按下表记录决定。

### 5.1 Standards 轴

**HARD（已修）**

| # | 问题 | 修复 | 验证 |
|---|---|---|---|
| H1 | `generateStatic` 在事务外调用 `staticAnalyzer.analyze`，数十次 mapper 读取各自自动提交，不能保证 `indexed_file`/`code_symbol`/`call_edge` 来自同一一致性快照，且与 `IndexPersistenceService.switchIndex` 并发删除旧子行时可能产出缺项 | `ImpactAnalysisService` 新增 `readOnlyTransactionTemplate`（`setReadOnly(true)`）；`generateStatic` 将 `ticketService.requireActive`、快照校验、最新 SUCCESS 索引读取与 `staticAnalyzer.analyze` 全部包在同一只读事务内，写入仍在后续读写事务内 | 新增 `generateStaticReadsBaselineInReadOnlyTransactionBeforeWrite`（断言第一事务 readOnly=true、第二事务 false）；最终 342/342 通过；2.9 最终构建实机冒烟生成 10 条静态事实不变 |

**判定项处理决定**

| # | 判定项 | 决定与说明 |
|---|---|---|
| J1 | 推断 `filePath` 仅校验基准索引存在，未排除敏感文件（`SensitiveRules.isSensitive` / `SKIPPED_SENSITIVE`） | **已修**：`ImpactInferenceWorker` 对规范化路径取文件名，命中敏感规则或 `parseStatus=SKIPPED_SENSITIVE` 即丢弃，note 记「引用的文件为敏感文件，不可作为证据，已丢弃」；新增 `workerDropsSensitiveFileReferences` |
| J2 | `runJob` 兜底 `catch` 直接打印 `e.getMessage()` 未脱敏 | **已修**：日志改用 `safeError(e)`（`llmClient.sanitize` + 单行化） |
| J3 | 前端 `handleGenerateImpact/handleRequestInference/handleConfirmImpactItem` 只判 `unmounted` 未判工单 id 变化，在途响应可能串写新工单 | **已修**：三处捕获发起时 `const id = ticketId.value`，`await` 后判 `unmounted || id !== ticketId.value` 直接返回，`catch` 提示也按当前工单判断 |
| J4 | 确认/推断未校验工单 active（已逻辑删除工单的旧分析仍可确认/请求推断） | **已修**：`confirmInferenceItem` 在条目状态判断前先 `ticketService.requireActive`；新增 `requireActiveAnalysis` 供 `requestInference` 使用；新增 `confirmRejectsDeletedTicketEvenForAlreadyConfirmedItem` 与推断请求删除工单断言 |
| J5 | 未配置 key 返回 200 与既有异步接口失败仍 202 不一致 | **接受**：规格 §5 明确无 key 时返回 200 `SKIPPED_NO_LLM`（未入队、未调用模型），控制器依 `InferenceResult.configured()` 选择 200/202；已在 README/API 文档写明 |
| J6 | 静态事实摘要（模块/资产/证据路径）发送给外部 LLM 与“只展示”口径的张力 | **接受**：规格要求仅发送静态事实摘要、不传原始工单文本/源码；提示词含不可信数据警告；本次实机 8 条推断无一条含密钥或源码内容 |
| J7 | `generateStatic` 未持 `TicketMutationLock`/`RepositoryMutationLock` | **接受并记录**：读取已在只读事务内、基准快照/索引 job 不可变，生成不修改工单状态与 `lock_version`；未引入额外全局锁以避免阻塞状态流转 |
| J8 | `INFERENCE_FAILED/INFERENCE_INVALID` 为裸字符串未入 enum | **接受**：与既有 Patch 作业错误码（`PATCH_FAILED` 等 static final 常量）风格一致，`ErrorCode` 仅登记 HTTP 错误码 |
| J9 | 静态分析各类上限静默截断无 notes | **记录为限制**：上限（深度 3、每方向 100、每符号边 200、访问 500、种子 200、测试/配置各 50）按规格固定，未新增 schema 字段记录截断；见 §6 |
| J10 | 模块/资产草稿无数量上限 | **记录为限制**：随仓库内关联模块/资产数量线性增长，本期不新增加固；见 §6 |
| J11 | 静态事实截断/草稿上限/推断队列容量硬编码 1/1/2（文案写死“队列容量 2”） | **部分接受**：队列容量按规格固定 1/1/2 并在 `AsyncConfig` 显式定义；文案与规格一致；未改 `application.properties`（本期约束） |
| J12 | 坏味道：`CallEdgeMapper` 两段同构 SQL、`traverseUpstream/Downstream` 同构、Vue 证据模板重复、`StaticDraft` 12 参带尾随 null、类别/状态字符串散落、`InferenceResult.configured` 命名、`ResolvedCallEdge.id`/`ImpactSymbol.fileId/kind/name` 未读、测试类名与内容不完全对应 | **记录为后续重构**：不影响行为与验收；其中 `ImpactInferenceServiceTest` 同时覆盖 worker 属沿用既有测试组织方式 |

### 5.2 Spec 轴

| 类型 | 评审发现 | 处理 |
|---|---|---|
| Missing | `docs/evaluation/phase8-impact-analysis.md` 未创建 | **已修**：已创建本文件，包含实机原始结果、测试、双轴结论、未实测清单 |
| Partial | 重启恢复 `PENDING/GENERATING→FAILED` 无测试；无 key 不覆盖仅测 `READY` | **已修**：新增 `StartupRecoveryTest`（断言调用 `failStaleInference("服务重启导致模型推断中断，静态事实保留")` 并保留静态事实语义）与 `ImpactAnalysisMapper.failStaleInference` SQL 注解契约测试（`FAILED`、`INFERENCE_FAILED`、`inference_note = #{message}`、仅 `PENDING/GENERATING`）；`unconfiguredModelDoesNotOverwriteRunningOrReadyAnalysis` 扩展为 `READY/PENDING/GENERATING` 三态断言 |
| Scope creep | `loadAll` 新增 `void loadImpact(silent)`，`INVESTIGATING` 每 2 秒静默轮询会额外触发影响分析 GET | **已修**：`loadAll(silent)` 仅在 `!silent`（显式加载/动作后刷新）时调用 `loadImpact(false)`；推断 `PENDING/GENERATING` 仍由影响分析卡片自己的 2s 定时器轮询 |
| Wrong c1 | `StartupRecovery` 重启中断文案经 `failStaleInference` 只写 `inference_error_message`，`inference_note` 为 NULL，与规格「note『服务重启导致模型推断中断，静态事实保留』」不符 | **已修**：`failStaleInference` SQL 同时写 `inference_error_message = #{message}` 与 `inference_note = #{message}`；单测断言 SQL 含 note 列 |
| Wrong c2 | `TEST_FILE` 的测试调用方只在上游遍历采集，下游到达符号的 RESOLVED 测试调用方被漏报 | **已修**：`traverseDownstream` 对新到达（`emitted`）的下游符号补查 `findResolvedCallers` 并采集测试调用行；新增 `findsTestFileCallingDownstreamReachedSymbol`（证据为测试调用行 25，detail 含「RESOLVED 调用边」）。夹具无测试文件，实机静态事实仍为 10 条 |
| Wrong c3 | `confirmInferenceItem` 在 `requireActive(ticket)` 之前就返回已确认 200 / 静态项 409，工单已删除时状态码不符合规格 | **已修**：`requireAnalysis` → `requireActive(analysis.ticketId)` 提前到条目状态判断之前；新增 `confirmRejectsDeletedTicketEvenForAlreadyConfirmedItem` 覆盖已确认项与静态项均返回 `TICKET_NOT_FOUND`；`requestInference` 同步校验 |
| Wrong c4（低） | `parseAndValidate` 先 `limit=min(size,10)` 只校验前 10 原始项，前 10 含非法项时第 11+ 合法项不会补足 | **已修**：遍历全部输入直至累计 10 条有效项，超出部分记 note「模型返回 N 条推断，已截取前 10 条有效项（其余 X 条已忽略）」；新增 `workerBackfillsValidInferencesBeyondTenthWhenEarlierItemsAreInvalid`，原 12 条合法截断测试仍通过 |

### 5.3 评审修复后复查

- 全量测试 342/342 通过；重新打包成功；前端 `npm run build` 通过（§3）。
- 最终 jar 实机冒烟通过且数据库已恢复到截图对应状态（§2.9）。
- 未修复项均为上表明确“接受/记录”的判定项，无遗留 HARD/Wrong；未引入 `application.properties`/`pom.xml`/`frontend/package.json` 修改，未做 git 写操作。

---

## 6. 未实测清单（单列）

- **推断失败分支**：`FAILED / LLM_ERROR`（模型异常）、`FAILED / INFERENCE_INVALID`（非法 JSON / 全部无效项 / 无有效项）、`FAILED / INFERENCE_FAILED`（队列满拒绝、内部异常、服务重启中断）均为单测/Mock 覆盖，实机仅命中 `SKIPPED_NO_LLM` 与 `READY`。
- **真实模型的引用位置**：本次 `glm-4-flash` 8 条推断均未给 `filePath`，因此“合法 `filePath` + 行范围落库”“伪造路径/越界行号丢弃并写 `inference_note`”“>10 条截断”仅由单测覆盖，未在实机观察到带引用位置的推断项。
- **静态分析未实机触发的分支**：`TEST_FILE` 匹配（夹具无测试文件）、`pom.xml` 之外的配置白名单（夹具仅 `pom.xml`）、无任何可解析代码位置的模块/资产改用 `business_module:{id}` / `business_asset:{id}` 引用（夹具模块均可解析）、非法 `report_json` 或带 `rejectedEvidence` 的最新调查证据、`TICKET_NOT_READY` / `INDEX_NOT_READY` 生成接口错误码、深度 >3 / >100 条 / 上限 50 等边界、多份分析并存时 `latest` 取用。
- **并发/恢复**：确认并发 0 行条件更新幂等、生成与确认对同一工单的锁竞争、`impactExecutor` 队列容量 2 拒绝未实机压测；服务重启将 `PENDING/GENERATING` 标记为 `FAILED` 仅有单测（`StartupRecoveryTest` + Mapper SQL 契约），未在真实重启中制造残留 `PENDING/GENERATING` 任务验证。
- **前端交互路径**：未在浏览器中真实点击「生成影响分析（静态）」「生成模型推断（可选）」「确认为事实」按钮（本轮通过 API 脚本驱动数据后用真实页面渲染截图）；`PENDING/GENERATING` 期间每 2 秒轮询过程未实机观察（推断约 18s 完成，页面刷新直接看到 `READY`）；实际点击仅在截图 32 验证了「刷新」按钮与后端不可达错误态；评审修复新增的在途响应工单切换守卫未做浏览器级复现。未做移动端/多浏览器适配。
- **敏感文件引用拒绝**：`SensitiveRules.isSensitive` / `SKIPPED_SENSITIVE` 丢弃仅单测覆盖，真实模型未输出 `filePath`，未实机触发。
- **规模上限**：静态分析各类截断（深度/每方向/测试/配置/种子）与模块/资产草稿无上限未做大数据量实机测试。
- **模型切换**：按约定未调用 `glm-4-plus`，未测其它模型名或代理路径；未做提示词注入对抗性测试。
- **性能与规模**：静态分析 N+1 查询、大仓库/大业务模块/大会话下的耗时与页面渲染性能未压测；未做多实例并发验证。
- **既有范围外**：Patch 审核/交付、工单 `FIXING` 之后的验证确认流程等不在本期范围。
