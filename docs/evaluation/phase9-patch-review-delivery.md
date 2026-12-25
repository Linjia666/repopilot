# 第 9 期（人工审核与已批准补丁交付）实机验收、双轴评审与未实测清单

日期：2026-12-25  
基线：`dc8c0c2`（第 8 期已推送核验，342 测试通过）；本期未做任何 git 写操作，HEAD 保持 `dc8c0c2`。  
范围：`ticket_patch_review` / `ticket_patch_delivery` 两张新表（`CREATE TABLE IF NOT EXISTS`、未 ALTER 既有表、仅 `ticket_id` 外键）；`TicketStateMachine` 新增 G2 批准 / G2 驳回 / G2 返工 / G3 交付四条迁移；G2 补丁审核（批准/驳回/返工，服务端解析候选补丁与最新验证并现算 diff SHA-256，非 `PASSED` 无豁免通道，重复批准精确同元组幂等、其它冲突 409）；G3 交付记录与已交付 `.patch` 导出（同一 `artifactProblem` 复核链，不写目标仓库/不建分支/不提 PR）；工单详情「补丁审核与交付」卡片与三个弹窗（续编号截图 33–37）。

> 密钥说明：`MYSQL_ROOT_PASSWORD`、`BIGMODEL_API_KEY` 仅通过进程环境注入，不写入项目文件、不打印；LLM 仅以默认 `glm-4-flash` 经既有 API 生成补丁（未调用 `glm-4-plus`，日志扫描 `glm-4-plus` 出现 0 次）。真实补丁由模型生成，**未手写补丁塞库**；沙箱验证非 `PASSED` 时按约定如实阻断，不伪造 `PASSED`。

---

## 1. 实机环境与夹具

| 项 | 值 |
|---|---|
| 后端 | `java -jar target/repopilot-0.0.1-SNAPSHOT.jar`，端口 8083；`glm-4-flash` 默认模型（`BIGMODEL_MODEL` 未覆盖） |
| 前端 | Vite dev server，端口 5174（`/api` 代理到 8083） |
| 浏览器 | Chrome headless，调试端口 9223；截图脚本 `target/scratch/cdp-shot2.mjs`（导航+动作）与 `cdp-actions-shot.mjs`（不导航驱动已加载页） |
| 沙箱 | Docker 29.7.2；镜像 `repopilot-sandbox-maven:17`（Maven 3.9.16，默认 `maven-resources-plugin:3.4.0`） |
| 夹具仓库 | 本地独立 git 仓库 `target/scratch/phase6-payment-demo`（`fixture/mall-pay`，HEAD `560cb84e…`），快照 11，`index_job` 12 `SUCCESS`；工作区 `git status --porcelain` 0 行 |
| 数据库初始状态 | 工单 1 `BUG-20261224-0001` `FIXING / lockVersion=3`、审计 9 行；`ticket_investigation id=1 → investigation_task 49`（`CONCLUDED`）；**`patch_suggestion` 0 行、`patch_validation` 0 行、`ticket_patch_review` 0 行、`ticket_patch_delivery` 0 行** |
| 演示脚本 | `target/scratch/phase9-demo.mjs`（`pre / generate / validate / approve` 步骤）、`target/scratch/p9-postreject.mjs`（`postreject / newversion` 步骤）、`target/scratch/Phase9Verify.java`（JDBC 直查）、`target/scratch/Phase9DbSnapshot.java`（表快照/恢复）、`target/scratch/Phase9Log.java`、规格 `target/scratch/phase9-spec.md` |

夹具快照文件：`PayNotifyController.java`、`PayCallbackService.java`（`handle` 缺少 `notifyId` 幂等校验）、`PayAccountService.java`（仅 `credit` 方法）、`pom.xml`（**未固定 Maven 插件版本**）；无测试文件。

---

## 2. 实机原始结果

原始响应 JSON 与步骤日志均保存在 `target/scratch/p9-*.json`、`target/scratch/p9-step-*.log`、`target/scratch/p9-shot*.log`。

### 2.1 前置与负向路径（`pre` 步骤，`p9-step-pre.log`）

- `GET /api/tickets/1` → `200`，`FIXING / lockVersion=3`（`p9-ticket-before.json`）；`GET /api/tickets/1/audits?limit=200` → `200`，`AUDIT_COUNT_BEFORE=9`（`p9-audits-before.json`）。
- `GET /api/tickets/1/patch-review` → `200`（`p9-overview-before-patch.json`）：`ticketStatus=FIXING, lockVersion=3, latestInvestigationTaskId=49, candidate=null, latestReview=null, delivery=null, reviews=[], deliveries=[]`，`canApprove/canReject/canRework/canDeliver` 全 `false`，`approvalBlockReason=最新关联调查任务尚未生成补丁建议`。
- 负向汇总（全部 PASS）：

| 请求 | 结果 | 原始文件 |
|---|---|---|
| `GET /api/tickets/1/patch-delivery` | `404 PATCH_DELIVERY_NOT_FOUND` | `p9-neg-delivery-not-found.json` |
| `GET /api/tickets/1/patch-delivery/download` | `409`（145 字节错误信封） | `p9-neg-download-not-delivered.json` |
| `POST /api/tickets/1/patch-review`（批准，无补丁） | `409 PATCH_NOT_APPROVABLE` | `p9-neg-approve-before-patch.json` |
| `POST /api/tickets/1/patch-delivery`（`FIXING` 直接交付） | `409 INVALID_STATE_TRANSITION`（「工单当前状态 FIXING 不允许执行动作 PATCH_DELIVERED（非法状态迁移）」） | `p9-neg-deliver-in-fixing.json` |
| `GET /api/tickets/1/patch-review/999999` | `404 PATCH_REVIEW_NOT_FOUND` | `p9-neg-review-not-found.json` |
| `GET /api/tickets/999999/patch-review` | `404 TICKET_NOT_FOUND` | `p9-neg-ticket-not-found.json` |
| `POST /api/tickets/1/patch-review` 缺 `reviewer` | `400 INVALID_PARAMETER` | `p9-neg-review-no-reviewer.json` |
| `POST /api/tickets/1/patch-review` 非法 `decision` | `400 INVALID_PARAMETER` | `p9-neg-review-bad-decision.json` |
| `POST /api/tickets/1/patch-review` 驳回缺 `reason` | `400 INVALID_PARAMETER` | `p9-neg-reject-no-reason.json` |
| `POST /api/tickets/1/patch-delivery` 缺 `deliveredBy` | `400 INVALID_PARAMETER` | `p9-neg-deliver-no-actor.json` |

- 全部负向调用后 `GET /api/tickets/1` 仍 `FIXING / lockVersion=3`、审计仍 9 行（未落库、未写审计）。
- 脚本说明：初始脚本断言「`FIXING` 直接交付 → `409 PATCH_NOT_DELIVERED`」，实际为 `409 INVALID_STATE_TRANSITION`（状态机先行校验，属既有单测 `deliverRejectsWrongStateAndResolvedWithoutDelivery` 的预期行为）；判定不改代码，修正脚本断言并记录该语义。

### 2.2 真实补丁生成（`POST /api/investigations/49/patch`，`p9-step-generate.log`）

- 请求 → `202`（`p9-generate-start.json`）；轮询 `GET /api/investigations/49/patch` 至 `READY`（`p9-generate-final.json`）：`id=6, version=1, modelName=glm-4-flash, durationMs=6546, errorCode=null`，`diff` 489 字符，自校验 `{"submitted":1,"accepted":1,"rejected":0,"filesChanged":["src/main/java/com/mall/pay/service/PayCallbackService.java"]}`。
- 真实 diff 内容（节选，完整见 `p9-generate-final.json`）：

```diff
--- a/src/main/java/com/mall/pay/service/PayCallbackService.java
+++ b/src/main/java/com/mall/pay/service/PayCallbackService.java
@@ -14,7 +14,9 @@
 
     public String handle(String notifyId, String orderId, long amount) {
         // BUG: duplicate notifyId is processed again because no idempotency check exists
-        accountService.credit(orderId, amount);
+        if (!isIdempotent(notifyId)) {
+            accountService.credit(orderId, amount);
+        }
         return "SUCCESS";
     }
 }
```

- **语义观察（如实记录）**：模型补丁引用了 `isIdempotent(notifyId)`，但夹具 `PayCallbackService` 并无此方法（也未定义），该补丁即使能通过 `git apply` 也无法编译，且未真正实现 `notifyId` 幂等；`glm-4-flash` 的补丁生成只保证“合法可应用”（确定性校验），不保证语义或编译正确。
- `GET /api/tickets/1/patch-review` → `200`（`p9-overview-after-patch.json`）：`candidate={investigationTaskId:49, patchSuggestionId:6, patchVersion:1, patchStatus:READY, modelName:glm-4-flash, diffHash:1cce7e40d06147301302c8e5a0887cbf0b7076ab8ade6b05672177101f46ce99（64 位）, patchValidationId:null, validationStatus:null}`；`canApprove=false, canReject=false, canRework=false, canDeliver=false`，`approvalBlockReason=该补丁版本尚未进行沙箱验证`。
- 未验证时批准 → `409 PATCH_NOT_APPROVABLE`（`p9-neg-approve-no-validation.json`，消息「该补丁版本尚未进行沙箱验证，无法审核」）。
- 生成后工单仍 `FIXING / lockVersion=3`。

### 2.3 真实沙箱验证（`POST /api/investigations/49/patch/validate`，`p9-step-validate.log`）

- 请求 → `202`（`p9-validate-start.json`）；轮询 `GET /api/investigations/49/patch/validation` 至终态（`p9-validate-final.json`）：**`id=12, patchSuggestionId=6, patchVersion=1, status=DEPENDENCY_UNAVAILABLE, exitCode=12, image=repopilot-sandbox-maven:17, durationMs=5568, errorCode=null, errorMessage=离线 Maven 仓库缺少编译依赖，未联网下载`**。
- 日志关键行（`logText` 保留开头，节选）：

```
[INFO] Building mall-pay 1.0.0
[WARNING] The POM for org.apache.maven.plugins:maven-resources-plugin:jar:3.4.0 is missing, no dependency information available
[ERROR] Plugin org.apache.maven.plugins:maven-resources-plugin:3.4.0 or one of its dependencies could not be resolved:
[ERROR] 	Cannot access central (https://repo.maven.apache.org/maven2) in offline mode and the artifact org.apache.maven.plugins:maven-resources-plugin:jar:3.4.0 has not been downloaded from it before.
```

- **原因分析（环境性）**：镜像内 Maven 3.9.16 默认生命周期插件为 `maven-resources-plugin:3.4.0`，本机 `~/.m2/repository` 仅缓存 `3.3.1 / 3.5.0`；夹具 `pom.xml` 未固定插件版本（与第 5 期快照 #10 `secret-scan-fixture` 固定 `3.3.1 / 3.14.1 / 3.5.4` 后 `PASSED` 的夹具不同）。沙箱按设计 `mvn -o` 离线执行、绝不联网，因此如实分类为 `DEPENDENCY_UNAVAILABLE`（退出码 12）。本期未修改夹具 pom（属目标仓库，且按诚实口径不以改夹具替代真实结果）。
- `GET /api/tickets/1/patch-review` → `200`（`p9-overview-after-validation.json`）：`candidate.validationStatus=DEPENDENCY_UNAVAILABLE, validationErrorMessage=离线 Maven 仓库缺少编译依赖，未联网下载, validationDurationMs=5568, validationFinishedAt=2026-12-25T13:36:17.739`；`canApprove=false, canReject=true, canRework=false, canDeliver=false`；`approvalBlockReason=沙箱验证未通过（当前状态：DEPENDENCY_UNAVAILABLE），不得批准/返工（无豁免）；可驳回`；`deliveryBlockReason=当前状态为 FIXING，仅 VERIFYING（G2 已批准）可确认交付`。
- 工单仍 `FIXING / lockVersion=3`。

### 2.4 阻断路径（`approve` 步骤，`p9-step-approve.log`）

- 批准（非 `PASSED`）→ `409 PATCH_NOT_APPROVABLE`（`p9-neg-approve-not-passed.json`，消息「沙箱验证未通过（当前状态：DEPENDENCY_UNAVAILABLE），不得批准；无豁免通道」）。
- 要求返工（非 `PASSED`）→ `409 PATCH_NOT_APPROVABLE`（`p9-neg-rework-not-passed.json`，消息「…不得返工；无豁免通道」）。
- 工单仍 `FIXING / lockVersion=3`，审计仍 9 行（`p9-audits-after-blocked.json` 与 `p9-audits-before.json` 一致）。**无豁免通道实机生效**。

### 2.5 前端真实点击驱动驳回（截图 34 → 35）

- 打开工单 1 详情页「补丁审核与交付」卡片（截图 33 状态），真实点击「驳回补丁」按钮 → 弹出「驳回补丁（G2）」对话框（`p9-shot34-actions.json`：审核人输入框 `taylor` 只读、理由必填 textarea、提示「驳回保持 FIXING / 返工回 WAITING_REVIEW」）→ 填写理由「沙箱验证未通过（DEPENDENCY_UNAVAILABLE），驳回该补丁版本，待环境修复后重新生成与验证」→ 点击「确认驳回补丁」。
- 接口结果：`POST /api/tickets/1/patch-review` → `200`；工单 `FIXING / lockVersion=4`（`p9-ticket-after-ui-reject.json`）；审核行 id=1 `REJECTED`（reviewer=taylor，`patchSuggestionId=6, patchVersion=1, patchValidationId=12, diffHash=1cce7e40…`）；审计新增 id=15（`p9-audits-after-ui-reject.json`）：

```json
{"id":15,"ticketId":1,"entityType":"PATCH_REVIEW","entityId":1,"action":"PATCH_REJECTED","fromState":"FIXING","toState":"FIXING","actorType":"HUMAN","actor":"taylor","detailJson":"{\"investigationTaskId\":49,\"patchSuggestionId\":6,\"patchVersion\":1,\"patchValidationId\":12,\"diffHash\":\"1cce7e40d06147301302c8e5a0887cbf0b7076ab8ade6b05672177101f46ce99\",\"reason\":\"沙箱验证未通过（DEPENDENCY_UNAVAILABLE），驳回该补丁版本，待环境修复后重新生成与验证\"}","createdAt":"2026-12-25T13:38:25.459"}
```

- 重拍截图 35（`p9-shot35b.log`）：按钮状态 `批准补丁（G2）:disabled / 驳回补丁:disabled / 要求返工:disabled / 确认交付（G3）:disabled`、审核记录表 1 行、交付记录表 0 行、受限原因提示「批准 / 返工受限：当前补丁版本与验证结果已存在审核记录（REJECTED），请生成新补丁版本或重新验证后再审核；交付受限：当前状态为 FIXING，仅 VERIFYING（G2 已批准）可确认交付；按钮禁用状态仅作界面提示，最终以服务端校验为准…」。

### 2.6 驳回后冲突与新版本（`postreject` / `newversion` 步骤，`p9-step-postreject.log`、`p9-step-newversion.log`）

- 工单 `FIXING / lockVersion=4`，审核 1 条，审计 10 行。
- 同元组重复驳回 → `409 PATCH_REVIEW_CONFLICT`（`p9-neg-reject-repeat.json`）；同元组批准 → `409 PATCH_REVIEW_CONFLICT`（`p9-neg-approve-after-reject.json`）；同元组返工 → `409 PATCH_REVIEW_CONFLICT`（`p9-neg-rework-after-reject.json`）；消息均为「当前补丁版本与验证结果已存在审核记录（REJECTED），请生成新补丁版本或重新验证后再审核」。
- `GET /api/tickets/1/patch-review`：`approvalBlockReason=当前补丁版本与验证结果已存在审核记录（REJECTED），请生成新补丁版本或重新验证后再审核`，四标志全 `false`；`GET /patch-delivery` 仍 `404 PATCH_DELIVERY_NOT_FOUND`；重复/冲突调用未新增审计、工单仍 `FIXING / lockVersion=4`。
- 再生成新补丁：`POST /api/investigations/49/patch` → `202`，补丁 `id=7, version=2, READY, glm-4-flash, diff 561 字符`（`p9-v2-generate-final.json`）；其编辑改为 `if (!accountService.isCreditProcessed(notifyId)) { accountService.credit(orderId, amount); accountService.markCreditProcessed(notifyId); }`（同样引用夹具未定义的方法）。
- overview（`p9-overview-after-v2-patch.json`）：候选切到 `#7 v2`、`latestReview` 与 `reviews` 仍为 v1 驳回记录（历史保留）、v2 未验证时 `canApprove=false canReject=false`、`approvalBlockReason=该补丁版本尚未进行沙箱验证`。
- v2 验证 → `id=13, DEPENDENCY_UNAVAILABLE, exitCode=12, 5494ms`（`p9-v2-validate-final.json`，同 2.3 原因）；之后 overview（`p9-overview-after-v2-validation.json`）`canApprove=false canReject=true canRework=false canDeliver=false`，工单仍 `FIXING / lockVersion=4`。

### 2.7 数据库直查（`Phase9Verify.java`，`target/scratch/p9-db-verify.log`）

- 表计数：`patch_suggestion=7`（新增 id=6 task 49 v1、id=7 task 49 v2，均 `READY glm-4-flash`）、`patch_validation=13`（新增 id=12/13 `DEPENDENCY_UNAVAILABLE`）、`ticket_patch_review=1`、`ticket_patch_delivery=0`。
- `ticket_patch_review` id=1：`ticket=1, task=49, patch=6, v=1, validation=12, hash=1cce7e40d06147301302c8e5a0887cbf0b7076ab8ade6b05672177101f46ce99, decision=REJECTED, reviewer=taylor, reason=沙箱验证未通过（DEPENDENCY_UNAVAILABLE），驳回该补丁版本，待环境修复后重新生成与验证, createdAt=2026-12-25T13:38:25`。
- 工单 1：`status=FIXING, lock_version=4, deleted_at=null`；`ticket1_audit_total=10`（新增 id=15 `PATCH_REJECTED`）。
- 假密钥明文命中：`patch=0 validation=0 review=0 audit=0`；后端日志 `BIGMODEL_API_KEY` 字面量 0 命中、`glm-4-plus` 0 出现（`MYSQL_ROOT_PASSWORD` 长度 4 命中 3 处均为 `WorkspaceManager` 日志中的 `root` 子串，非凭据泄漏）。
- 边界：夹具快照 `560cb84` 工作区 `git status --porcelain` 0 行；`docker ps -a --filter label=repopilot.sandbox=true` 计数 0（无残留容器）。

### 2.8 前端页面与截图（真实页面渲染）

| 截图 | 页面状态与实测内容 |
|---|---|
| `docs/screenshots/33-ticket-patch-review-fixing.png` | 工单 1 详情「补丁审核与交付」卡片：`FIXING / lockVersion 4`、最新调查任务 49；候选补丁 #7 v2 `READY`（`glm-4-flash`）+ 沙箱验证 #13 `DEPENDENCY_UNAVAILABLE`（验证错误行只显示消息，不再出现 `-` 前缀）；Diff 摘要与可展开 diff 全文；按钮「批准补丁（G2）」「要求返工」「确认交付（G3）」禁用、「驳回补丁」可用；受限原因提示；审核记录表 1 条「已驳回」（taylor、v1/验证 12、哈希 `1cce7e40…`）；交付记录表为空 |
| `docs/screenshots/34-ticket-patch-reject-dialog.png` | 点击「驳回补丁」后的弹窗「驳回补丁（G2）」：审核人 `taylor` 只读（提示取自顶部「本地操作者」，本地受信标识，非登录认证）、理由必填 textarea、说明驳回保持 `FIXING` / 返工回 `WAITING_REVIEW`、「确认驳回补丁」/「取消」 |
| `docs/screenshots/35-ticket-patch-rejected.png` | 真实点击「确认驳回补丁」后（重拍）：工单 `FIXING / lockVersion 4`；四个按钮全部禁用；受限原因「当前补丁版本与验证结果已存在审核记录（REJECTED）…」；审核记录 1 条；页面审计区首行 `PATCH_REJECTED` / `FIXING → FIXING` / `HUMAN/taylor` |
| `docs/screenshots/36-ticket-patch-v2-after-reject.png` | 驳回后经现有 API 生成 v2 并验证后的卡片：候选切到 #7 v2 / 验证 #13 `DEPENDENCY_UNAVAILABLE`，v1 驳回记录保留在审核记录表，批准/驳回/返工/交付均禁用（同元组已驳回，`approvalBlockReason` 指向「已存在审核记录」） |
| `docs/screenshots/37-ticket-patch-review-backend-unreachable.png` | 页面已加载后停止后端并点击卡片「刷新」：卡片显示错误 Alert `加载补丁审核与交付失败：SERVER_UNAVAILABLE - 无法连接后端服务，请确认后端已启动（http://localhost:8083）` + 1 个「重试」按钮，0 个表格（不渲染空表/不以空态冒充无数据）；其他区块保留已加载内容 |

截图验证方式：`cdp-shot2.mjs` / `cdp-actions-shot.mjs` 在页面内 `Runtime.evaluate` 断言关键文本与按钮状态（`p9-shot33.log`–`p9-shot37.log`、`p9-shot*-actions.json`），并用图像查看逐张核对；截图 35 为评审修复 `approvalBlockReason` 后重拍（`p9-shot35b.log`）。

### 2.9 前端构建与后端测试

- 前端构建（评审修复后最终）：`cd frontend && npm run build` → `vue-tsc --noEmit && vite build` 通过，`✓ 1659 modules transformed`、`✓ built in 14.30s`（仅既有 chunk >500 kB 提示；日志 `target/scratch/frontend-build-phase9.log`）。
- 后端测试：见 §3。

---

## 3. 自动化验证

- 最终全量 `./mvnw -o test`（评审修复后）：**383/383** 通过（`Tests run: 383, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS`，`Total time: 37.926 s`；含需 MySQL 的 `RepoPilotApplicationTests`；日志 `target/scratch/mvn-test-phase9.log`）。
- 较第 8 期 342 增加 41 个：`PatchReviewServiceTest` 19、`PatchDeliveryServiceTest` 16、`PatchReviewControllerTest` 6；`TicketStateMachineTest` 仍 5 个但允许迁移与非法组合用例已更新（新增四条迁移）。
- 评审修复定向重跑：`./mvnw -o test -Dtest='PatchReviewServiceTest,PatchDeliveryServiceTest,PatchReviewControllerTest,TicketStateMachineTest'` → 通过（`target/scratch/mvn-test-phase9-targeted2.log`）。
- 最终打包：评审修复后重新执行 `./mvnw -o -DskipTests package`（日志 `target/scratch/mvn-package-phase9.log`），`target/repopilot-0.0.1-SNAPSHOT.jar` 与当前源码一致。
- 前端构建：见 §2.9。
- 实机脚本：`p9-step-pre.log`、`p9-step-generate.log`、`p9-step-validate.log`、`p9-step-approve.log`、`p9-step-postreject.log`、`p9-step-newversion.log`、`p9-db-verify.log`、`p9-shot33.log`–`p9-shot37.log`（均为原始输出）。

---

## 4. 技能加载记录（mattpocock 系列）

- `setup`：前序阶段已核对，仓库已有 `CLAUDE.md` 与 `docs/agents/{domain,issue-tracker,triage-labels}.md`；本轮**未重复执行** setup。
- `code-review`：**已加载**并执行双轴评审（固定点 `dc8c0c2`，规格 `target/scratch/phase9-spec.md`，两个独立子代理分别执行 Standards 轴与 Spec 轴只读评审）；结论与处置见 §5。
- `diagnosing-bugs`：本轮**未加载**（开发期与实机期未遇到需要疑难排障的异常：唯一两次偏差分别为 `FIXING` 直接交付返回 `INVALID_STATE_TRANSITION`（既有单测预期）与实机前端驳回后受限原因文案顺序问题（直接定位 `approvalBlockReason` 分支顺序并修正），均未进入需要该技能的排障流程）。
- `tdd` / `improve-codebase-architecture`：按约定**未加载、未使用**。
- `cursor/plugins`：本项目**不启用**，未加载。

---

## 5. code-review 双轴（Standards + Spec）结论与处置

评审方式：加载 `code-review` 技能，固定点 `dc8c0c2`，规格 `target/scratch/phase9-spec.md`，两名独立子代理分别执行 Standards 轴与 Spec 轴只读评审；由主代理逐条复核、修复并重跑测试/构建与实机复验。结论：**Standards：PASS WITH FIXES**（HARD 项均为 README 未同步，已补；其余为 judgement call）；**Spec：PASS WITH FIXES**（Missing/Partial/Scope creep/Wrong 逐条处置见下表）。

### 5.1 Standards 轴

**HARD（已修：README 同步）**

| # | 问题 | 处置 |
|---|---|---|
| H1 | README 错误码表缺 5 个新错误码 | 已补 `PATCH_REVIEW_NOT_FOUND / PATCH_DELIVERY_NOT_FOUND / PATCH_NOT_APPROVABLE / PATCH_REVIEW_CONFLICT / PATCH_NOT_DELIVERED` 5 行 |
| H2 | README API 契约表缺 6 个新端点 | 已补 `GET/POST /api/tickets/{id}/patch-review`、`GET /api/tickets/{id}/patch-review/{reviewId}`、`GET/POST /api/tickets/{id}/patch-delivery`、`GET /api/tickets/{id}/patch-delivery/download` |
| H3 | README 数据库表缺两新表及外键规则说明 | 已补 `ticket_patch_review` / `ticket_patch_delivery` 两行，并写明「仅 `ticket_id` 外键、不建补丁/验证外键」与唯一键 |
| H4 | README 第 494 行 `TicketStateMachine`「唯一允许的迁移」清单未含四条新迁移 | 已追加 `FIXING→VERIFYING`、`FIXING→FIXING`（`lock_version++`）、`FIXING→WAITING_REVIEW`、`VERIFYING→RESOLVED` |
| H5 | README 缺第 9 期章节、目录结构、安全基线映射第 20 条、已知限制第 9 期、测试集合与 383 结果、截图 33–37、`docs/evaluation/` 清单 | 已全部补齐（本文件即 `phase9-patch-review-delivery.md`） |

**判定项（judgement call）处置**

| # | 判定项 | 决定与说明 |
|---|---|---|
| J1 | `PatchReviewSupport.sha256Hex` 与 `TicketTextProcessor` 的哈希工具重复 | **保留**：`PatchReviewSupport` 为审核/交付专用解析与哈希绑定组件，避免改动既有工单文本处理器；差异仅方法名与用途 |
| J2 | 写路径校验（`applyReview` / `applyDelivery`）与 `buildView` 的 block reason 文案存在三处近似重复 | **保留**：写路径返回 409 消息、读路径返回 `approvalBlockReason/deliveryBlockReason`，措辞面向不同消费方；已通过单测锁定关键文案（含「无豁免通道」「已存在审核记录」），后续可抽取共享判定对象 |
| J3 | `ready / validationTerminal / passed / sameTuple / ...` 布尔值成串在 `PatchReviewService` 内部传递 | **保留**：为保持 `applyReview` 与 `buildView` 判定口径一致（同一组布尔驱动），重构为小对象会增加改动面；当前单测覆盖充分 |
| J4 | 前端 `sandboxStatusTag / patchStatusTag` 在 `Investigation.vue` 与 `TicketDetail.vue` 重复 | **已修**：抽到 `frontend/src/utils/patchReview.ts`，`Investigation.vue` 改为导入共享实现并删除本地重复与多余类型导入 |
| J5 | 前端 `patchReviewDecisionLabel` 把 `REWORK_REQUESTED` 显示为「已返工」（语义不准：只是要求返工） | **已修**：改为「已要求返工」 |
| J6 | 前端 `diffStats` 把任何 `--- ` 开头行都计为文件头，diff 正文中删除行以 `--- ` 开头（如删除 `-- 注释`）会误判 | **已修**：仅当 `--- ` 行的紧邻下一行以 `+++ ` 开头才计文件数，其余 `+`/`-` 计增删 |
| J7 | `TicketPatchDeliveryMapper.findById` 未被使用 | **已修**：删除该方法，保留 `insert / findLatestByTicketId / findByTicketId` |
| J8 | `PatchDeliveryService.applyDelivery` 中 `validation.getId().equals(delivery.getPatchValidationId())` 恒真（`validation` 已按 id 查出） | **已修**：删除该恒真判断 |
| J9 | `PatchReviewSupport` 同时承载 Spring Bean 方法与静态工具（`sha256Hex`、`deliveryFilename`、`toReviewView` 等） | **保留**：作为审核/交付共享支撑组件，静态工具便于测试与复用；未拆分为两个类 |
| J10 | 两个新 Mapper 的 INSERT 显式写时间戳，与相邻 Mapper 让数据库默认值填充的风格不一致 | **保留**：实体需回读 `created_at / delivered_at` 用于响应与幂等比较，显式写入可保证返回视图时间戳确定 |
| J11 | 前端下载曾用 `window.location.href`，失败时浏览器跳转 JSON 错误页 | **已修**：改为 `fetch(downloadUrl)` → 非 2xx 解析 JSON `message` 并 `ElMessage.error`；成功 `res.blob()` + 临时 `<a download>` 触发下载并 `revokeObjectURL` |

### 5.2 Spec 轴

| 类型 | 评审发现 | 处理 |
|---|---|---|
| Missing | `docs/evaluation/phase9-patch-review-delivery.md` 未创建 | **已修**：已创建本文件 |
| Partial | 路由/工单切换未重置弹窗、表单与 `patchReviewBusy`，可能串写新工单 | **已修**：路由切换 watcher 一并重置 `patchReviewBusy`、`reviewDialogVisible`、`deliveryDialogVisible`、`reviewForm.reviewer/reason`、`deliveryForm.deliveredBy` |
| Partial | 审核人/交付人输入框可自由编辑，与「取自顶部『本地操作者』（本地受信标识）」口径不符 | **已修**：审核人/交付人输入框改为 `readonly`，并附「取自顶部『本地操作者』（本地受信标识，非登录认证）」 |
| Wrong | 重复交付/下载未校验 `diff_bytes`（仅 `download` 校验、重复交付路径未覆盖） | **已修**：把 `diff_bytes == diffText UTF-8 字节数` 校验移入 `artifactProblem`（位于哈希校验之后、文件名校验之前），使重复交付与下载走同一完整复核链；`deliverIdempotentRefusesWhenArtifactChangedAfterDelivery` 追加 `badBytes`（`DIFF_BYTES + 1`）断言 `PATCH_NOT_DELIVERED` 且消息含「字节数」 |
| Wrong | `loadPatchReview` 对 `TICKET_NOT_FOUND` 特殊清空 `patchReviewError`，与「任何加载失败都显示错误 Alert + 重试」不符 | **已修**：去掉 `TICKET_NOT_FOUND` 特殊分支，任何失败都设置 `patchReviewError` 显示 Alert + 重试 |
| Wrong | 下载使用 `window.location.href` | **已修**：见 J11 |
| Wrong（低） | 「已返工」文案误导 | **已修**：见 J5 |
| Scope creep | 状态操作区 `FIXING/VERIFYING/RESOLVED` 引导文案改指向本卡片；批准前增加 `ElMessageBox.confirm` 二次确认 | **保留（合理）**：引导文案避免旧提示与卡片职责冲突；二次确认降低误批准风险，不改变服务端语义 |
| 说明（不改代码） | `GET /api/tickets/{id}/patch-review` 对不存在工单先返回 `404 TICKET_NOT_FOUND`，而非空总览/`PATCH_REVIEW_NOT_FOUND` | **保留**：与全仓库 `requireActive` 先行的既有约定一致（`TicketService`/`ImpactAnalysisService`/`TicketModuleLinkService` 均如此），`PatchReviewServiceTest.getReviewRejectsMissingTicket` 已锁定该行为；已在本文件 §6 与 README 说明 |

### 5.3 评审修复后复查

- 定向测试通过（`PatchReviewServiceTest, PatchDeliveryServiceTest, PatchReviewControllerTest, TicketStateMachineTest`）；全量 383/383 通过；前端 `npm run build` 通过；重新打包 jar。
- 实机复验：修复 `approvalBlockReason` 顺序后重启后端、重跑 `postreject` 步骤与截图 35（`p9-step-postreject.log`、`p9-shot35b.log`），页面受限原因正确显示「已存在审核记录（REJECTED）」且无按钮可点；`p9-db-verify.log` 与数据库状态未因复验改变。
- 未修复项均为上表明确「保留」的判定项，无遗留 HARD/Wrong；未修改 `application.properties` / `pom.xml` / `frontend/package.json`，未做 git 写操作。

---

## 6. 未实测清单（单列）

- **G2 批准（`FIXING→VERIFYING`）、G2 返工（`FIXING→WAITING_REVIEW`）、G3 交付（`VERIFYING→RESOLVED`）、交付后重复交付幂等、下载已交付 `.patch` 的成功路径均未实机走通**：真实 `glm-4-flash` 生成的补丁 v1/v2 引用了夹具中不存在的 `isIdempotent` / `isCreditProcessed` 方法（语义未真正修复 `notifyId` 幂等，且不可编译），沙箱验证因离线 Maven 插件版本缺失为 `DEPENDENCY_UNAVAILABLE` 而非 `PASSED`；按约定不伪造 PASSED、不手写补丁塞库。以上路径由 `PatchReviewServiceTest`（19）、`PatchDeliveryServiceTest`（16）、`PatchReviewControllerTest`（6）、`TicketStateMachineTest` 覆盖。
- **已批准后的冲突与幂等实机路径**：`VERIFYING`/`RESOLVED` 下重复批准幂等 200 不重复写审计、已批准后不同元组/非批准请求 `409 PATCH_REVIEW_CONFLICT`、`RESOLVED` 无交付记录 `409 PATCH_NOT_DELIVERED`、交付/下载时哈希或字节数或文件名不一致 `409 PATCH_NOT_DELIVERED` 仅单测覆盖。
- **`canRework` 实机未启用**：返工仅在验证 `PASSED` 时允许（与批准同门槛），本次真实验证为 `DEPENDENCY_UNAVAILABLE`，页面「要求返工」按钮始终禁用，未实机点击返工弹窗；驳回/返工 `reason` 必填、脱敏与 ≤500 仅单测覆盖（实机驳回理由为正常中文文本）。
- **下载与浏览器交互**：实机只验证了未交付时下载端点 `409`（脚本调用）与卡片「下载已交付 `.patch`」按钮在无交付时不显示；`GET /patch-delivery/download` 成功返回 `text/x-diff` + `Content-Disposition` 与前端 `fetch` + `Blob` 下载未在浏览器真实点击；下载失败（409）时前端 `ElMessage.error` 提示未实机触发；已交付 `.patch` 未被目标仓库 `git apply`（按设计不写目标仓库）。
- **环境原因说明**：夹具仓库 `target/scratch/phase6-payment-demo` 的 `pom.xml` 未固定 Maven 插件版本（第 5 期快照 #10 `secret-scan-fixture` 固定 `3.3.1/3.14.1/3.5.4` 后验证 `PASSED`）；本期未修改夹具（属目标仓库），因此沙箱 `mvn -o` 在插件解析阶段即失败并如实记 `DEPENDENCY_UNAVAILABLE`。若需实机验证 G2/G3 成功路径，需固定夹具 pom 插件版本或在缓存含对应插件版本的 Maven 仓库上重跑，且模型补丁需真实可编译。
- **`GET /api/tickets/{id}/patch-review` 的工单不存在语义**：工单不存在/已删时先返回 `404 TICKET_NOT_FOUND`（沿用 `requireActive` 先行的既有约定），而非空总览或 `PATCH_REVIEW_NOT_FOUND`；`GET /patch-review/{reviewId}` 对不存在/不属于该工单的审核返回 `404 PATCH_REVIEW_NOT_FOUND`。前端对任何加载失败（含 `TICKET_NOT_FOUND`）都显示错误 Alert + 重试，不渲染空表。
- **状态机先行语义**：在 `FIXING` 直接调用交付端点返回 `409 INVALID_STATE_TRANSITION`（状态机先于 G3 业务校验，与既有单测一致），而非 `PATCH_NOT_DELIVERED`；仅 `VERIFYING/RESOLVED` 才进入交付业务校验。
- **无认证与单实例**：`reviewer` / `deliveredBy` 是本地受信字符串（前端只读取自 `repopilot.operator` 并标注「本地受信标识，非登录认证」），无 RBAC/多租户/审批流/双人复核；`TicketMutationLock` 仅单 JVM 内生效，多实例并发下依赖 `status + lock_version` 条件更新与 `ticket_patch_delivery.ticket_id` 唯一键，未做多实例压测；并发批准/交付竞争、乐观锁 `TICKET_CONFLICT` 仅单测覆盖。
- **其他边界**：同一工单只保留一条交付记录（`uk_patch_delivery_ticket`），`RESOLVED` 后不支持再交付新补丁或撤销交付（终态）；`ticket_patch_review` 仅 `ticket_id` 外键，删除工单会级联删除审核/交付记录（审计行保留在 `ticket_audit`）；`diff_bytes` 按 UTF-8 字节数记录与复核，未考虑补丁文本在其它编码下的字节差异；审核/交付记录若对应补丁或验证行被清理不影响审核历史展示（仅记录 id 与哈希）。
- **前端**：`TicketDetail.vue` 行数继续增加（未拆分组件），补丁审核卡片与三个弹窗的浏览器点击仅覆盖「驳回补丁」全流程与「刷新/后端不可达」；批准二次确认弹窗、要求返工弹窗、交付弹窗与下载按钮未做浏览器级真实点击；未做移动端适配与 code splitting。
- **保留的评审 judgement call**：`PatchReviewSupport` 静态工具与 Bean 混合、`sha256Hex` 与 `TicketTextProcessor` 重复实现、写路径校验与 block reason 三处近似文案、布尔值成串传递、Mapper INSERT 显式写时间戳（见 §5.1）。

---

## 7. 变更与仓库状态

- 未做任何 git 写操作（无 commit / push / branch / stash）；HEAD 保持 `dc8c0c2`。
- 变更文件（`git status --porcelain` 与 `git diff --stat` 见交付汇总，本文件与截图 33–37 为新增未跟踪文件）：
  - 后端修改：`src/main/resources/db/schema.sql`（追加两表）、`src/main/java/com/lin/repopilot/common/ErrorCode.java`（5 个错误码）、`src/main/java/com/lin/repopilot/service/TicketStateMachine.java`（4 个动作与迁移）。
  - 后端新增：`model/entity/TicketPatchReview.java`、`TicketPatchDelivery.java`；`mapper/TicketPatchReviewMapper.java`、`TicketPatchDeliveryMapper.java`；`service/PatchReviewSupport.java`、`PatchReviewService.java`、`PatchDeliveryService.java`；`controller/PatchReviewController.java`；`model/dto/{PatchReviewRequest,PatchDeliveryRequest,PatchReviewView,PatchDeliveryView,PatchCandidateView,TicketPatchReviewView}.java`。
  - 测试修改/新增：`TicketStateMachineTest.java`（更新）、`PatchReviewServiceTest.java`、`PatchDeliveryServiceTest.java`、`PatchReviewControllerTest.java`。
  - 前端修改：`frontend/src/api/types.ts`、`frontend/src/views/TicketDetail.vue`、`frontend/src/views/Investigation.vue`（改用共享 tag 函数）。
  - 前端新增：`frontend/src/api/patchReviews.ts`、`frontend/src/utils/patchReview.ts`。
  - 文档/截图：`README.md`（第 9 期章节、目录结构、两表、API 契约、错误码、迁移清单、安全基线第 20 条、已知限制、测试与 383 结果、截图 33–37）、`docs/evaluation/phase9-patch-review-delivery.md`（本文件）、`docs/screenshots/33-ticket-patch-review-fixing.png`、`34-ticket-patch-reject-dialog.png`、`35-ticket-patch-rejected.png`、`36-ticket-patch-v2-after-reject.png`、`37-ticket-patch-review-backend-unreachable.png`。
- 未修改：`application.properties`、`pom.xml`、`frontend/package.json`、既有 Patch API（`/api/investigations/{id}/patch*` 行为不变，旧下载端点不要求批准）。
