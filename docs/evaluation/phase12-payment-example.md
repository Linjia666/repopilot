# 第 12 期验收：支付业务示例（真实可运行的业务场景）

- 日期：2026-12-27
- RepoPilot 基线：`HEAD b152b79`（Phase 11 已提交，486 测试全绿），本期 **不做 RepoPilot git 写操作**；不新增表、不改 `application.properties` / `schema.sql` / 后端前端代码。
- 独立夹具仓库：`target/scratch/phase6-payment-demo`，父 commit `8fb590d`，**新增 1 个 commit `fbb2f22edcbd8b6c9a0d30f8331aeea483b1e5fb`**（不 amend，23 文件 +2109/-7）。
- 目标架构边界：本期只做第 12 期支付业务示例，事件接入（13）、运行时证据（14）、Patch 修复闭环（15）、PR/CI/生产恢复（16）均未实现；README 已新增「目标架构（规划蓝图，不代表当前已全部实现）」章节区分已实现与规划。

## 1. 实现内容（独立夹具仓库）

纯 JDK 17：JDK 自带 `com.sun.net.httpserver.HttpServer` + 自实现极简 `Json` + `TraceContext`，无新增运行时依赖；仅离线缓存 `junit-jupiter:5.12.2` 测试依赖，固定 `maven-resources-plugin:3.3.1`、`maven-compiler-plugin:3.14.1`（显式 `<source>17</source><target>17</target>`）、`maven-surefire-plugin:3.5.4`、`maven-jar-plugin:3.4.2`。

- 内存数据表：`orders`、`payment_records`、`notify_records`（追加式，允许重复 `notifyId`）、`account_ledger`（`CREDIT`/`REFUND` 带符号流水，带 `traceId`）。
- 订单状态机：`PENDING_PAYMENT → PAID`（回调入账）、`PENDING_PAYMENT → CANCELLED`（取消）、`PAID → REFUNDED`（退款冲正）；非法流转 `409 ORDER_STATE_INVALID`；金额为正整数分（≤ `100_000_000`），回调金额与订单/支付记录不一致 `409 AMOUNT_MISMATCH`，非正数 `400 INVALID_PARAMETER`。
- **故障保留在主分支**：`PayCallbackService.handle` 故意不做 `notifyId` 幂等校验，重复通知均 `SUCCESS` 并重复入账；订单 `markPaid` 在已 `PAID` 时幂等返回，不因状态机掩盖重复入账。
- TraceId：接受 `X-Trace-Id`（`[A-Za-z0-9._-]{1,64}`），响应头与响应体回传，单行日志 `time LEVEL [traceId=...] event=... key=value`；仅供第 13/14 期预留，本期不采集、不入库、不注入调查。

**commit 文件统计（`git show --stat --oneline fbb2f22`）**：

```text
fbb2f22 feat: runnable mall-pay business example with order/payment/callback/ledger (fault version)
 .gitignore                                         |   2 +
 README.md                                          | 111 ++++-
 pom.xml                                            |  17 +
 src/main/java/com/mall/pay/PayApplication.java     |  27 ++
 .../mall/pay/controller/PayNotifyController.java   |   4 +
 src/main/java/com/mall/pay/http/ApiException.java  |  40 ++
 src/main/java/com/mall/pay/http/Json.java          | 310 ++++++++++++++
 src/main/java/com/mall/pay/http/PayHttpServer.java | 463 +++++++++++++++++
 .../com/mall/pay/model/AccountLedgerEntry.java     |  56 +++
 .../com/mall/pay/model/NotifyRecord.java           |  57 +++
 .../com/mall/pay/model/Order.java                  |  74 ++++
 .../java/com/mall/pay/model/OrderStatus.java       |  21 +
 .../java/com/mall/pay/model/PaymentRecord.java     |  63 +++
 .../com/mall/pay/model/PaymentStatus.java          |  20 +
 .../java/com/mall/pay/repository/PayRepository.java| 111 +++++
 .../java/com/mall/pay/service/OrderService.java    | 101 +++++
 .../java/com/mall/pay/service/PayAccountService.java|  47 ++-
 .../java/com/mall/pay/service/PayCallbackService.java|  50 ++-
 .../java/com/mall/pay/service/PaymentService.java  |  41 ++
 .../java/com/mall/pay/util/TraceContext.java       |  52 +++
 src/test/java/com/mall/pay/OrderServiceTest.java   | 150 +++++++
 src/test/java/com/mall/pay/PayHttpServerTest.java  | 160 +++++++++++
 src/test/java/com/mall/pay/PaymentFlowTest.java    | 139 +++++++++++
 23 files changed, 2109 insertions(+), 7 deletions(-)
```

HTTP 接口：`GET /`、`GET /api/health`、`POST /api/orders`、`GET /api/orders/{id}`、`POST /api/orders/{id}/pay`、`POST /api/orders/{id}/cancel`、`POST /api/orders/{id}/refund`、`POST /api/pay/notify`、`GET /api/accounts/balance`、`GET /api/accounts/ledger`、`GET /api/orders/{id}/payments`、`GET /api/notifies?orderId=`。

## 2. 故障 / 修复实机对照原始结果

复现脚本 `target/scratch/p12-http-demo.mjs`，原始响应 `p12-fault-http.json`（8090，2026-12-27 10:51）与 `p12-fixed-http.json`（8091，2026-12-27 11:16）；对照副本 `target/scratch/p12-fixed-run` 仅应用 `p12-fix.patch` 到 `PayCallbackService.java`，其余源码与故障版本一致。

### 2.1 故障版 8090（默认主分支 `fbb2f22`）

| 步骤 | HTTP | TraceId 响应头 | 原始 `data` 摘要 |
|---|---:|---|---|
| `/api/health` | 200 | `tr-ad022698a966` | `{"status":"UP","service":"mall-pay","traceId":"tr-ad022698a966"}` |
| `POST /api/orders` | 201 | `tr-p12-create` | `O-1001 / 测试商品 / 100 分 / PENDING_PAYMENT` |
| `GET /api/orders/O-1001` | 200 | `tr-17d85ea46c12` | `O-1001 / 100 / PENDING_PAYMENT` |
| `POST /api/orders/O-1001/pay` | 200 | `tr-p12-pay` | `P-1001 / notifyId=N-1001 / 100 / WAITING` |
| `POST /api/pay/notify`（第 1 次） | 200 | `tr-p12-notify-1` | `{"result":"SUCCESS","notifyId":"N-1001","orderId":"O-1001","amount":100}` |
| `POST /api/pay/notify`（第 2 次，同 `N-1001`） | 200 | `tr-p12-notify-2` | `{"result":"SUCCESS","notifyId":"N-1001","orderId":"O-1001","amount":100}` |
| `GET /api/accounts/balance` | 200 | `tr-f2e43323ad32` | `{"accountId":"MERCHANT-001","balance":200,"creditedTotal":200,"refundedTotal":0,"ledgerCount":2}` |
| `GET /api/accounts/ledger` | 200 | `tr-f9235e3915eb` | 2 条 `CREDIT` 100 分，均 `N-1001`，traceId 分别 `tr-p12-notify-1` / `tr-p12-notify-2` |
| `GET /api/notifies?orderId=O-1001` | 200 | `tr-8d46843de440` | 2 条 `N-1001`，`outcome` 均为 `SUCCESS` |
| `GET /api/orders/O-1001/payments` | 200 | `tr-59e2a7ef1089` | 1 条 `P-1001` `SUCCESS` |
| `GET /api/orders/O-1001` | 200 | `tr-6845643929f0` | `PAID` |

### 2.2 修复对照版 8091（应用 `p12-fix.patch`）

| 步骤 | HTTP | TraceId 响应头 | 原始 `data` 摘要 |
|---|---:|---|---|
| `POST /api/pay/notify`（第 1 次） | 200 | `tr-p12-notify-1` | `{"result":"SUCCESS","notifyId":"N-1001","orderId":"O-1001","amount":100}` |
| `POST /api/pay/notify`（第 2 次，同 `N-1001`） | 200 | `tr-p12-notify-2` | `{"result":"DUPLICATE_IGNORED","notifyId":"N-1001","orderId":"O-1001","amount":100}` |
| `GET /api/accounts/balance` | 200 | `tr-e52d5da1bee5` | `{"accountId":"MERCHANT-001","balance":100,"creditedTotal":100,"refundedTotal":0,"ledgerCount":1}` |
| `GET /api/accounts/ledger` | 200 | `tr-5788999d9df6` | 仅 1 条 `CREDIT` 100 分（`tr-p12-notify-1`） |
| `GET /api/notifies?orderId=O-1001` | 200 | `tr-edcb4630ea79` | 2 条 `N-1001`：`SUCCESS`（`tr-p12-notify-1`）+ `DUPLICATE_IGNORED`（`tr-p12-notify-2`） |
| 负向：`POST /api/pay/notify` 金额 99 | 409 | `tr-p12-neg-amount` | `AMOUNT_MISMATCH`：「回调金额与订单金额不一致: order=100, notify=99」 |
| 负向：已取消订单回调 | 409 | `tr-p12-neg-after-cancel` | `ORDER_STATE_INVALID`：「订单状态 CANCELLED 不允许支付回调入账」 |
| 负向：已取消订单退款 | 409 | `tr-0a5469e5016b` | `ORDER_STATE_INVALID`：「订单状态 CANCELLED 不允许退款」 |
| 负向：非法金额 0 | 400 | `tr-bb5ea7939302` | `INVALID_PARAMETER`：「amount 必须为正整数（单位：分）」 |
| `GET /api/accounts/balance`（负向后） | 200 | `tr-9fe787606a58` | `balance=100, creditedTotal=100, ledgerCount=1` 未被异常请求污染 |

**对照结论**：同一 `O-1001 / 100 分 / N-1001` 两次回调，8090 余额 **200**（2 条流水 / 2 条 `SUCCESS`），8091 余额 **100**（1 条流水 / `SUCCESS` + `DUPLICATE_IGNORED`）。截图 `49`、`50` 为两版本状态页实拍。

**运行日志**：`p12-fault-8090.log` / `p12-payment-8090.log`、`p12-fixed-8091.log` / `p12-payment-8091.log`，均为单行 `[traceId=...] event=...` 格式。8091 日志出现 `event=notify_duplicate_ignored`，8090 出现两次 `event=account_credited ... balance=100` 与 `balance=200`。

## 3. 夹具测试原始输出

### 3.1 故障版本（主分支 `fbb2f22`）

`target/scratch/p12-fixture-test.log` 关键原始行：

```text
2026-12-27T10:50:39.404 INFO [traceId=-] event=notify_received notifyId=N-DUP orderId=O-DUP amount=100
2026-12-27T10:50:39.410 INFO [traceId=-] event=account_credited orderId=O-DUP notifyId=N-DUP amount=100 balance=100
2026-12-27T10:50:39.411 INFO [traceId=-] event=notify_received notifyId=N-DUP orderId=O-DUP amount=100
2026-12-27T10:50:39.411 INFO [traceId=-] event=account_credited orderId=O-DUP notifyId=N-DUP amount=100 balance=200
[ERROR] Tests run: 4, Failures: 1, Errors: 0, Skipped: 1, Time elapsed: 0.034 s <<< FAILURE! -- in com.mall.pay.PayCallbackServiceTest
[ERROR] com.mall.pay.PayCallbackServiceTest.duplicateNotifyCreditsOnlyOnce -- Time elapsed: 0.017 s <<< FAILURE!
org.opentest4j.AssertionFailedError: duplicate notifyId must only credit once ==> expected: <100> but was: <200>
	at com.mall.pay.PayCallbackServiceTest.duplicateNotifyCreditsOnlyOnce(PayCallbackServiceTest.java:36)
[ERROR] Failures:
[ERROR]   PayCallbackServiceTest.duplicateNotifyCreditsOnlyOnce:36 duplicate notifyId must only credit once ==> expected: <100> but was: <200>
[ERROR] Tests run: 23, Failures: 1, Errors: 0, Skipped: 1
```

`PayCallbackServiceTest.java` 原有 4 个测试保持零修改；新增 `OrderServiceTest` 8、`PaymentFlowTest` 6、`PayHttpServerTest` 5，合计 23（其中 1 个 `@Disabled` 用例 `channelMaintenanceWindowSkipped`，在故障与修复版均跳过，不计入失败或修复）。

### 3.2 修复对照副本（`p12-fixed-run`）

首次运行 `target/scratch/p12-fixed-test.log`：

```text
2026-12-27T09:58:11.630 WARN [traceId=-] event=notify_duplicate_ignored notifyId=N-DUP orderId=O-DUP
[WARNING] Tests run: 4, Failures: 0, Errors: 0, Skipped: 1, Time elapsed: 0.064 s -- in com.mall.pay.PayCallbackServiceTest
[WARNING] Tests run: 23, Failures: 0, Errors: 0, Skipped: 1
[INFO] BUILD SUCCESS
[INFO] Total time:  10.021 s
```

评审后把 `p12-fix.patch` 重新应用到临时对照副本（`git apply`，源码与补丁逐字节一致，blob `6d2166d..1692ea9`）并重跑验证源码/编译产物一致性，`target/scratch/p12-fixed-test-recheck.log`：

```text
[WARNING] Tests run: 23, Failures: 0, Errors: 0, Skipped: 1
[INFO] BUILD SUCCESS
[INFO] Total time:  8.205 s
```

## 4. RepoPilot 集成实机记录

| 项 | 结果 | 证据 |
|---|---|---|
| 新仓库快照 | snapshot #13，repo 13 `fixture/mall-pay`，commit `fbb2f22edcbd8b6c9a0d30f8331aeea483b1e5fb`，`workspace_path=snapshots/74f121f3-ea31-44da-9060-396bac3eddc2`，24 文件 / 90230 字节 | `p12-snapshot-tree.json`、DB 直查 |
| 索引 job #15 | `SUCCESS`，24 文件 / 已解析 Java 21 / 解析失败 0 / 跳过 3 / 271 符号 / 1286 调用边 / 542 RESOLVED / 744 UNRESOLVED / 解析率 100% / 调用解析率 42.15% / 7572ms | `p12-index-start.json`、`p12-index-result.json`、截图 51 |
| 工单 #8 | `BUG-20261227-0001`，P1 FUNCTIONAL，`FIXING / lock_version=3`，指纹 `fe43580647b528528d8b7ad818fce7f92c5d6eb2d1d1b5b291e2649adb87ce75`，`TraceId=tr-p12-alert-0001`，工单 1/3/4/7 状态未动 | `p12-ticket-create.json`、`p12-ticket-confirm.json`、DB 直查 |
| 调查任务 #53 | 唯一 1 次正式 `glm-4-flash` 调查，`CONCLUDED`，9 轮 / 8 工具 / 27423ms，`HIGH` 置信度，根因「`PayCallbackService` 类的 `handle` 方法没有对 `notifyId` 进行幂等校验」，有效证据 `PayCallbackService.java:32-58`（1 条，0 剔除），1 条未解析调用边告警（`isBlank` 第 37 行、`IllegalArgumentException` 第 38 行、`equals` 第 48 行）；G1 确认后 `FIXING/lock=3` | `p12-task-53.json`、截图 52 |
| 补丁 #15 v1 | `baseline-manual-pay`（明示来源 manual，非模型产出），仅追加 README 注释，419 字符 diff，与 `p12-baseline.patch` 一致 | DB 直查、截图 53 |
| 补丁 #16 v2 | `manual-pay-idempotency-fix`（明示来源 manual，非模型产出），完整幂等修复 diff，1875 字符，与 `p12-fix.patch` 一致 | DB 直查、截图 52/54 |
| 沙箱验证 #21 | `TEST_FAILED`，exit 14，镜像 `repopilot-sandbox-maven:17`，28064ms，`mvn -o test 失败（退出码 14）` | `p12-validation-v1.json`、截图 53 |
| 测试质量 #8（验证 #21） | `AVAILABLE/FAILED`，23 总 / 21 过 / 1 败 / 0 错误 / 1 跳过，用例耗时 2014ms，4 报告文件；`duplicateNotifyCreditsOnlyOnce` FAILED「expected: <100> but was: <200>」；覆盖率 `NOT_AVAILABLE`（NULL）；无基线 `NOT_COMPARED`（计数 NULL，不记 0） | `p12-tq-21.json`、DB 直查 |
| 沙箱验证 #22 | `PASSED`，exit 0，镜像 `repopilot-sandbox-maven:17`，23716ms | `p12-validation-v2.json`、截图 54 |
| 测试质量 #9（验证 #22） | `AVAILABLE/PASSED`，23 总 / 22 过 / 0 败 / 0 错误 / 1 跳过，用例耗时 1740ms，4 报告文件；自动基线 #21，`COMPARED` 新增失败 0 / 修复失败 1 / 持续失败 0；`duplicateNotifyCreditsOnlyOnce` 逐用例标 `FIXED_FAILURE`（DB 计数 1），`SKIPPED` 计数 1 且 tag `NONE` 不算修复；覆盖率 `NOT_AVAILABLE`（NULL） | `p12-tq-22.json`、DB 直查、截图 54 |
| G2/G3 与知识 | 本期未走 G2 批准 / G3 交付 / 知识沉淀；DB 直查 ticket 8 审核 0、交付 0，工单保留 `FIXING/lock=3` | DB 直查 |

**手工补丁来源纪律**：#15/#16 均以 `baseline-manual-pay` / `manual-pay-idempotency-fix` 标识并插入 `patch_suggestion`，绝不冒充 `glm-4-flash` 输出；两笔均通过正式沙箱验证 API 执行。

**手动补丁 JSON 数据修复**：首次前端版本切换时 patch #15/#16 的 `edits_json`/`validation_json` 曾以 Python 单引号字典写入导致结构非法；仅对上述两行做数据订正（`edits_json=[]`、`validation_json` 为标准 JSON 对象），未改任何 RepoPilot 代码；权威补丁内容以 `patch_suggestion.diff_text` 与 `p12-fix.patch` 为准。历史草稿 `p12-edits-v2.json` 原样保留，另补 `p12-edits-v2-corrected.json` 作为评审后校正的辅助证据，不影响已执行的沙箱验证。

## 5. RepoPilot 全量测试与打包原始输出

`MAVEN_OPTS="-Xmx512m" ./mvnw -o -DargLine="-Xmx512m" test > target/scratch/mvn-test-phase12.log`（未跑 `mvn clean`）：

```text
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.012 s -- in com.lin.repopilot.service.TicketReconcileJobTest
[INFO] Tests run: 18, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.084 s -- in com.lin.repopilot.service.TicketServiceTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.010 s -- in com.lin.repopilot.service.TicketStateMachineTest
[INFO] Tests run: 8, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.015 s -- in com.lin.repopilot.service.TicketTextProcessorTest
[INFO] Tests run: 18, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.134 s -- in com.lin.repopilot.service.TicketWorkflowServiceTest
[INFO] Tests run: 7, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.007 s -- in com.lin.repopilot.service.UnifiedDiffGeneratorTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.004 s -- in com.lin.repopilot.service.UrlValidatorTest
[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.046 s -- in com.lin.repopilot.service.WorkspaceManagerTest
[INFO] Results:
[INFO] Tests run: 486, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
[INFO] Total time:  36.470 s
[INFO] Finished at: 2026-12-27T11:24:20+08:00
```

`MAVEN_OPTS="-Xmx512m" ./mvnw -o -DskipTests package > target/scratch/mvn-package-phase12.log`：

```text
[INFO] Building jar: E:\ai_dmeo\RepoPilot\target\repopilot-0.0.1-SNAPSHOT.jar
[INFO] Replacing main artifact ... with repackaged archive, adding nested dependencies in BOOT-INF/.
[INFO] BUILD SUCCESS
[INFO] Total time:  6.558 s
```

前端：本期未修改 `frontend/` 下任何源码，未重新构建（沿用第 11 期 `✓ 1675 modules transformed` / `✓ built in 25.16s`）。旧 486 用例零删除、零修改，DB 直查 `investigation_task` 中历史 `glm-4-plus` 共 15 条属第 3 期基线评测历史；本期任务 #53 为 `glm-4-flash`，后端日志 `target/scratch/backend-phase12.log` 中 `glm-4-plus` 命中 0、原始密钥 `sk-` 命中 0。

## 6. 截图 49–54 逐张核对

| 编号 | 文件 | 大小 | 实拍内容核对 |
|---|---|---:|---|
| 49 | `49-payment-fault-duplicate-credit.png` | 80,174 B | 8090 故障版状态页：`traceId=tr-f3aaeb1e67d3`、账户余额 **200**、累计入账 200、入账流水 2、回调通知 2；`O-1001 / 100 / PAID`；`P-1001 / N-1001`；流水 1001/1002 均 `CREDIT 100` 同 `N-1001`；通知 1/2 均 `SUCCESS` |
| 50 | `50-payment-fixed-idempotent.png` | 77,147 B | 8091 修复版状态页：`traceId=tr-6058b08537d1`、余额 **100**、累计入账 100、流水 1、回调通知 2；流水仅 1001 `CREDIT 100`；通知 1 `SUCCESS`、通知 2 `DUPLICATE_IGNORED` |
| 51 | `51-snapshot-13-indexed.png` | 114,830 B | 快照 #13 索引页：索引任务 `SUCCESS #15`、7.57s (7572ms)、24 文件、21 已解析 Java、0 失败、3 跳过、271 符号、1286 调用边、542/744、42.15% 调用解析率、符号定义表可见 `PayNotifyController` |
| 52 | `52-ticket-8-investigation.png` | 111,270 B | 任务 #53 诊断报告：`HIGH`、提交 1 有效 1 剔除 0、未解析调用边证据 1 条告警；证据 `PayCallbackService.java:32-58`、根因「没有对 notifyId 进行幂等校验」；下方 Patch v2 `READY`、模型 `manual-pay-idempotency-fix` 明示来源、统一 diff |
| 53 | `53-ticket-8-fault-baseline-test-quality.png` | 134,569 B | Patch v1 `baseline-manual-pay` 沙箱验证 #21 `TEST_FAILED`、28.06s、退出码 14、`repopilot-sandbox-maven:17`；测试质量 `报告可用`/`测试未通过（FAILED）`、23 总 / 21 通过 / 1 失败 / 0/1 错误跳过、覆盖率 `NOT_AVAILABLE`、无基线 `NOT_COMPARED` |
| 54 | `54-ticket-8-fix-verified-test-quality.png` | 130,913 B | 验证 #22 测试质量 `报告可用`/`测试通过（PASSED）`、23 总 / 22 通过 / 0 失败 / 0/1、基线对比 #21 新增 0 / 修复失败 1 / 持续失败 0；`PayCallbackServiceTest.duplicateNotifyCreditsOnlyOnce` 标绿色「修复失败」，`channelMaintenanceWindowSkipped` 保持「跳过」 |

六张均已逐张打开核对，与原始 JSON/DB 一致。

## 7. git status / diff --stat

**RepoPilot（`HEAD b152b79`，无 git 写操作）**：

```text
 M README.md
?? docs/screenshots/49-payment-fault-duplicate-credit.png
?? docs/screenshots/50-payment-fixed-idempotent.png
?? docs/screenshots/51-snapshot-13-indexed.png
?? docs/screenshots/52-ticket-8-investigation.png
?? docs/screenshots/53-ticket-8-fault-baseline-test-quality.png
?? docs/screenshots/54-ticket-8-fix-verified-test-quality.png

 README.md | 69 ++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++---
 1 file changed, 66 insertions(+), 3 deletions(-)
```

README 变更全部为文档：目标架构（明确标「不代表当前已全部实现」）、第 12 期支付业务示例章节、目录结构/截图/评测文档索引、已知限制、全量测试摘要与截图 49–54 说明；无代码/schema/配置变更。

**独立夹具仓库 `target/scratch/phase6-payment-demo`**：`HEAD fbb2f22`（父 `8fb590d`），工作区 `git status --porcelain` 为空，仅 1 个新 commit，未 amend。

## 8. code-review 双轴结论与处置

按 mattpocock `code-review` 流程执行 Standards + Spec 双轴评审，结论均为 **PASS WITH FIXES**。

**Standards（无 Hard 违规，以下为 judgement call，属演示示例范围权衡，接受并记录）**：数据簇/原始类型偏高（订单/回调参数以 `String/long` 传递）；`PayNotifyController` 保留为薄转发层以兼容原有类结构；`PayHttpServer` 同时承担路由、状态页 HTML 与错误映射约 463 行；`PayRepository.repository()` / `PayAccountService.accountService()` 等访问器未被使用；内存态复合状态（订单/支付/流水/通知）非原子，未做并发压测；`TraceContext` ThreadLocal 日志与显式传入 `traceId` 参数在部分单元测试中不完全一致；`ApiException.stateInvalid` 统一返回 `ORDER_STATE_INVALID`（即使拒绝的是支付记录状态）。

**Spec（PASS WITH FIXES，处置如下）**：
- Missing：RepoPilot README 缺目标架构与第 12 期章节、缺评估文档 → **已补齐** `README.md` 与本文。
- Missing：评审/技能/未实测记录 → **已在本文 §9–§10 与 README 限制节补齐**。
- Wrong：修复版启动横幅仍硬编码「故障版本」→ 因夹具 commit 批准仅 1 个新 commit 且不 amend，保留 `PayApplication.java` 原样并在 README/本文限制节**如实标注该文案偏差**，实际结论以状态页/HTTP 余额与流水为准。
- Wrong：`p12-fixed-run` 源码/编译产物在恢复期一度不一致 → **已修复**：将 `p12-fix.patch` 重新应用到临时副本（diff 与 patch 逐字节一致，`6d2166d..1692ea9`）并重跑 `mvn -o test`（`p12-fixed-test-recheck.log`，23/0/1 `BUILD SUCCESS`）。
- Wrong：`p12-edits-v2.json` 与实际修复 diff 不完整 → 原文件作为历史草稿保留，新增 `p12-edits-v2-corrected.json` 校正辅助证据，并明确权威产物为 patch #16 `diff_text` / `p12-fix.patch`。
- Scope creep：无；未提前实现第 13–16 期模块。

## 9. 技能加载记录

- `mattpocock:setup`：已在前期核对，按约定不重复加载。
- `mattpocock:diagnosing-bugs`：本期根因由正式调查任务 #53 与沙箱失败用例定位，未额外加载。
- `mattpocock:code-review`：**已加载并执行 Standards + Spec 双轴**，结论与处置见 §8。
- `mattpocock:tdd` / `improve-codebase-architecture`：**未加载、未使用**（按用户约定）。
- `cursor/plugins`：**未启用**。

## 10. 未实测与已知限制对账

1. **内存态、单进程、无持久化/外部渠道**：无真实支付网关、数据库、MQ、并发幂等压测或分布式锁，`processedNotifyIds` 仅单实例内存有效。
2. **TraceId 仅日志预留**：本期无事件接入（13）、运行时证据采集与关联（14），不把运行时日志注入调查或作为证据。
3. **故障版本启动横幅偏差**：8091 修复对照未改 `PayApplication.java` 的「故障版本」硬编码横幅，已如实标注。
4. **演示边界**：工单 #8 停在 `FIXING`，未走 G2/G3 交付与知识沉淀；两笔补丁 `#15/#16` 明示 `manual-*` 来源非模型产出；仅 1 次正式 `glm-4-flash` 调查（任务 #53）；未做 8090/8091 的 RepoPilot 前端 UI 截图（49/50 为业务示例状态页）；未做浏览器端逐按钮点击（共享组件沿用第 9–11 期已验证视图）。
5. **覆盖率**：沙箱离线无 JaCoCo，测试质量覆盖率恒 `NOT_AVAILABLE`（NULL），不估算。
6. **磁盘耗尽插曲（已处理）**：E: 盘一度剩余 0 字节导致 CDP 截图 `ENOSPC`，通过移出 gitignored Chrome profile 与清理 E: 回收站（1.07GB 均为 gitignored `target/classes` 与 Chrome 临时文件）恢复；当前 E: 剩余 1.3GB；未触碰任何用户 personal files；根目录无 `hs_err_pid*.log` / `replay_pid*.log` 残留。
7. **重复未登记克隆**：恢复期曾额外克隆 `workspace/snapshots/2cb5cfcf-…`；DB 因 `(repository_id, commit_sha)` 唯一键未插入重复快照行，该未登记目录现已不存在；DB snapshot #13 指向 `74f121f3-…`，工作区 `git status --porcelain` 为空。

## 11. 收尾核验

- 后台进程停止与端口核验、Docker 容器核验、快照工作区洁净度见最终交付报告；本期所有实机脚本/日志/响应保留在 gitignored `target/scratch/`。
