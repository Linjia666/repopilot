# Phase 13 验收报告：事件接入中心

> 日期：2026-12-27 · 项目路径 `E:/ai_dmeo/RepoPilot` · 基线 `HEAD e479e32`（Phase 12 已提交，486 测试全绿）
> 本期目标：业务服务异常自动触发工单，不再靠人工建单；事件判定零 LLM，自动工单 `OPEN`，调查显式发起。
> 架构定位：「企业研发故障处理闭环」第 13 期。本期只做事件接入，不提前实现第 14 期运行时证据中心、第 15 期 Patch 修复闭环、第 16 期 PR/CI/生产恢复。

---

## 1. 硬约束对账（逐条）

| 约束 | 实际执行 | 判定 |
|---|---|---|
| 先只读核对 → 清单待确认 → 确认后改文件 | 已完成只读核对并出 9 点清单，用户 9 点全部按推荐 A 批准 | 满足 |
| 不做 RepoPilot git 写操作 | `HEAD` 仍为 `e479e32`，全部为未提交工作树改动；未 commit / 未 push / 未 amend | 满足 |
| 夹具仓库只新增 1 个 commit 不 amend | `85eab4e`（父 `fbb2f22`），独立仓库 `git status --porcelain` 为空 | 满足 |
| 不改 `application.properties` | 未修改（见第 9 节 `git status`） | 满足 |
| 新表只 `CREATE TABLE IF NOT EXISTS`，不 ALTER 旧表 | `schema.sql` 末尾仅追加 `event_service_mapping`、`event_ingest` | 满足 |
| token/密码只注入进程 | `REPOPILOT_INGEST_TOKEN`、`REPOPILOT_INGEST_ENABLED`、`MYSQL_ROOT_PASSWORD` 仅经进程环境注入；日志/源码/配置无原始令牌 | 满足 |
| 事件判定零 LLM | `EventTicketRules` 为纯确定性规则；无 LLM 调用分支 | 满足 |
| 正式 `glm-4-flash` 最多 1 次（硬上限 2） | 当前最终演示 1 次（任务 #55）；含中断尝试任务 #54 共 2 次，未超硬上限；零 `glm-4-plus` | 满足 |
| 不推进 G2/G3；旧工单 #1/#3/#4/#7/#8 不动 | 自动工单 #17 显式调查后 `WAITING_REVIEW`；#8 仍 `FIXING` | 满足 |
| 旧 486 测试零删改 | 531 总测试 = 486 旧 + 45 新增 | 满足 |
| 不跑 `mvn clean`；`-Xmx512m` 且不与前端并行 | 全程 `MAVEN_OPTS=-Xmx512m ./mvnw -o -DargLine="-Xmx512m"`，无 `clean`；前端构建在 Maven 之后串行 | 满足 |
| 事件页按现有前端样式，不做 UI 改版 | 沿用 Element Plus 表格/详情/Alert，未引入新 UI 框架 | 满足 |
| 未实测绝不标通过；manual 构造明示来源 | 未实测项单列第 10 节；服务映射/调查显式发起 operator 记 `event-demo-manual` | 满足 |

### 技能加载记录

| 技能包 | 状态 |
|---|---|
| mattpocock `setup` | 前期已核对，本期不重复加载 |
| `diagnosing-bugs` | 未加载（按「未加载」如实记录） |
| `code-review` | 已加载，交付前执行 Standards + Spec 双轴（第 8 节） |
| `tdd` / `improve-codebase-architecture` | 未加载（按用户禁用清单不启用） |
| `cursor/plugins` | 不启用 |

---

## 2. 实现范围与现场对象

### 2.1 新增表（只追加，不 ALTER）

- `event_service_mapping`：`service_name` 唯一、`repository_id`（FK `RESTRICT`）、`snapshot_id`（FK `SET NULL`）、`enabled`、`created_by/updated_by`。
- `event_ingest`：`event_id` 唯一、`payload_hash`、`error_fingerprint`、`fingerprint_source`（`STACK`/`ANOMALY`）、`merge_key`、`status`、`merge_count`、`primary_event_id`、`ticket_id`、`retry_count`、`last_error_code/message`、脱敏后的 `title/description/stack_log/business_context_json`、`redaction_applied`。
- 索引：`(merge_key, created_at)`、`(service_name, created_at)`、`(error_fingerprint)`、`(status, retry_count, id)`。
- 现场服务映射（人工 API 登记，来源明示）：`id=1 | mall-pay → repository 13 / snapshot 15 | enabled=1 | created_by=event-demo-manual`。

### 2.2 关键代码文件

| 文件 | 职责 |
|---|---|
| `src/main/resources/db/schema.sql` | 追加两张新表 |
| `common/ErrorCode.java` | 新增 `EVENT_AUTH_FAILED(401)`、`EVENT_NOT_FOUND(404)`、`EVENT_SERVICE_MAPPING_NOT_FOUND(404)`、`EVENT_SERVICE_MAPPING_EXISTS(409)`、`EVENT_PAYLOAD_CONFLICT(409)`、`EVENT_NOT_RETRYABLE(409)`、`INGEST_NOT_CONFIGURED(503)` |
| `service/EventIngestAuth.java` | 进程环境变量 `REPOPILOT_INGEST_TOKEN` 常量时间比较；未配置 fail-closed 503 |
| `service/EventTicketRules.java` | 确定性建单/噪音/合并键/指纹（零 LLM） |
| `service/EventIngestService.java` | 接收、规范化脱敏、幂等、5 分钟合并、自动建单、有界重试 |
| `mapper/EventIngestMapper.java` / `EventServiceMappingMapper.java` | 持久化与合并候选查询 |
| `controller/EventController.java` | `POST /api/events`、`GET /api/events`、`GET /api/events/{id}`、`POST /api/events/{id}/retry`、`GET/POST/PUT /api/events/service-mappings` |
| `service/TicketService.java` | 新增 `createTicketFromEvent(...)`，复用内部创建路径，审计 `actor_type=EVENT_INGEST`、`reporter=event-ingest` |
| `frontend/src/views/EventList.vue`、`EventDetail.vue`、`api/events.ts`、`utils/event.ts`、`router/index.ts`、`App.vue`、`api/types.ts` | 事件列表/详情、后端不可达错误 Alert、导航「事件接入」 |

### 2.3 规则摘要（详见 README「事件接入中心（第 13 期）」）

- **幂等**：`payload_hash` 为规范化语义字段 SHA-256（排除 `eventId/occurredAt` 与服务端字段）；同 `event_id` 同哈希 `200 duplicated=true`，异哈希 `409 EVENT_PAYLOAD_CONFLICT`。
- **防风暴**：`merge_key = sha256(serviceName|error_fingerprint)`，5 分钟窗口内命中同服务同指纹的**最早 `TICKET_CREATED` 主事件**，主事件 `merge_count++`，新事件 `MERGED` 指向同一 `primary_event_id` 与 `ticket_id`。
- **指纹**：有堆栈复用 `TicketTextProcessor.fingerprint`（异常类 + 前 3 帧去行号，`STACK`）；无堆栈业务异常用 `sha256(serviceName|errorType)` 类级指纹（`ANOMALY`，排除 `notifyId` 等易变业务 ID，不伪造 Java 栈帧）。
- **建单**：`WARN/INFO`、噪音 `errorType`（`EXPECTED_BUSINESS_REJECTION / HEALTH_CHECK / CLIENT_DISCONNECT`）、`HEALTH/NOISE` → `NO_TICKET_NOISE`；未映射/禁用 → `NO_TICKET_UNMAPPED`；`ERROR/FATAL + EXCEPTION/ANOMALY` 已映射 → `TICKET_CREATED`（`FATAL→P0`、`ERROR→P1`、`ANOMALY→DATA`，工单 `OPEN`）。
- **不丢事件（HTTP + MySQL，无 MQ 取舍）**：事件先事务落库再返回；下游建单失败落 `FAILED` + 脱敏错误码 + `retry_count`，`@Scheduled` 有界重试（上限 3）+ `POST /api/events/{id}/retry`；启动 `@PostConstruct` 将残留 `RECEIVED` 转 `FAILED`。不引入 MQ/新依赖，单实例进程内重试 + 幂等键防止重复建单；突发吞吐受 DB 与单进程约束，非分布式队列。

---

## 3. 实机全链路原始结果（重复回调 → 事件 → 自动工单 → 调查）

### 3.1 现场版本

- RepoPilot 后端：8083，`spring-boot:run`，进程注入 `REPOPILOT_INGEST_TOKEN`。
- 支付示例：8090，独立夹具仓库 HEAD `85eab4e`（父 `fbb2f22`），进程注入 `REPOPILOT_INGEST_ENABLED=true`、`REPOPILOT_INGEST_URL=http://127.0.0.1:8083/api/events`、`REPOPILOT_INGEST_TOKEN`。
- 快照 #15（`85eab4e9d6b086daeab3e4939bb619cf92978cf0`）、索引 job #17、服务映射 `mall-pay → repo 13 / snapshot 15`。
- 原始脚本与输出：`target/scratch/p13-live-flow-v2.mjs`、`target/scratch/p13-live-flow-v2.json`；支付日志 `target/scratch/p13-payment-8090-live.log`。

### 3.2 支付业务故障复现原始结果（`p13-live-flow-v2.json`）

| 步骤 | HTTP | TraceId | 关键原始数据 |
|---|---|---|---|
| `health` | 200 | `tr-7dc2ede4eaca` | `status=UP, service=mall-pay` |
| `create` | 201 | `tr-p13-create` | `O-1001`，`P13-重复入账演示`，100 分，`PENDING_PAYMENT` |
| `pay` | 200 | `tr-p13-pay` | `P-1001`，`notifyId=N-1001`，100 分，`WAITING` |
| `notify1` / `notify2` | 200 / 200 | `tr-p13-notify-1` / `-2` | 同 `N-1001` 重复回调均 `SUCCESS` |
| `balance` | 200 | `tr-3b4c7fb47d34` | **balance=200**，creditedTotal=200，ledgerCount=2（应 100） |
| `ledger` | 200 | `tr-20e99751232b` | `1001` / `1002` 两条 `CREDIT` 100，同 `N-1001`，不同 TraceId |
| `notifies` | 200 | `tr-f3466c27354e` | id 1/2 同 `N-1001`，`SUCCESS` |
| `reconciliation` | 200 | `tr-a151287321ad` | `balanced=false, expected=100, actual=200`，触发 `RECONCILIATION_MISMATCH` 上报 |
| `create2` / `pay2` | 201 / 200 | `tr-p13-create2` / `-2` | `O-1002` / `P-1002` / `N-1002` |
| `notify3` / `notify4` | 200 / 200 | `tr-p13-notify-3` / `-4` | 同 `N-1002` 重复回调 |
| `reconciliation2` | 200 | `tr-e867d3fe6ae9` | `balanced=false, expected=200, actual=400` |
| `balanceFinal` | 200 | `tr-b39c1222d58c` | **balance=400**，ledgerCount=4，通知记录 4 条 |

### 3.3 事件与自动工单原始结果（DB 复核）

| 事件 ID | eventId | 状态 | 合并计数 | 主事件 | 工单 | 指纹来源 / 指纹 | 判定原因 |
|---|---|---|---|---|---|---|---|
| #24 | `mall-pay-dup-N-1001` | `TICKET_CREATED` | 2 | - | **#17** | `ANOMALY` / `f445a44a7c…` | 确定性建单规则命中：ERROR / ANOMALY / DUPLICATE_CREDIT |
| #25 | `mall-pay-dup-N-1002` | `MERGED` | 3 | #24 | **#17** | `ANOMALY` / `f445a44a7c…` | 5 分钟窗口内同服务同指纹合并到主事件 #24，不重复建单 |
| #26 | `mall-pay-reconcile-200-400` | `TICKET_CREATED` | 1 | - | **#18** | `ANOMALY` / `96855de85b…` | 确定性建单规则命中：ERROR / ANOMALY / RECONCILIATION_MISMATCH |

- 事件 #24 业务上下文：`{"amount":100,"balance":200,"creditCount":2,"notifyId":"N-1001","orderId":"O-1001","successNotifyCount":2}`；#25：`balance=400, creditCount=2, notifyId=N-1002`。
- 自动工单 `ticket_audit` 原始记录：
  - `#17 | TICKET_CREATED | null → OPEN | EVENT_INGEST | event-ingest | 2026-12-27 21:37:43.379`
  - `#18 | TICKET_CREATED | null → OPEN | EVENT_INGEST | event-ingest | 2026-12-27 21:37:43.604`
- 工单 #17：`BUG-20261227-0006`，`P1/DATA`，快照 #15，commit `85eab4e`，reporter `event-ingest`，`traceId=tr-p13-notify-2`，业务异常指纹 `f445a44a7cde10345ecbf4b0606e1e6e2e196952d376b1666331725faa50a469`。
- 工单 #18：`BUG-20261227-0007`，`OPEN/P1/DATA`，来源对账不一致事件 #26。

### 3.4 自动工单显式调查记录（1 次正式 `glm-4-flash`）

- 显式发起：`POST /api/tickets/17/investigation`，operator `event-demo-manual`（原始响应 `target/scratch/p13-ticket17-start-inv.json`）。
- 调查任务 #55 原始结果（`target/scratch/p13-task-55.json`）：
  - `status=CONCLUDED`，`modelName=glm-4-flash`，`snapshotId=15`，`indexJobId=17`
  - `llmRounds=5`，`toolCallCount=4`，`duplicateCallCount=0`，`durationMs=20598`
  - 置信度 `MEDIUM`，有效证据 `src/main/java/com/mall/pay/service/PayCallbackService.java:106-110`（`TraceContext.error("duplicate_credit_detected", ...)`），`evidenceSummary: submitted=1, valid=1, rejected=0`
  - 不确定性：报告指出还需检查 `notifyId/orderId` 参数赋值与校验逻辑；未宣称修复完成，未推进 G2/G3。
- 审计轨迹：`#17 | INVESTIGATION_STARTED | OPEN → INVESTIGATING | HUMAN | event-demo-manual`；`#17 | INVESTIGATION_CONCLUDED | INVESTIGATING → WAITING_REVIEW | SYSTEM | ticket-reconcile-job`。当前工单 #17 状态 `WAITING_REVIEW`。
- **如实说明历史中断尝试**：数据库同时存在任务 #54（同一快照、同为 `glm-4-flash`，`llmRounds=5, toolCallCount=4, durationMs=21166`，`target/scratch/p13-task-54.json`）及工单 #13–#16、事件 #15–#23、快照 #14（指向中断尝试 commit `c5df848`，不在当前夹具 HEAD 历史中）。这些均未删除/篡改，作为中断恢复留证；当前最终演示新增 1 次 `glm-4-flash`（#55），Phase 13 合计 2 次，未超硬上限 2。

---

## 4. 负向路径逐项结果

原始脚本与输出：`target/scratch/p13-negative-v2.mjs`、`target/scratch/p13-negative-v2.json`、`target/scratch/p13-redaction-fixed.json`。

| 负向项 | HTTP | 原始 code / 结果 | 判定 |
|---|---|---|---|
| 无 `X-Ingest-Token` | 401 | `EVENT_AUTH_FAILED` | 通过 |
| 错误 `X-Ingest-Token` | 401 | `EVENT_AUTH_FAILED` | 通过 |
| 未配置 `REPOPILOT_INGEST_TOKEN` 独立实例（8084） | 503 | `INGEST_NOT_CONFIGURED`（fail-closed） | 通过 |
| 同 `event_id` 同 payload 重复上报 | 200 | `duplicated=true`，事件 #27 原样返回 | 通过 |
| 同 `event_id` 不同 payload | 409 | `EVENT_PAYLOAD_CONFLICT` | 通过 |
| `WARN` 低级别事件 | 200 | 事件 #28 `NO_TICKET_NOISE`，`ticketId=null` | 通过 |
| 已知噪音 `EXPECTED_BUSINESS_REJECTION` | 200 | 事件 #29 `NO_TICKET_NOISE`，`ticketId=null` | 通过 |
| 未映射服务 `unknown-service-v2` | 200 | 事件 #30 `NO_TICKET_UNMAPPED`，`ticketId=null` | 通过 |
| 非法 `severity` | 400 | `INVALID_PARAMETER` | 通过 |
| 非法 `occurredAt` | 400 | `INVALID_PARAMETER` | 通过 |
| 非 `FAILED` 事件 retry | 409 | `EVENT_NOT_RETRYABLE` | 通过 |
| 嵌套 JSON 敏感键脱敏 | 200 | 事件 #32 `redactionApplied=true`，见第 5 节 | 通过（修复后） |

---

## 5. 脱敏证据与泄漏修复对账

### 5.1 曾发现的问题（如实记录）

首轮负向验证事件 #31（`p13-neg-redaction-v2`）中，上报 `businessContext` 为 `{"orderId":"O-1001","password":"SuperSecret98765","apiKey":"sk-...yz"}`。原 `SecretScanner` 能匹配 `password=...` 形式但不匹配 JSON 键值 `"password":"..."`，导致事件 #31 的 `business_context_json` 与 `description` 残留明文密码；`apiKey` 因规则命中被掩码为 `sk***yz`。

### 5.2 修复

`EventIngestService` 新增递归 `canonicalContext` / `canonicalValue`，对 Map/List 嵌套敏感键（正则 `password|passwd|pwd|secret|token|api[_-]?key|access[_-]?key|credential`）调用 `SecretScanner.maskValue` 掩码后再序列化入库、拼接描述与计算 `payloadHash`；`redactionApplied` 通过 `AtomicBoolean contextRedacted` 准确标记。

### 5.3 修复后证据（事件 #32 `p13-neg-redaction-fixed`）

`target/scratch/p13-redaction-fixed.json` 原始返回：
- `redactionApplied=true`
- `businessContextJson`: `{"apiKey":"sk***yz","orderId":"O-1001","password":"Su***65"}`
- `description`: 包含 `password=Su***65 与 apiKey=sk***yz`，业务上下文同样为掩码 JSON
- API / DB / 后端日志均无修复后原始 secret；截图 `59-event-redaction-detail.png` 可见 `已脱敏` 标签与掩码值。
- **历史数据说明**：事件 #31 是修复前遗留行，DB 中仍保留明文作为泄漏审计证据，未篡改历史表；修复后新接入均走修复代码。最终 DB 扫描 `raw_password_rows=1`（仅 #31）、`raw_apikey_rows=0`、`redaction_applied=1` 共 3 行（#23/#31/#32）。后端日志全量扫描 `SuperSecret98765` / `glm-4-plus` / `X-Ingest-Token` 命中 0 文件。

---

## 6. 风暴合并修复前后对账（双轴评审发现）

### 6.1 评审发现

`EventIngestMapper.findActiveMergeCandidate` 初版允许 `status IN ('TICKET_CREATED','MERGED') ORDER BY id DESC`，会命中 `MERGED` 链上的事件，导致新事件指向 `MERGED` 行、主事件 `merge_count` 停滞、计数分裂（可见事件 #25/#31/#32 指向链上不同行）。

### 6.2 修复

```java
@Select("SELECT * FROM event_ingest WHERE merge_key = #{mergeKey} "
        + "AND status = 'TICKET_CREATED' AND ticket_id IS NOT NULL "
        + "AND created_at >= #{since} ORDER BY id ASC LIMIT 1")
EventIngest findActiveMergeCandidate(@Param("mergeKey") String mergeKey,
                                     @Param("since") LocalDateTime since);
```

### 6.3 修复后实机验证（8083 同一进程，事件 #33/#34/#35）

| 事件 | eventId | 状态 | merge_count | primary_event_id | ticket_id |
|---|---|---|---|---|---|
| #33 | `p13-review-merge-1` | `TICKET_CREATED` | **3** | null | **19** |
| #34 | `p13-review-merge-2` | `MERGED` | **2** | **33** | **19** |
| #35 | `p13-review-merge-3` | `MERGED` | **3** | **33** | **19** |

三条事件共享指纹 `9e2e72a932d7dea993a8230b7917c31412bcf3eb5d7c6b30d1d85c0a87c74677` 与 `merge_key`，只自动建出 1 张工单 #19（`BUG-20261227-0008`，`OPEN/P1/DATA`，audit `EVENT_INGEST`）。`GET /api/events` 原始返回已核对；截图 56–58 已按 #33/#34/#35 重拍，修复前 #24/#25 截图归档于 `target/scratch/phase13-prereview-shots/`。

---

## 7. 测试与构建原始输出

### 7.1 RepoPilot 全量测试与打包（评审修复后最终重跑）

```text
$ MAVEN_OPTS="-Xmx512m" ./mvnw -o -DargLine="-Xmx512m" test
[INFO] Tests run: 531, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
[INFO] Total time:  47.293 s
[INFO] Finished at: 2026-12-27T22:34:26+08:00

$ MAVEN_OPTS="-Xmx512m" ./mvnw -o -DargLine="-Xmx512m" package
[INFO] Building jar: E:\ai_dmeo\RepoPilot\target\repopilot-0.0.1-SNAPSHOT.jar
[INFO] BUILD SUCCESS
[INFO] Total time:  10.492 s
[INFO] Finished at: 2026-12-27T22:34:45+08:00
```
日志：`target/scratch/mvn-test-p13-final.log`、`target/scratch/mvn-package-p13-final.log`。旧 486 用例零修改/零删除，新增 45 个（分布：`EventTicketRulesTest`、`EventIngestAuthTest`、`EventIngestServiceTest`、`EventControllerTest`）。评审修复前 530 全绿日志 `target/scratch/mvn-test-p13-full.log`。

### 7.2 夹具仓库测试（故障版本 `85eab4e`）

```text
[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0 -- in com.mall.pay.EventReporterTest
[INFO] Tests run: 8, Failures: 0, Errors: 0, Skipped: 0 -- in com.mall.pay.OrderServiceTest
[ERROR] Tests run: 4, Failures: 1, Errors: 0, Skipped: 1 -- in com.mall.pay.PayCallbackServiceTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0 -- in com.mall.pay.PayEventDetectionTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.mall.pay.PayHttpServerTest
[INFO] Tests run: 6, Failures: 0, Errors: 0, Skipped: 0 -- in com.mall.pay.PaymentFlowTest
[ERROR] Tests run: 28, Failures: 1, Errors: 0, Skipped: 1
```
日志：`target/scratch/p13-fixture-test-verify.log`。唯一失败为既有故障断言 `PayCallbackServiceTest.duplicateNotifyCreditsOnlyOnce`（expected 100 but was 200），故意保留以证明故障版本可复现；旧 23 用例零删改，新增 5 用例（EventReporterTest 3 + PayEventDetectionTest 2）。

### 7.3 前端构建（评审修复后最终重跑）

```text
$ cd frontend && npm run build
✓ 1683 modules transformed.
dist/index.html                     0.40 kB │ gzip:   0.27 kB
dist/assets/index-DOes-bIK.css    379.19 kB │ gzip:  51.26 kB
dist/assets/index-C-JoUsZv.js   1,283.95 kB │ gzip: 405.81 kB
✓ built in 17.21s
```
日志：`target/scratch/p13-frontend-build-final.log`（仅 Vite chunk >500 kB 常规提示，无错误）。

---

## 8. `code-review` 双轴结论与处置

| 轴 | 发现 | 处置 |
|---|---|---|
| Standards | README 目标架构未同步 | 已同步第 13 期「已实现」、章节、表/API/鉴权/规则/截图/测试日志 |
| Standards | `ticket_audit` actor_type 文档枚举未含 `EVENT_INGEST` | 已补充 |
| Standards | `businessContext` 嵌套 JSON 敏感键脱敏遗漏 | 新增递归 `canonicalContext`/`canonicalValue` 与 `contextRedacted` 标记，实机事件 #32 复验 |
| Standards | 事件鉴权说明与实现冲突 | 已统一为 401/503 fail-closed 口径 |
| Standards | 前端 `utils/event.ts` 双 switch 重复、`api/events.ts` 未使用 mapping 函数 | 合并为单一 `STATUS_META` 表、删除未用函数，前端构建复验 |
| Standards（judgement） | Duplicated Code / Data Clumps / Primitive Obsession / Speculative Generality / Feature Envy 等轻度味道 | 保持本期不重构旧代码、不扩范围的纪律，记录不改动 |
| Spec | 风暴合并候选允许 `MERGED` 且 `ORDER BY id DESC` | 改为仅最早 `TICKET_CREATED` 主事件 `ORDER BY id ASC`，实机 #33/#34/#35 + 截图 56–58 复验 |
| Spec | `enabled` 字段无禁用入口 | `UpsertEventServiceMappingRequest` 增加 `Boolean enabled`，`EventController.updateMapping` 透传，`EventIngestService.upsertMapping` 支持禁用 |
| Spec | 映射 CRUD 范围略扩张 | 删除前端未用映射 API，后端保留最小登记/查询/更新 |
| Spec | 失败不丢事件设计说明未在 README | 已在 README「不丢事件（HTTP + MySQL，无 MQ）」完整说明取舍 |

---

## 9. 截图清单（55–61 逐张核对）

| 编号 | 文件 | 核对内容 |
|---|---|---|
| 55 | `55-payment-duplicate-credit-status.png` | 8090 状态页：余额 **400**、4 条 `CREDIT`、4 条 `SUCCESS` 通知，`N-1001`/`N-1002` 各重复 1 次，TraceId 可见 |
| 56 | `56-event-list-auto-ticket-merge.png` | 评审修复后事件列表：`#33 p13-review-merge-1` `已自动建单` 合并计数 3 → `#19`；`#34`/`#35` `风暴合并` 计数 2/3 → `#19`；同时列出 #24/#25 主/合并事件、噪音/未映射/脱敏状态 |
| 57 | `57-event-primary-detail.png` | 修复后主事件 #33 详情：状态 `已自动建单`、`ANOMALY` 指纹、合并键、Payload 哈希、合并计数 3、关联工单 `#19`、判定原因「确定性建单规则命中（零 LLM）」 |
| 58 | `58-event-merged-detail.png` | 修复后合并事件 #34 详情：状态 `风暴合并`、主事件 `#33`、关联工单 `#19`、合并计数 2、判定原因「5 分钟窗口内同服务同指纹合并到主事件 #33」 |
| 59 | `59-event-redaction-detail.png` | 事件 #32 详情：`已脱敏` 标签、`password=Su***65`、`apiKey=sk***yz`、`businessContext` 掩码 JSON、关联工单 `#17` |
| 60 | `60-ticket-17-auto-investigation.png` | 自动工单 `BUG-20261227-0006`：`WAITING_REVIEW`、快照 #15、commit `85eab4e`、提交人 `event-ingest`、错误指纹、调查任务 #55 `CONCLUDED` |
| 61 | `61-event-backend-unreachable.png` | 停止后端后事件列表红色 Alert `加载事件列表失败：SERVER_UNAVAILABLE - 无法连接后端服务…` + 重试按钮，无空表格占位 |

截图脚本：`target/scratch/p13-shots-55-61.mjs`（55/59/60/61）、`target/scratch/p13-shots-56-58-fixed.mjs`（修复后 56–58）；修复前 56–58 归档于 `target/scratch/phase13-prereview-shots/`。

### 最终 `git status --porcelain` 与 `git diff --stat`

```text
 M README.md
 M frontend/src/App.vue
 M frontend/src/api/types.ts
 M frontend/src/router/index.ts
 M src/main/java/com/lin/repopilot/common/ErrorCode.java
 M src/main/java/com/lin/repopilot/service/TicketService.java
 M src/main/resources/db/schema.sql
?? docs/screenshots/55-payment-duplicate-credit-status.png
?? docs/screenshots/56-event-list-auto-ticket-merge.png
?? docs/screenshots/57-event-primary-detail.png
?? docs/screenshots/58-event-merged-detail.png
?? docs/screenshots/59-event-redaction-detail.png
?? docs/screenshots/60-ticket-17-auto-investigation.png
?? docs/screenshots/61-event-backend-unreachable.png
?? frontend/src/api/events.ts
?? frontend/src/utils/event.ts
?? frontend/src/views/EventDetail.vue
?? frontend/src/views/EventList.vue
?? src/main/java/com/lin/repopilot/controller/EventController.java
?? src/main/java/com/lin/repopilot/mapper/EventIngestMapper.java
?? src/main/java/com/lin/repopilot/mapper/EventServiceMappingMapper.java
?? src/main/java/com/lin/repopilot/model/dto/EventDetailView.java
?? src/main/java/com/lin/repopilot/model/dto/EventServiceMappingView.java
?? src/main/java/com/lin/repopilot/model/dto/EventSummaryView.java
?? src/main/java/com/lin/repopilot/model/dto/IngestEventRequest.java
?? src/main/java/com/lin/repopilot/model/dto/IngestEventResultView.java
?? src/main/java/com/lin/repopilot/model/dto/UpsertEventServiceMappingRequest.java
?? src/main/java/com/lin/repopilot/model/entity/EventIngest.java
?? src/main/java/com/lin/repopilot/model/entity/EventServiceMapping.java
?? src/main/java/com/lin/repopilot/service/EventIngestAuth.java
?? src/main/java/com/lin/repopilot/service/EventIngestService.java
?? src/main/java/com/lin/repopilot/service/EventTicketRules.java
?? src/test/java/com/lin/repopilot/controller/EventControllerTest.java
?? src/test/java/com/lin/repopilot/service/EventIngestAuthTest.java
?? src/test/java/com/lin/repopilot/service/EventIngestServiceTest.java
?? src/test/java/com/lin/repopilot/service/EventTicketRulesTest.java

 README.md                                          | 47 ++++++++++++---
 frontend/src/App.vue                               |  1 +
 frontend/src/api/types.ts                          | 70 ++++++++++++++++++++++
 frontend/src/router/index.ts                       |  6 +-
 .../java/com/lin/repopilot/common/ErrorCode.java   |  7 +++
 .../com/lin/repopilot/service/TicketService.java   | 23 ++++++-
 src/main/resources/db/schema.sql                   | 57 ++++++++++++++++++++++
 7 files changed, 202 insertions(+), 9 deletions(-)
```
（`docs/evaluation/phase13-event-ingestion.md` 为本验收报告，写入后亦为未跟踪文件；RepoPilot 未做任何 git 写操作。）

---

## 10. 未实测清单（不标通过）

1. **多实例 / 分布式高并发风暴合并**：仅在单实例 MySQL 下验证，未做多实例并发压测；`@Scheduled` 重试为单进程内实现，未提供分布式队列语义。
2. **下游建单真实失败触发 `FAILED` → 重试成功闭环**：负向路径验证了非 `FAILED` 事件 retry 返回 `409 EVENT_NOT_RETRYABLE`，但**未**通过注入真实 DB/建单故障制造一条 `FAILED` 事件再走重试恢复的实机链路；该路径仅有单元测试覆盖。
3. **服务映射禁用（`enabled=0`）后的实机事件判定**：代码与单测支持禁用，未单独实机上报一条禁用服务事件；实机仅验证未映射服务 `NO_TICKET_UNMAPPED`。
4. **堆栈型 `STACK` 指纹事件实机建单**：实机支付事件均为无堆栈业务异常（`ANOMALY` 指纹）；`STACK` 指纹有单元测试覆盖，未做实机堆栈事件上报。
5. **第 14/15/16 期能力**：运行时证据中心、Patch 修复闭环、PR/CI/生产恢复均未实现、未实测，仍在规划。
6. **G2/G3 与知识沉淀**：自动工单 #17 停在 `WAITING_REVIEW`，未推进 `FIXING/VERIFYING/RESOLVED`，本期未对自动工单走 G2/G3 或知识沉淀。

---

## 11. 环境收尾与异常记录

- **进程与端口**：已停止 8083 后端、8090 支付示例、5174 Vite、9223 Chrome；最终核验 `8083/8084/8090/8091/5173/5174/9223` 全部 `LISTENING=0`。
- **Docker**：`docker ps` 仅有环境自带的 `login-diagnosis-agent-*` 容器，无 RepoPilot 沙箱容器残留。
- **工作区**：夹具仓库 `85eab4e` 与 `workspace/snapshots/*` 全部快照工作区 `git status --porcelain` 为空（dirty=0）。
- **Native OOM 与崩溃日志**：验证 503 曾同时启动无 token 后端实例并叠加 Chrome/Vite/payment 导致 JVM Native OOM（`malloc failed to allocate 1248560 bytes for Chunk::new`，`arena.cpp:189`）；停止多余进程后单独启动 8084 实例完成 503 验证。根目录 `hs_err_pid*.log`/`replay_pid*.log` 已移至 `target/scratch/crash-evidence/`，根目录无残留；崩溃日志未被提交。
- **中断恢复**：一次 429 中断遗留任务 #54、快照 #14、事件 #15–#23、工单 #13–#16、旧截图；均未删除，区别已在 3.4、6.3、9 节说明。
- **密钥与模型**：后端日志全量扫描 `SuperSecret98765`、`glm-4-plus`、`X-Ingest-Token` 命中 0；全部 LLM 调查仅 `glm-4-flash`。
