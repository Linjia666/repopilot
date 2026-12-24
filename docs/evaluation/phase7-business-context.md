# 第 7 期（业务上下文与代码关联）实机验收、双轴评审与未实测清单

日期：2026-12-24  
基线：`2a5ebcc667d98052d889f8e827ce0721c34e6691`（第 6 期）；本期未做任何 git 写操作，HEAD 保持 `2a5ebcc`。  
范围：4 张新表（`business_module` / `business_asset` / `business_code_ref` / `ticket_business_module`）、业务模块 CRUD、业务资产登记、代码关联（文件路径 + 全限定名，四态校验）、结构化 JSON 导入（逐条报告、幂等/更新/失败隔离）、工单关联业务模块（不改状态机）、前端模块列表/详情与工单详情业务区块。

> 密钥说明：`MYSQL_ROOT_PASSWORD` 仅通过进程环境注入；工单/模块中的合成假密钥 `api_key=ABCDEF1234567890` 仅用于验证脱敏，入库为 `api_key=AB***90`。本文与所有日志均不记录真实密码或 key；本期未调用任何 LLM（未调用 `glm-4-flash` / `glm-4-plus`）。

---

## 1. 实机环境与夹具

| 项 | 值 |
|---|---|
| 后端 | `java -jar target/repopilot-0.0.1-SNAPSHOT.jar`，端口 8083 |
| 前端 | Vite dev server，端口 5174（`/api` 代理到 8083） |
| 浏览器 | Chrome headless，调试端口 9223，截图脚本 `target/scratch/cdp-shot2.mjs` |
| 夹具仓库 | 本地独立 git 仓库 `fixture/mall-pay`（`target/scratch/phase6-payment-demo`，HEAD `560cb84eb0c9367d9098e9f04d3a5ac3a2d9f51f`，不提交项目仓库） |
| 数据库记录 | `repository` id=13（`fixture/mall-pay`）、`repository_snapshot` id=11（commit `560cb84e…`）、`index_job` id=12 `SUCCESS` |
| 工单 | id=1 `BUG-20261224-0001`「支付回调重复通知导致用户重复入账」，状态 `FIXING`、`lockVersion=3`；操作者 `taylor` |
| 演示脚本 | `target/scratch/phase7-demo.mjs`（fetch API）、`p7-secret.mjs`（第 4 次带假密钥导入）、`Phase7Verify.java`（数据库直查，`target/scratch` 下 `java -cp ".;mysql-connector-j-9.4.0.jar" Phase7Verify.java`） |

---

## 2. 实机原始结果

### 2.1 结构化导入（`POST /api/repositories/13/business-modules/import`）

第一次导入（`p7-import-1.json`）→ `200`，`total=2, created=1, updated=0, unchanged=0, failed=1`：

| index | 名称 | 状态 | moduleId | assets | codeRefs | errors |
|---|---|---|---|---|---|---|
| 0 | 支付回调 | `CREATED` | 3 | created 4 | created 3 | `[]` |
| 1 | 坏模块（非法文档链接） | `FAILED` | null | 0/0/0 | 0/0/0 | `["url 仅支持 http/https 协议"]` |

- 「支付回调」落库 4 个资产：`API 支付回调通知接口 (POST /api/pay/notify)`、`DATA_TABLE pay_order`、`PROCESS 支付回调处理流程`、`DOC_LINK 支付回调接入文档 (https://example.com/docs/pay/notify)`；3 条代码关联：`src/main/java/com/mall/pay/controller/PayNotifyController.java` + `com.mall.pay.controller.PayNotifyController.notify` → `FOUND`，`src/main/java/com/mall/pay/service/PayCallbackService.java` + `com.mall.pay.service.PayCallbackService.handle` → `FOUND`，同文件 + `com.mall.pay.service.PayCallbackService.missingMethod` → `NOT_FOUND`（三条 `validatedSnapshotId=11, validatedIndexJobId=12`）。
- 脱敏：首次导入描述含 `api_key=ABCDEF1234567890`，导入后详情（`p7-module-pay-detail-after-import-1.json`）`description` 为 `…配置示例 api_key=AB***90`，全文 `hasPlain=false, hasMask=true`。

第二次相同载荷导入（`p7-import-2-idempotent.json`）→ `200`，`created=0, updated=0, unchanged=1, failed=1`；「支付回调」`UNCHANGED`，assets `unchanged 4`、codeRefs `unchanged 3`；坏模块仍 `FAILED` 且错误相同。

第三次导入（`summary` 变更，`p7-import-3-updated.json`）→ `200`，`created=0, updated=1, unchanged=0, failed=0`；「支付回调」`UPDATED`，assets `updated 1, unchanged 3`，codeRefs `unchanged 3`（未删除未列出项），模块 `lockVersion` 0→1。

第四次导入（`p7-import-4-masked.json`，描述含假密钥）→ `200`，`created=0, updated=1`；assets `unchanged 4`，codeRefs `unchanged 3`；随后 `GET /api/business-modules/3`（`p7-module-pay-final.json`）`lockVersion=2`、`summary` 保留「第二轮更新」、`description` 含 `api_key=AB***90`，响应中 `plainKey=false, mask=true`。

### 2.2 模块/资产/代码关联 CRUD

| 操作 | 结果（原始文件） |
|---|---|
| `POST /api/repositories/13/business-modules` 新建「支付订单」 | `201`，id=4，`lockVersion=0`（`p7-module-order-create.json`） |
| `POST /api/business-modules/4/assets` 新增 API 资产 | `201`，id=13（`p7-module-order-asset-add.json`） |
| `PUT /api/business-modules/4/assets/13`（`operator=alice`） | `200`，`updatedBy=alice`，`detail` 更新（`p7-module-order-asset-update.json`） |
| `DELETE /api/business-modules/4/assets/13` | `200`（`p7-module-order-asset-delete.json`） |
| `POST /api/business-modules/4/code-refs` | `201`，id=10，`FOUND`，`validatedSnapshotId=11/validatedIndexJobId=12/stale=false`（`p7-module-order-ref-add.json`） |
| `PUT /api/business-modules/4/code-refs/10`（改为 `PayCallbackService.handle`，`operator=alice`） | `200`，`FOUND`，`updatedBy=alice`（`p7-module-order-ref-update.json`） |
| 临时代码关联创建/更新/删除 | 新建 `NOT_FOUND` 状态、更新、删除 `200`；临时模块新建 `201`、删除 `200`（`p7-module-temp-delete.json`） |
| 最终「支付订单」详情（`p7-module-order-detail-final.json`） | 1 个资产（id=13）、1 条代码关联（id=10 `PayCallbackService.handle` `FOUND`）、`linkedTicketCount=0`、当前基准快照 11/索引 12 |
| 「支付回调」`POST /api/business-modules/3/revalidate`（`p7-module-pay-revalidate.json`） | `200`，`foundCount=2, notFoundCount=1`，三条关联 `FOUND/FOUND/NOT_FOUND`，基准快照 11/索引 12 |

### 2.3 负向路径

| 请求 | 响应 | 原始文件 |
|---|---|---|
| 同仓库同名模块创建 | `409 MODULE_EXISTS`「同一仓库已存在同名业务模块：支付回调」 | `p7-neg-module-exists.json` |
| 陈旧 `lockVersion=0` 更新模块 | `409 MODULE_CONFLICT`「业务模块已被其他操作修改（当前 lockVersion=1），请刷新后重试」 | `p7-neg-module-conflict.json` |
| 代码关联路径 `../escape.java` | `400 PATH_FORBIDDEN`「路径包含非法片段」 | `p7-neg-code-ref-path.json` |
| `DOC_LINK` 使用 `javascript:alert(1)` | `400 INVALID_PARAMETER`「url 仅支持 http/https 协议」 | `p7-neg-asset-url.json` |
| 不存在模块 999999 | `404 MODULE_NOT_FOUND`「业务模块不存在」 | `p7-neg-module-not-found.json` |
| 不存在资产 999999 | `404 ASSET_NOT_FOUND`「业务资产不存在」 | `p7-neg-asset-not-found.json` |
| 删除被活跃工单关联的模块 3 | `409 MODULE_IN_USE`「业务模块已被 1 个工单关联，拒绝删除，请先解除关联」 | `p7-neg-module-in-use.json` |
| 解除未关联的模块 | `404 MODULE_NOT_FOUND`「工单未关联该业务模块」 | `p7-neg-unlink-missing.json` |

### 2.4 工单关联业务模块（不改状态机 / 不改 `lockVersion`）

- 关联前工单：`FIXING`、`lockVersion=3`（`p7-ticket-before.json`）。
- `POST /api/tickets/1/modules` `{moduleId:3, operator:"taylor"}` → `200`（`p7-ticket-link-1.json`），仍为 `FIXING`、`lockVersion=3`；`businessModules[0]`：`moduleId=3, moduleName=支付回调, assetCount=4, codeRefCount=3, foundCount=2, notFoundCount=1, noIndexCount=0, noSnapshotCount=0, linkedBy=taylor`。
- 重复关联同一模块 → `200`（`p7-ticket-link-duplicate.json`），`p7-audits-after-duplicate-link.json` 最新审计仍只有 1 条 `MODULE_LINKED`（id=9），未重复写审计。
- 从工单侧观察：审计新增 3 行（`ticket_audit` id=9/10/11，`entity_type=BUSINESS_MODULE, entity_id=3`，`from_state=to_state=FIXING`，`actor_type=HUMAN, actor=taylor`）：
  - id=9 `MODULE_LINKED`（首次关联）
  - id=10 `MODULE_UNLINKED`（解除关联；`p7-ticket-unlink.json` 返回 `businessModules=[]`，状态仍 `FIXING`、`lockVersion=3`）
  - id=11 `MODULE_LINKED`（再次关联；`p7-ticket-final.json` 返回 `FIXING`、`lockVersion=3`、`businessModules` 含模块 3）（`p7-audits-final.json` / `p7-audits-new.json`）
- 演示脚本汇总：`AUDIT_BEFORE=4 AUDIT_AFTER=7`；`NEW_ACTIONS=MODULE_LINKED:3:FIXING->FIXING:taylor|MODULE_UNLINKED:3:FIXING->FIXING:taylor|MODULE_LINKED:3:FIXING->FIXING:taylor`（`target/scratch/phase7-demo.log`）。
- 模块列表（`p7-module-list-final.json`，20:44:42 快照）：`GET /api/repositories/13/business-modules` → `total=2`：id=4「支付订单」（`lockVersion=0, assets=1, refs=1, found=1, linked=0`）、id=3「支付回调」（`lockVersion=1, assets=4, refs=3, found=2, notFound=1, linked=1`）；`keyword=支付` 同样 `total=2`（`p7-module-list-keyword.json`）。注：该列表快照早于 20:45:17 的第 4 次脱敏导入，模块 3 其后 `lockVersion=2`（见数据库直查与截图 25）。

### 2.5 数据库直查（`target/scratch/p7-db-verify.txt`，20:45:19）

```
table business_module count=2
table business_asset count=5
table business_code_ref count=4
table ticket_business_module count=1
module id=3 repo=13 name=支付回调 owner=payment-team lock=2 by=taylor/taylor hasPlainKey=false hasMask=true
module id=4 repo=13 name=支付订单 owner=payment-team lock=0 by=taylor/taylor hasPlainKey=false hasMask=false
asset module=3 type=API name=支付回调通知接口 identifier=POST /api/pay/notify url=null
asset module=3 type=DATA_TABLE name=pay_order identifier=pay_order url=null
asset module=3 type=PROCESS name=支付回调处理流程 identifier=null url=null
asset module=3 type=DOC_LINK name=支付回调接入文档 identifier=null url=https://example.com/docs/pay/notify
asset module=4 type=API name=订单查询接口 identifier=GET /api/pay/order/{orderId} url=null
code_ref module=3 path=src/main/java/com/mall/pay/controller/PayNotifyController.java qn=com.mall.pay.controller.PayNotifyController.notify keyLen=64 status=FOUND snap=11 job=12
code_ref module=3 path=src/main/java/com/mall/pay/service/PayCallbackService.java qn=com.mall.pay.service.PayCallbackService.handle keyLen=64 status=FOUND snap=11 job=12
code_ref module=3 path=src/main/java/com/mall/pay/service/PayCallbackService.java qn=com.mall.pay.service.PayCallbackService.missingMethod keyLen=64 status=NOT_FOUND snap=11 job=12
code_ref module=4 path=src/main/java/com/mall/pay/service/PayCallbackService.java qn=com.mall.pay.service.PayCallbackService.handle keyLen=64 status=FOUND snap=11 job=12
link ticket=1 module=3 ticketStatus=FIXING ticketLock=3 linkedBy=taylor
link_audit MODULE_LINKED FIXING->FIXING actor=HUMAN/taylor cnt=2
link_audit MODULE_UNLINKED FIXING->FIXING actor=HUMAN/taylor cnt=1
ticket1_audit_total=7
```

---

## 3. 自动化验证（code-review 修复后重跑）

- 后端全量 `./mvnw -o test`（日志 `target/scratch/mvn-test-phase7.log`）：

```
[INFO] Tests run: 296, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
[INFO] Total time:  43.302 s
```

较第 6 期 256 增加 40 个：`BusinessModuleServiceTest` 15、`BusinessModuleImportServiceTest` 12、`TicketModuleLinkServiceTest` 6、`BusinessModuleControllerTest` 6、`TicketServiceTest` 17→18（+1）；旧 256 个测试全部保留通过。

- 前端构建（日志 `target/scratch/frontend-build-phase7.log`）：`cd frontend && npm run build`（`vue-tsc --noEmit && vite build`）→ `✓ 1655 modules transformed`、`✓ built in 18.08s`；仅既有 Element Plus 全量引入导致的 chunk >500kB 提示（`index-BcBTIFMW.js 1,209.17 kB │ gzip: 386.79 kB`）。
- 评审修复前初版全量为 292/292；评审修复后新增 4 个用例并重跑为 296/296。

---

## 4. 截图（真实页面）

| 文件 | 内容 |
|---|---|
| `docs/screenshots/24-business-module-list.png` | 业务模块列表（仓库 13）：2 行（支付订单 id=4、支付回调 id=3 及资产/代码关联/校验/关联工单计数），新建/导入 JSON/查看/删除入口 |
| `docs/screenshots/25-business-module-detail.png` | 模块 3 详情：`lockVersion=2`、当前基准快照 11/索引 12、4 个资产、3 条代码关联（FOUND/FOUND/NOT_FOUND 标签）、关联工单 1 |
| `docs/screenshots/26-business-import-report.png` | 导入 JSON 对话框：逐条报告（`支付回调` `UNCHANGED` 0/0/4 与 0/0/3；`坏模块` `FAILED`，错误“url 仅支持 http/https 协议”）、汇总 created 0/updated 0/unchanged 1/failed 1 |
| `docs/screenshots/27-ticket-detail-business-modules.png` | 工单 1 详情「业务模块（1）」区块：说明“仅作业务上下文展示，不注入调查提示词、不作为证据”、模块卡片、解除关联、审计 7 行（含新增 3 行 `MODULE_LINKED/UNLINKED`） |
| `docs/screenshots/28-module-list-backend-unreachable.png` | 停止后端后模块列表：`加载业务模块列表失败：SERVER_UNAVAILABLE - 无法连接后端服务…` + 重试按钮，不显示空表格/“暂无”占位 |

---

## 5. git 状态（未做任何 git 写）

- `git rev-parse HEAD`：`2a5ebcc667d98052d889f8e827ce0721c34e6691`。
- 工作区变动（2026-12-24 21:00 采集）：`git diff --stat` 为 16 个已跟踪文件改动、687 insertions(+)、47 deletions(-)（`README.md`、`docs/evaluation/phase6-ticket-center.md`、`frontend/src/api/types.ts`、`router/index.ts`、`RepoDetail.vue`、`RepoList.vue`、`TicketDetail.vue`、`ErrorCode.java`、`GlobalExceptionHandler.java`、`CodeSymbolMapper.java`、`SnapshotMapper.java`、`TicketDetailView.java`、`TicketService.java`、`schema.sql`、`TicketServiceTest.java`、`TicketWorkflowServiceTest.java`）；`git status --porcelain=v1` 另有 46 项未跟踪文件（后端 4 实体、18 DTO、4 Mapper、4 Service、2 Controller、4 测试类，前端 3 文件，5 张截图，本文档）。
- `docs/evaluation/phase6-ticket-center.md` 为工作区中既有的排版差异（表格对齐/行尾空格，`git diff -w` 仅 6 insertions / 3 deletions），不属于第 7 期内容修改，保留未动。
- 受保护三文件 `src/main/resources/application.properties`、`pom.xml`、`frontend/package.json` 与 `2a5ebcc` diff 为 0；未提交、未推送、未做任何 git 写操作。
- 夹具工作区 `HEAD=560cb84eb0c9367d9098e9f04d3a5ac3a2d9f51f`、`git status --porcelain` 0 行；服务与浏览器已停止（8083/5174/9223 无 LISTENING）；临时 Chrome profile `target/scratch/chrome-profile-phase7` 已删除。
- 未修改 `TicketStateMachine` / `TicketWorkflowService` / `Investigation*`；未调用任何 LLM；密码与 key 仅在进程环境，未落盘或打印。

---

## 6. code-review 双轴（Standards + Spec）结论与修复情况

评审技能：已加载 `code-review`（基线 `2a5ebcc`，规格 `target/scratch/phase7-spec.md`）并执行双轴评审；HARD 项已在代码中修复并补测，修复后全量 296/296 通过。

### 6.1 Standards 轴

| 级别 | 发现 | 处理 |
|---|---|---|
| HARD | 删除模块时以全部关联行（含已逻辑删除工单）判定 `MODULE_IN_USE`，且 `ticket_business_module.module_id` 为 `ON DELETE RESTRICT`，已删工单的历史关联会永久阻止删除模块 | 已修复：新增 `TicketBusinessModuleMapper.countActiveByModuleId`（仅统计未删除工单）判断 `MODULE_IN_USE`；删除前 `deleteByModuleId` 清理仅属已逻辑删除工单的历史关联行；`BusinessModuleServiceTest` 更新并新增 `deleteModuleClearsHistoricalLinksOfSoftDeletedTickets` |
| HARD | `TicketService.updateTicket` 允许修改 `repositoryId`，工单已关联业务模块时会与模块仓库不一致 | 已修复：更改 `repositoryId` 且 `businessModuleService.hasLinkedModules(id)` 时返回 `400 INVALID_PARAMETER`（提示先解除业务模块关联）；新增 `TicketServiceTest.updateTicketRejectsRepositoryChangeWhenBusinessModulesLinked` |
| MEDIUM | 导入服务仅在 `repoLock` 外校验仓库存在，并发删除仓库时事务内可能外键失败返回 500，且后续条目继续处理 | 已修复：每个模块事务内先 `repositoryMapper.findById` 复查，不存在则抛 `NOT_FOUND` 使该条目 `FAILED`；新增 `repositoryDisappearingDuringImportFailsItemWithoutWrites` |
| MEDIUM | 导入载荷内重复模块名/资产自然键大小写敏感，与数据库 `utf8mb4_0900_ai_ci` 唯一键行为不一致 | 已修复：`seenNames`、`assetKeys` 与错误文案统一 `toLowerCase(Locale.ROOT)`；新增 `duplicateModuleNamesAreDetectedCaseInsensitively` |
| MEDIUM | 代码关联路径清理后才校验，含控制字符的原始路径被“清洗后接受”而非拒绝 | 已修复：`BusinessContextSupport.validateCodeRef` 先拒绝原始路径中 `< 0x20`/`0x7f` 控制字符（`PATH_FORBIDDEN`）；测试补充 `src/A\u0001.java` |
| MEDIUM | `TicketDetail.vue` 关联候选固定 `size:100`，仓库模块超过 100 个时截断 | 已修复：`loadLinkCandidates` 循环分页（`size=100` 直到 `pageNo > totalPages`）加载全部后再过滤已关联模块 |
| LOW | 导入失败项计数/无用 `if (created.id)`、恒假 `existing.getRepositoryId() == null` 分支、测试中冗余断言 | 已修复：清理上述分支与断言 |
| LOW（保留） | `BusinessModuleService.java` 约 528 行职责偏多（Divergent Change）；DTO 四计数重复（Data Clumps）；字符串状态与重复 switch；若干未使用方法（`BusinessContextSupport.requireMulti`、`TicketBusinessModuleMapper.findByModuleId/countByTicketId`、`BusinessCodeRefMapper.countByModuleId`）；`TicketDetailView` 旧 29 参兼容构造器仅测试使用；模块列表/导入/重新校验存在 N+1 查询；`revalidate` 无 `operator` 参数 | 保留：属结构/权衡项，不影响功能与安全；`revalidate` 规格未要求 body/operator，按规格保留；旧构造器用于保持旧测试源码兼容 |
| 核对通过 | 全部新增表 `CREATE TABLE IF NOT EXISTS`、无 `ALTER`；SQL 全部参数化；导入与写入文本经 `TicketTextProcessor` 清洗/脱敏与长度上限校验；`DOC_LINK` 仅 http/https 且拒绝 `javascript:`；代码关联不存 `code_symbol.id`；写操作均校验 `operator`；未引入 MQ/向量库/图数据库/RBAC；未改状态机/调查提示词；前端无 `v-html`；旧 API 与非法 JSON 行为兼容；受保护三文件 diff 为 0 | — |

### 6.2 Spec 轴（第 7 期清单）

| 级别 | 发现 | 处理 |
|---|---|---|
| HARD | 缺少 `docs/evaluation/phase7-business-context.md`、`README.md` 未更新第 7 期（且旧文仍称“业务上下文未实现”、外键说明未含新增 `RESTRICT`） | 已修复：新增本文档并更新 `README.md`（第 7 期章节、表、API、错误码、前端、测试数、限制、截图 24–28、外键说明与旧文字修正） |
| MEDIUM | 导入事务内仓库消失、载荷内重复键大小写、控制字符路径、关联候选 100 上限 | 已修复（见 §6.1 对应项，均有单测/代码修复） |
| LOW | 前端仅覆盖列表/详情/导入/工单业务区块/后端不可达截图，新建/编辑/删除/资产/代码关联对话框未截图 | 保留为未实测项（§7） |
| 核对通过 | 4 表与列/唯一键/索引/外键口径、四态校验与 `stale`、API 路径与状态码（201/200/400/404/409）、8 个新错误码、导入逐条报告与幂等/合并语义、工单关联审计只追加且不改状态/`lock_version`、`TicketDetailView.businessModules`、前端路由与“连不上不冒充空列表”、截图 24–28、未调用 LLM | — |

---

## 7. 未实测清单（单列）

以下分支/场景由单元测试或 Mock 覆盖，**未在真实运行环境中触发**：

1. 并发写入触发的 `MODULE_CONFLICT`、`MODULE_EXISTS`、`ASSET_EXISTS`、`CODE_REF_EXISTS`、`DuplicateKeyException` 实机请求（单测 Mock 覆盖）。
2. 导入单个条目事务中途失败的整体回滚（例如插入模块后插入资产失败）实机注入；仅单测 Mock 事务覆盖“失败项不写入、计数为 0”。
3. 导入时仓库并发被删除的 `repositoryDisappearingDuringImportFailsItemWithoutWrites` 实机路径（单测覆盖）。
4. 代码关联 `NO_INDEX`（有快照无 SUCCESS 索引）与 `NO_SNAPSHOT`（仓库无快照）实机创建/导入；实机只覆盖 `FOUND` / `NOT_FOUND`，其余两态由 `BusinessModuleServiceTest` 覆盖。
5. 生成新快照/新索引后 `validatedSnapshotId/validatedIndexJobId` 过期导致 `stale=true` 的界面展示与重新校验后 `stale=false`（实机只有一个快照 11 / 索引 12，`stale` 恒为 false；单测通过换基准覆盖）。
6. 仓库模块数超过 100 时工单详情「关联业务模块」选择器的多页加载实机（修复后循环分页仅经代码走查与类型检查，未构造 >100 模块数据实机验证）。
7. 业务模块处于 `OPEN/INVESTIGATING/WAITING_REVIEW/REJECTED` 等其他工单状态时的关联/解除；实机仅验证 `FIXING` 工单 1。
8. 控制字符路径（如 `src/A\u0001.java`）通过 HTTP API 返回 `400 PATH_FORBIDDEN` 的实机请求（单测覆盖；实机验证的是 `../escape.java`）。
9. 导入载荷顶层 `modules` 为空/超过 50、单模块 `assets > 50` / `codeRefs > 100`、缺失 `operator`、仓库不存在等顶层校验的 HTTP 实机请求（单测覆盖）。
10. 前端新建模块、编辑模块、删除模块、资产新增/编辑/删除、代码关联新增/编辑/删除对话框以及错误提示的截图与手工交互（截图仅覆盖列表、详情、导入报告、工单业务区块与后端不可达状态）。
11. 多个浏览器/多实例并发下 `RepositoryMutationLock`、`TicketModuleLinkService` 的 `ticketLock → repoLock` 互斥与幂等（仅在单 JVM 内生效，未做多实例压测）。
12. `POST /api/business-modules/{id}/revalidate` 在无可用索引/无快照下的实机请求（单测覆盖）；实机只验证正常重新校验 `FOUND 2 / NOT_FOUND 1`。
13. `TicketDetailView` 旧 29 参兼容构造器与旧测试调用路径的实机运行（仅编译与单测覆盖）。
14. 真实 GitHub 仓库上的业务模块/导入/关联全链路（本期沿用本地 `fixture/mall-pay` 夹具）。

---

## 8. 技能加载记录与交付核对

- `setup-matt-pocock-skills`：已加载核对，`docs/agents/` 产物沿用既有，未重复执行 setup。
- `diagnosing-bugs`：本期未加载（无缺陷诊断阶段）。
- `code-review`：已加载并执行双轴评审（基线 `2a5ebcc`、规格 `target/scratch/phase7-spec.md`）；HARD 项全部修复并补测后交付。
- 未做任何 git 写操作（HEAD 保持 `2a5ebcc`）；未修改 `application.properties`、`pom.xml`、`frontend/package.json`。
- 未写入 `MYSQL_ROOT_PASSWORD` 到磁盘/日志/文档；本期未调用任何 LLM，默认模型配置未改动。
- 全量 `mvn test` 296/296 通过；前端 `npm run build` 通过；旧 256 个测试保留通过。
