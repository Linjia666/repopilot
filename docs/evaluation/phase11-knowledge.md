# Phase 11 知识沉淀 — 实机验收与评审记录

- 验收日期：2026-12-26
- RepoPilot 基线：`26d2a2070634226183ada4354ba49fd77753ed2b`（Phase 10 已提交，431 测试全绿）
- 最终 HEAD：**仍为 `26d2a20`**（RepoPilot 仓库未做任何 commit / branch / tag / reset 等 git 写操作）
- 未改动：`src/main/resources/application.properties`、根 `pom.xml`、全部既有表结构（只追加 `CREATE TABLE IF NOT EXISTS`，无 `ALTER`）、全部既有测试文件（`git diff -- src/test` 为 0 行；新增测试全部为新文件）
- 纪律：**未执行 `mvn clean`**（`target/scratch` 历史证据完整保留）；Maven 统一限堆 `-Xmx512m` 且不与前端构建并行；默认模型 `glm-4-flash`，未调用 `glm-4-plus`（两份后端日志命中均为 0）；`BIGMODEL_API_KEY` / `MYSQL_ROOT_PASSWORD` 只从进程环境读取，未落文件、未打印；`manual-*` 补丁来源全部明示，绝不冒充模型产出
- 技能：mattpocock `setup` 已核对不重复；`code-review` **已加载**并完成 Standards / Spec 双轴评审；`diagnosing-bugs` 未加载（异常均直接定位修复）；`tdd` / `improve-codebase-architecture` 未加载未使用；`cursor/plugins` 未启用

## 1. 范围与设计落实

| 方向 / 约束 | 落实情况 |
| --- | --- |
| 新增 `knowledge_entry`、`knowledge_ref` 两表，只 `CREATE TABLE IF NOT EXISTS`，不 ALTER 旧表 | `schema.sql` 末尾追加两表；旧表零改动 |
| `RESOLVED` 工单生成 `DRAFT`，人工编辑后发布 `PUBLISHED`，未发布不参与检索展示 | G3 交付事务提交后由 `PatchDeliveryService` 可选 setter 钩子幂等生成 `DRAFT`；显式补偿端点 `POST /api/tickets/{id}/knowledge-draft`；`PUBLISHED` 只读且不可重复发布；相似推荐与公开检索 SQL 与 Java 双重强制 `status='PUBLISHED'`；管理列表是唯一可列出 `DRAFT` 的接口 |
| 相似检索用 MySQL 关键词 + 错误指纹匹配，不上向量库/ES | `error_fingerprint` 精确匹配 + 确定性关键词 `LOCATE`（`title` 命中 ×3、根因/修复/验证正文命中 ×1），无向量/ES/FULLTEXT；指纹匹配恒排最前；严格同仓库、排除自身；默认 `limit=5`、最大 20；无指纹且关键词 0 命中直接返回空不硬凑 |
| 仅参考、不注入调查 prompt、不算证据，必须有隔离测试证明 | `KnowledgeIsolationTest` 6 个用例：真实 `InvestigationReportValidator` 拒绝知识伪路径/未读取行号证据、`ReportEvidenceItem` 无知识字段、6 个调查上下文类反射零知识依赖、工具箱 7 个只读工具不变、mock `InvestigationLlmClient` 的 `InvestigationWorker.runJob` 捕获全部 `ChatRequest` 无已发布知识哨兵串（同时证明相似检索能命中该哨兵知识） |
| 知识内容脱敏，沿用现有工具 | 全部文本经 `TicketTextProcessor`（去 ANSI/OSC/控制字符）+ `SecretScanner.redactText` + 长度限制；命中脱敏置 `redaction_applied=true`；原文不落库/不返回/不打日志；发布前二次脱敏复核 |
| 操作人本地标识非认证 | `editedBy` / `publishedBy` 经 `requireActor` 清洗脱敏限长；前端编辑页、发布确认框与详情页均明示「本地标识，非登录认证」 |
| G1/G2/G3 规则不变、旧测试零删改、不改 `application.properties` | 状态机与 G1/G2/G3 校验逻辑零改动；`PatchDeliveryService` 保留 11 参构造器；`git diff -- src/test` 为 0 行；配置文件零改动 |
| 本期知识功能零 LLM 调用 | `KnowledgeService`、`KnowledgeKeywordExtractor`、`KnowledgeController` 均无 LLM 依赖（隔离测试反射验证）；仅实机构造 `RESOLVED` 工单时按方案 A 调用正式 `start-investigation` |

## 2. 表结构与关键实现

### 2.1 `knowledge_entry`（主表）

`id`、`source_ticket_id`（NOT NULL、UNIQUE `uk_knowledge_source_ticket`、FK `bug_ticket(id) ON DELETE CASCADE`）、`source_task_id`（普通 BIGINT 无 FK）、`repository_id`（FK `repository(id) ON DELETE CASCADE`）、`error_fingerprint CHAR(64) NULL`（复制来源工单并归一为小写）、`title VARCHAR(200)`、`root_cause TEXT`、`fix_summary TEXT`、`verification_summary TEXT`、`status VARCHAR(16)`（仅 `DRAFT` / `PUBLISHED`）、`redaction_applied TINYINT(1)`、`edited_by VARCHAR(64)`、`published_by VARCHAR(64)`、`published_at DATETIME`、`lock_version INT`、`created_at/updated_at`；索引 `(repository_id, status, error_fingerprint)`、`(status, updated_at)`。

### 2.2 `knowledge_ref`（关联来源对象表）

`id`、`knowledge_id`（FK `knowledge_entry(id) ON DELETE CASCADE`）、`ref_type VARCHAR(32)`（`INVESTIGATION_TASK` / `PATCH_SUGGESTION` / `PATCH_VALIDATION` / `PATCH_REVIEW` / `PATCH_DELIVERY` / `TEST_QUALITY_SUMMARY` / `G1_COMMENT`）、`ref_id BIGINT`（普通列无旧表 FK，避免旧数据清理级联误删已发布知识）、`ref_label VARCHAR(500)`（脱敏快照说明）、`sort_order`、`created_at`；唯一 `(knowledge_id, ref_type, ref_id)`，索引 `(ref_type, ref_id)`。

### 2.3 关键服务行为

- **草稿预填**：根因来自最新 `CONCLUDED` 调查 `report_json`（`problemRestatement` + 最多 5 条 `rootCauseHypotheses`）与 G1 `ROOT_CAUSE_CONFIRM` 评论；修复摘要来自交付补丁版本 / `model_name` 与 `edits_json` 的 `rationale`（缺失时回退 `validation_json.filesChanged`）；验证结论来自交付关联 `patch_validation`、Phase 10 `test_quality_summary`（`NOT_AVAILABLE` 如实写原因与「未据此判定通过」，不伪造 0 失败）及 `delivered_at`；不保存 `stack_log` 原文。
- **幂等与并发**：`ensureDraftFromResolvedTicket` 在 `TicketMutationLock` 内执行，已有条目直接返回、不覆盖人工编辑或 `PUBLISHED`；并发插入撞 `uk_knowledge_source_ticket` 时捕获 `DuplicateKeyException` 并返回已存在条目。
- **编辑/发布**：`PUT` 仅允许 `DRAFT` 且校验 `lock_version`；`POST .../publish` 仅允许 `DRAFT`、校验必填字段与 `lock_version`、发布前对库内文本再跑 `SecretScanner.redactText`（若仍能检出变化则 400 拒绝）；状态更新与 `ticket_audit`（`entity_type='KNOWLEDGE_ENTRY'`，`action` 为 `KNOWLEDGE_DRAFT_CREATED` / `KNOWLEDGE_UPDATED` / `KNOWLEDGE_PUBLISHED`）同事务。
- **G3 钩子**：`PatchDeliveryService` 保留 11 参构造器，`@Autowired(required=false) setter` 注入 `KnowledgeService`；在交付事务提交后、`reviewService.getOverview` 前调用 `ensureDraftFromResolvedTicket`；异常仅记录异常类名（不输出内容），不影响交付结果；重复幂等交付也会调用钩子实现自愈。
- **错误码**：`KNOWLEDGE_ENTRY_NOT_FOUND(404)`、`KNOWLEDGE_TICKET_NOT_RESOLVED(409)`、`KNOWLEDGE_STATE_INVALID(409)`、`KNOWLEDGE_CONFLICT(409)`。

## 3. 实机演示（方案 A，两笔演示工单）

### 3.1 环境与前置

- 后端以新打包 jar（`target/repopilot-0.0.1-SNAPSHOT.jar`）启动，`BIGMODEL_API_KEY`、`MYSQL_ROOT_PASSWORD` 仅从进程环境注入；Docker Desktop 29.7.2 运行中，镜像 `repopilot-sandbox-maven:17`；MySQL 8 既有库 `repopilot`。
- 后端启动时 `schema.sql` 自动创建 `knowledge_entry`、`knowledge_ref`（JDBC 只读核对表名与 16 列存在）。
- 工单 1（`BUG-20261224-0001`，`FIXING / lock=4`，`error_fingerprint=37d4360c0260…`）与工单 3（`BUG-20261226-0001`，`FIXING / lock=3`，`error_fingerprint=NULL`）全程未修改，用于相似展示与负向核验。

### 3.2 工单 #4 全流程（主演示，发布 `PUBLISHED`）

原始证据：`target/scratch/p11-ticket-create.json`、`p11-ticket-start-inv.json`、`p11-ticket-after-inv.json`、`p11-task-51.json`、`p11-ticket-confirm.json`、`p11-validate-start.json`、`p11-validation.json`、`p11-patch-review.json`、`p11-delivery.json`、`p11-ticket-after-delivery.json`、`p11-knowledge-draft-auto.json`、`p11-edit-redaction.json`、`p11-edit-clean.json`、`p11-publish.json`、`p11-db-verify.log`。

| 步骤 | 接口 / 动作 | 实测结果 |
| --- | --- | --- |
| 1. 创建工单 | `POST /api/tickets`（repo 13、snapshot 12、复用工单 1 已脱敏堆栈文本，标题「支付回调重复通知导致重复入账（Phase 11 知识沉淀演示）」） | **201**，工单 **id=4**、`BUG-20261226-0002`、`OPEN / lock=0`、`error_fingerprint=37d4360c026072d7b08077b8c69ac20404ce10ce406336b252b320884311ab7a`（与工单 1 完全一致） |
| 2. 首次正式调查 | `POST /api/tickets/4/start-investigation` `{operator:"phase11-demo"}` | **200**，`INVESTIGATING`，关联任务 **#51**；首次即成功，**未使用补跑** |
| 3. 调查结论 | 轮询 `GET /api/tickets/4` 与 `GET /api/investigations/51` | 任务 #51 `CONCLUDED`，模型 **`glm-4-flash`**，7 轮 / 6 次工具调用 / 20936ms；工单自动进入 `WAITING_REVIEW`；报告识别 `PayCallbackService.handle` 缺少 `notifyId` 幂等校验（有效证据 `PayCallbackService.java:15-19`） |
| 4. G1 根因确认 | `POST /api/tickets/4/confirm-root-cause` `{reviewer:"phase11-demo", comment:"根因确认：PayCallbackService.handle 缺少 notifyId 幂等校验…"}` | **200**，工单 `FIXING / lock=3`，评论 id=4 |
| 5. manual 补丁构造（明示来源） | JDBC 插入 1 行 `patch_suggestion`（task=51、v1、`status='READY'`、`model_name='manual-knowledge-demo-fix'`，`diff_text` 复用 Phase 10 已 `PASSED` 的 v3 修复 diff，`edits_json` 含 `ConcurrentHashMap.newKeySet()` 幂等 rationale，`validation_json.filesChanged`） | **patch id=13**，`diffLen=1063`；仅构造补丁文本，未手写任何工单状态/验证/审核/交付 |
| 6. 正式沙箱验证 | `POST /api/investigations/51/patch/validate?version=1` | **202** `PENDING` → 轮询 `GET /api/investigations/51/patch/validation` → 验证 **#19 `PASSED`**，退出码 0，耗时 **28450ms**（真实 Docker 沙箱离线执行 `git apply` / `mvn -o compile` / `mvn -o test`） |
| 7. G2 批准 | `POST /api/tickets/4/patch-review` `{decision:"APPROVED", reviewer:"phase11-demo", reason:"…"}` | **200**，工单 `VERIFYING`，审核记录 **#2 `APPROVED`** |
| 8. G3 交付 | `POST /api/tickets/4/patch-delivery` `{deliveredBy:"phase11-demo"}` | **200**，工单 **`RESOLVED / lock=5`**，交付记录 **#1**（`repopilot-ticket-4-patch-v1.patch`）；**自动触发知识 DRAFT 生成** |
| 9. 自动草稿 | `GET /api/knowledge-entries/1` | 知识 **id=1**、`status=DRAFT`、`lock=0`、`redactionApplied=false`、来源工单 #4、`error_fingerprint` 64 位；根因含「问题重述 / 根因假设 / 根因确认补充」；修复摘要含「交付补丁：v1（来源：manual-knowledge-demo-fix）」与 rationale；验证结论含「沙箱验证：PASSED（退出码 0）/ 测试质量：PASSED（总数 4，通过 3，失败 0，错误 0，跳过 1）/ 交付时间：2026-12-26 20:45:17」；**7 条 `knowledge_ref`**（任务 #51、补丁 #13、验证 #19、审核 #2、交付 #1、测试质量 #6、G1 评论 #4） |
| 10. 编辑（脱敏命中用例） | `PUT /api/knowledge-entries/1`（`lockVersion=0`，`editedBy=phase11-demo`，修复摘要追加 `调试残留：token=ghp_ABCDEFGHIJKLMNOPQRSTUVWX12`） | **200**，`lock=1`，`redactionApplied=true`，响应中该行变为 **`调试残留：token=gh***12`**，原始 `ghp_…` 在响应 JSON 中 **0 命中** |
| 11. 编辑（最终干净内容） | `PUT /api/knowledge-entries/1`（`lockVersion=1`，标题「支付回调重复通知幂等修复（PayCallbackService）」，补充覆盖率 `NOT_AVAILABLE` 与 manual 来源说明） | **200**，`lock=2`，`status=DRAFT`，`redactionApplied=true`（一旦命中保留标记），响应无 `ghp_` |
| 12. 发布 | `POST /api/knowledge-entries/1/publish` `{operator:"phase11-demo", lockVersion:2}` | **200**，`status=PUBLISHED`、`lock=3`、`publishedBy=phase11-demo`、`publishedAt=2026-12-26T20:45:44.8479169`、`editedBy=phase11-demo` |

### 3.3 工单 #7 流程（保留未发布 `DRAFT #2` 用于负向与草稿页演示）

说明：上限内共使用 **2 次** `glm-4-flash` 调查（首次任务 #51 已成功；第 2 次任务 #52 不是失败补跑，而是为保留一条真实 `DRAFT` 知识以实机验证管理列表草稿展示、草稿编辑页与「未发布不参与相似检索」负向路径）。原始证据：`target/scratch/p11-ticket7-create.json`、`p11-ticket7-after-inv.json`、`p11-task-52.json`、`p11-ticket7-confirm.json`、`p11-ticket7-flow.json`、`p11-knowledge-draft2-auto.json`、`p11-draft2-edits.json`。

| 步骤 | 实测结果 |
| --- | --- |
| 创建工单 #7 | **201**，id=7、`BUG-20261226-0005`、repo 13、snapshot 12、同堆栈 → `error_fingerprint` 与工单 1/4 相同 |
| 第 2 次正式调查（任务 #52） | `glm-4-flash`，4 轮 / 3 次工具 / 14395ms，`CONCLUDED`；工单自动 `WAITING_REVIEW` |
| G1 | **200**，`FIXING / lock=3`，评论 id=5 |
| manual 补丁（明示来源） | 插入 `patch_suggestion` **id=14**（task=52、v1、`model_name='manual-knowledge-demo-fix-2'`，复用 v3 diff） |
| 沙箱验证 | **#20 `PASSED`**，退出码 0，耗时 **27932ms** |
| G2 / G3 | 审核 **#3 `APPROVED`** → 交付记录 **#2** → 工单 **`RESOLVED / lock=5`** |
| 自动草稿 #2 | 知识 **id=2**、`status=DRAFT`、`lock=0`、`redactionApplied=false`、来源工单 #7、7 条 `knowledge_ref`（任务 #52、补丁 #14、验证 #20、审核 #3、交付 #2、测试质量 #7、G1 评论 #5）；验证摘要含「测试质量：PASSED（总数 4，通过 3，失败 0，错误 0，跳过 1）」与交付时间 `2026-12-26 20:47:56` |
| 编辑（脱敏命中 + 干净内容） | 第一次 `PUT`（`lockVersion=0`，注入 `token=ghp_ZZZZZZZZZZZZZZZZZZZZZZZZ88`）→ **200** `lock=1`、`redactionApplied=true`、响应仅见 `gh***88`、原文 0 命中；第二次 `PUT`（`lockVersion=1`，干净内容，标题「支付回调重复通知幂等修复（草稿·待复核）」）→ **200** `lock=2`、仍为 `DRAFT`（**未发布**） |

### 3.4 负向路径逐项实测

原始证据：`target/scratch/p11-negatives-prepublish.json`、`p11-postpublish.json`、`p11-with-draft-and-published.json`、`p11-db-verify.log`、`p11-postreview-smoke.json`。

| 负向项 | 请求 | 实测结果 |
| --- | --- | --- |
| 非 `RESOLVED` 工单不能生成草稿 | `POST /api/tickets/1/knowledge-draft` | **409 `KNOWLEDGE_TICKET_NOT_RESOLVED`**（工单 1 保持 `FIXING`） |
| 同上（最新候选编译失败的工单 3） | `POST /api/tickets/3/knowledge-draft` | **409 `KNOWLEDGE_TICKET_NOT_RESOLVED`**（工单 3 保持 `FIXING`） |
| 软删工单 | `POST /api/tickets/2/knowledge-draft` | **404 `TICKET_NOT_FOUND`** |
| 未发布草稿不出现在相似推荐 | 发布前 `GET /api/tickets/1/similar-knowledge`（草稿 #1 指纹与关键词均命中） | **200 `items=[]`**，`fingerprintPresent=true`、`keywordCount=8` |
| 未发布草稿不出现在公开检索 | 发布前 `GET /api/knowledge-entries/search?errorFingerprint=37d4…` | **200 `items=[]`** |
| 相似推荐排除来源工单自身 | 发布前 `GET /api/tickets/4/similar-knowledge` | `items=[]` |
| 发布后保留未发布草稿 #2 仍不展示 | 有 `DRAFT #2`（同指纹同关键词）时 `GET /api/tickets/1/similar-knowledge` | 仅返回 **#1（PUBLISHED）**，`items.length=1`，DRAFT #2 不出现 |
| 公开检索只返回已发布 | 有 `DRAFT #2` 时 `GET /api/knowledge-entries/search?errorFingerprint=37d4…` | 仅返回 **#1 `PUBLISHED`**（`items.length=1`） |
| 管理列表区分草稿/已发布 | `GET /api/knowledge-entries?status=DRAFT` / `?status=PUBLISHED` / 全部 | `DRAFT total=1`（#2）、`PUBLISHED total=1`（#1）、全部 2 条 |
| 无指纹且关键词不匹配不硬凑 | `GET /api/tickets/5/similar-knowledge`（工单 5 标题「报表导出 Excel 中文乱码」，无堆栈） | **200 `items=[]`**，`fingerprintPresent=false`、`keywordCount=5`；页面显示「不硬凑无关条目」 |
| 跨仓库同指纹隔离 | 新建工单 #6（repo=2，复用相同堆栈，`error_fingerprint` 相同）→ `GET /api/tickets/6/similar-knowledge` | **200 `items=[]`**，`fingerprintPresent=true`（指纹相同但仓库不同被严格隔离） |
| 指纹缺失按关键词匹配（NULL 不当错误/不硬凑） | `GET /api/tickets/3/similar-knowledge`（工单 3 `error_fingerprint=NULL`） | **200**，`fingerprintPresent=false`、`keywordCount=8`，返回 **#1 `KEYWORD`**（命中 `notifyId`/`notify`/`Id`，关键词分 3） |
| 指纹精确匹配优先 | `GET /api/tickets/1/similar-knowledge`（发布后） | 返回 **#1 `FINGERPRINT_AND_KEYWORD`**，`fingerprintMatched=true`，命中 `notify`，关键词分 1，来源工单 `BUG-20261226-0002` |
| 同指纹跨工单按指纹命中 | `GET /api/tickets/7/similar-knowledge` | 返回 **#1 `FINGERPRINT`**（自身 DRAFT #2 被排除/未发布，已发布 #1 指纹命中） |
| 已发布不可重复发布 | `POST /api/knowledge-entries/1/publish`（lock=3） | **409 `KNOWLEDGE_STATE_INVALID`** |
| 已发布不可编辑 | `PUT /api/knowledge-entries/1`（lock=3） | **409 `KNOWLEDGE_STATE_INVALID`** |
| 发布锁版本冲突 | 新 jar 冒烟 `POST /api/knowledge-entries/2/publish` `{operator:"smoke", lockVersion:999}` | **409 `KNOWLEDGE_CONFLICT`**，草稿 #2 仍为 DRAFT |
| 脱敏命中不存原文 | 两次编辑分别注入 `ghp_ABCDEFGHIJKLMNOPQRSTUVWX12` / `ghp_ZZZZZZZZZZZZZZZZZZZZZZZZ88` 后直查 DB 与响应 | 响应分别仅见 `gh***12` / `gh***88`；`RAW_SECRET_HITS_KE=0`、`RAW_SECRET_HITS_REF=0` |
| 后端不可达不摆空表/空态 | 停止后端后访问 `/knowledge` | 显示红色 Alert `加载知识列表失败：SERVER_UNAVAILABLE - 无法连接后端服务，请确认后端已启动（http://localhost:8083）` + 重试按钮；DOM 中 `.el-table`=0、`.el-empty`=0（截图 48） |

### 3.5 数据库只读核验（`target/scratch/p11-db-verify.log`）

```text
KNOWLEDGE_ENTRIES=2
KNOWLEDGE_REFS=14
KE id=1 ticket=4 task=51 repo=13 status=PUBLISHED redacted=1 editedBy=phase11-demo publishedBy=phase11-demo publishedAt=2026-12-26 20:45:45.0 lock=3 fpLen=64
KE id=2 ticket=7 task=52 repo=13 status=DRAFT redacted=1 editedBy=phase11-demo publishedBy=null publishedAt=null lock=2 fpLen=64
REF ke=1 type=INVESTIGATION_TASK refId=51 label=调查任务 #51（glm-4-flash / CONCLUDED） sort=0
REF ke=1 type=PATCH_SUGGESTION refId=13 label=补丁 v1（来源：manual-knowledge-demo-fix） sort=1
REF ke=1 type=PATCH_VALIDATION refId=19 label=沙箱验证 #19（PASSED） sort=2
REF ke=1 type=PATCH_REVIEW refId=2 label=补丁审核 #2（APPROVED） sort=3
REF ke=1 type=PATCH_DELIVERY refId=1 label=交付记录 #1（repopilot-ticket-4-patch-v1.patch） sort=4
REF ke=1 type=TEST_QUALITY_SUMMARY refId=6 label=测试质量 #6（PASSED） sort=5
REF ke=1 type=G1_COMMENT refId=4 label=根因确认评论 #4 sort=6
REF ke=2 type=INVESTIGATION_TASK refId=52 label=调查任务 #52（glm-4-flash / CONCLUDED） sort=0
REF ke=2 type=PATCH_SUGGESTION refId=14 label=补丁 v1（来源：manual-knowledge-demo-fix-2） sort=1
REF ke=2 type=PATCH_VALIDATION refId=20 label=沙箱验证 #20（PASSED） sort=2
REF ke=2 type=PATCH_REVIEW refId=3 label=补丁审核 #3（APPROVED） sort=3
REF ke=2 type=PATCH_DELIVERY refId=2 label=交付记录 #2（repopilot-ticket-7-patch-v1.patch） sort=4
REF ke=2 type=TEST_QUALITY_SUMMARY refId=7 label=测试质量 #7（PASSED） sort=5
REF ke=2 type=G1_COMMENT refId=5 label=根因确认评论 #5 sort=6
RAW_SECRET_HITS_KE=0
RAW_SECRET_HITS_REF=0
TICKET id=1 no=BUG-20261224-0001 status=FIXING lock=4 snap=11 fp=37d4360c0260
TICKET id=2 no=BUG-20261224-0002 status=OPEN lock=2 snap=null fp=null
TICKET id=3 no=BUG-20261226-0001 status=FIXING lock=3 snap=12 fp=null
TICKET id=4 no=BUG-20261226-0002 status=RESOLVED lock=5 snap=12 fp=37d4360c0260
TICKET id=5 no=BUG-20261226-0003 status=OPEN lock=0 snap=12 fp=null
TICKET id=6 no=BUG-20261226-0004 status=OPEN lock=0 snap=null fp=37d4360c0260
TICKET id=7 no=BUG-20261226-0005 status=RESOLVED lock=5 snap=12 fp=37d4360c0260
RESOLVED_COUNT=2
KAUDIT id=26 ticket=4 action=KNOWLEDGE_DRAFT_CREATED from=null to=DRAFT actorType=SYSTEM actor=knowledge-service detail={"knowledgeEntryId":1,"sourceTicketId":4,"refCount":7}
KAUDIT id=29 ticket=4 action=KNOWLEDGE_UPDATED from=DRAFT to=DRAFT actorType=HUMAN actor=phase11-demo detail={"knowledgeEntryId":1,"title":"支付回调重复通知幂等修复（PayCallbackService）","redactionApplied":true}
KAUDIT id=30 ticket=4 action=KNOWLEDGE_UPDATED from=DRAFT to=DRAFT actorType=HUMAN actor=phase11-demo detail={"knowledgeEntryId":1,"title":"支付回调重复通知幂等修复（PayCallbackService）","redactionApplied":true}
KAUDIT id=31 ticket=4 action=KNOWLEDGE_PUBLISHED from=DRAFT to=PUBLISHED actorType=HUMAN actor=phase11-demo detail={"knowledgeEntryId":1,"sourceTicketId":4,"title":"支付回调重复通知幂等修复（PayCallbackService）"}
KAUDIT id=38 ticket=7 action=KNOWLEDGE_DRAFT_CREATED from=null to=DRAFT actorType=SYSTEM actor=knowledge-service detail={"knowledgeEntryId":2,"sourceTicketId":7,"refCount":7}
KAUDIT id=39 ticket=7 action=KNOWLEDGE_UPDATED from=DRAFT to=DRAFT actorType=HUMAN actor=phase11-demo detail={"knowledgeEntryId":2,"title":"支付回调重复通知幂等修复（草稿·待复核）","redactionApplied":true}
KAUDIT id=40 ticket=7 action=KNOWLEDGE_UPDATED from=DRAFT to=DRAFT actorType=HUMAN actor=phase11-demo detail={"knowledgeEntryId":2,"title":"支付回调重复通知幂等修复（草稿·待复核）","redactionApplied":true}
T4_AUDIT CONFIRM_ROOT_CAUSE=1
T4_AUDIT INVESTIGATION_CONCLUDED=1
T4_AUDIT INVESTIGATION_STARTED=1
T4_AUDIT KNOWLEDGE_DRAFT_CREATED=1
T4_AUDIT KNOWLEDGE_PUBLISHED=1
T4_AUDIT KNOWLEDGE_UPDATED=2
T4_AUDIT PATCH_APPROVED=1
T4_AUDIT PATCH_DELIVERED=1
T4_AUDIT TICKET_CREATED=1
T1_T3_STILL_FIXING=2
T1_T3_DELIVERIES=0
VAL19 ps=13 status=PASSED exit=0
PS13 task=51 v=1 model=manual-knowledge-demo-fix status=READY
```

### 3.6 评审修复后新 jar 实机冒烟（`target/scratch/p11-postreview-smoke.json`）

| 请求 | 结果 |
| --- | --- |
| `GET /api/knowledge-entries?page=1&size=20` | 200，`total=2`（#2 `DRAFT`、#1 `PUBLISHED`） |
| `GET /api/tickets/1/similar-knowledge` | 200，`items=1`，`#1 FINGERPRINT_AND_KEYWORD` |
| `GET /api/knowledge-entries/search?keyword=幂等` | 200，`items=1`（仅已发布 #1） |
| `GET /api/knowledge-entries/search?errorFingerprint=37d4…` | 200，`items=1`（`#1 PUBLISHED`） |
| `POST /api/tickets/1/knowledge-draft` | 409 `KNOWLEDGE_TICKET_NOT_RESOLVED` |
| `POST /api/knowledge-entries/1/publish` `{operator:"smoke",lockVersion:3}` | 409 `KNOWLEDGE_STATE_INVALID` |
| `POST /api/knowledge-entries/2/publish` `{operator:"smoke",lockVersion:999}` | 409 `KNOWLEDGE_CONFLICT` |
| `POST /api/tickets/2/knowledge-draft` | 404 `TICKET_NOT_FOUND` |

## 4. 自动化测试、打包与前端构建（评审修复后最终结果）

### 4.1 后端全量测试 `./mvnw -o test`（未跑 clean，限堆 `-Xmx512m`）

命令：`MAVEN_OPTS="-Xmx512m" ./mvnw -o test -DargLine="-Xmx512m"`（完整日志 `target/scratch/mvn-test-phase11.log`）。

原始关键输出：

```text
[INFO] Tests run: 8, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.856 s -- in com.lin.repopilot.controller.KnowledgeControllerTest
[INFO] Tests run: 6, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.935 s -- in com.lin.repopilot.service.KnowledgeIsolationTest
[INFO] Tests run: 22, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.387 s -- in com.lin.repopilot.service.KnowledgeServiceTest
[INFO] Tests run: 15, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.256 s -- in com.lin.repopilot.service.KnowledgeSimilarityTest
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.101 s -- in com.lin.repopilot.service.PatchDeliveryKnowledgeHookTest
...
[INFO] Results:
[INFO]
[INFO] Tests run: 486, Failures: 0, Errors: 0, Skipped: 0
[INFO]
[INFO] ------------------------------------------------------------------------
[INFO] BUILD SUCCESS
[INFO] ------------------------------------------------------------------------
[INFO] Total time:  01:02 min
```

- 独立汇总 `target/surefire-reports/TEST-*.xml`：**57 个测试类，486 / 0 / 0 / 0**。
- 构成：基线 431 用例零修改/零删除（`git diff -- src/test` = 0 行）+ 新增 **55**：`KnowledgeServiceTest` 22、`KnowledgeSimilarityTest` 15、`KnowledgeIsolationTest` 6、`KnowledgeControllerTest` 8、`PatchDeliveryKnowledgeHookTest` 4；431 + 55 = **486**。

### 4.2 后端打包 `./mvnw -o -DskipTests package`（`target/scratch/mvn-package-phase11.log`）

```text
[INFO] Replacing main artifact E:\ai_dmeo\RepoPilot\target\repopilot-0.0.1-SNAPSHOT.jar with repackaged archive, adding nested dependencies in BOOT-INF/.
[INFO] The original artifact has been renamed to E:\ai_dmeo\RepoPilot\target\repopilot-0.0.1-SNAPSHOT.jar.original
[INFO] ------------------------------------------------------------------------
[INFO] BUILD SUCCESS
[INFO] ------------------------------------------------------------------------
[INFO] Total time:  13.069 s
[INFO] Finished at: 2026-12-26T20:58:17+08:00
```

### 4.3 前端构建 `npm run build`（`target/scratch/frontend-build-phase11.log`）

```text
vite v6.4.6 building for production...
transforming...
✓ 1675 modules transformed.
dist/index.html                     0.40 kB │ gzip:   0.27 kB
dist/assets/index-WrhRwZrt.css    379.05 kB │ gzip:  51.23 kB
dist/assets/index-3nR1UahJ.js   1,272.18 kB │ gzip: 403.27 kB
(!) Some chunks are larger than 500 kB after minification. ...
✓ built in 25.16s
```

## 5. 截图清单（43–48，已逐张 ViewImage 人工核对）

| 编号 | 文件 | 字节数 | 核对要点 |
| --- | --- | --- | --- |
| 43 | `docs/screenshots/43-knowledge-list.png` | 72,867 B | 知识库管理列表：2 行（#2 `草稿（DRAFT）`、#1 `已发布（PUBLISHED）`）、状态/仓库/关键词筛选、来源工单链接、脱敏标记「已脱敏」、顶部“管理列表可查看草稿；相似推荐与公开检索只展示已发布”声明；所有列完整显示无截断 |
| 44 | `docs/screenshots/44-knowledge-draft-edit-redaction.png` | 175,637 B | 草稿 #2 编辑页：`草稿（DRAFT）`、脱敏告警 Alert「该条目在生成或编辑时检测到敏感凭证并已脱敏处理（原文未保存）；发布前请人工复核内容。」、7 条 `knowledge_ref` 来源表、可编辑标题与三段摘要（含「覆盖率 NOT_AVAILABLE 不估算」）、本地操作者输入、保存草稿与发布知识按钮 |
| 45 | `docs/screenshots/45-knowledge-published-detail.png` | 168,655 B | 已发布 #1 只读详情：`已发布（PUBLISHED）`、来源工单/仓库/指纹/任务/补丁/验证/编辑人/发布人/发布时间、7 条引用、只读提示「已发布知识只读，不可再直接编辑」、字段全部禁用且无保存/发布按钮 |
| 46 | `docs/screenshots/46-ticket-similar-knowledge.png` | 123,198 B | 工单 1 详情「相似历史知识（仅供参考，不作为本次调查证据）」卡片：固定参考声明、查询指纹 `37d4360c026072d7…`、关键词数 8、命中知识 #1、`指纹精确匹配 + 关键词` Tag、`命中：notify`、关键词分 1、根因/修复摘要/验证结论摘录与来源工单 `BUG-20261226-0002` 链接、查看知识详情按钮；卡片下方评论/审计正常 |
| 47 | `docs/screenshots/47-knowledge-negative-no-match.png` | 62,995 B | 工单 5 详情相似知识空态：查询指纹 `未生成（NULL）`、关键词数 5、无匹配已发布知识时显示黄色 Alert「当前工单未生成错误指纹，仅按 5 个关键词匹配，暂无命中的已发布知识；不硬凑无关条目。」，0 个列表项、0 个表格 |
| 48 | `docs/screenshots/48-knowledge-backend-unreachable.png` | 37,155 B | 停止后端后知识库页面：红色 Alert「加载知识列表失败：SERVER_UNAVAILABLE - 无法连接后端服务，请确认后端已启动（http://localhost:8083）」+ 重试按钮；DOM 中 `.el-table`=0、`.el-empty`=0，不摆空表格/空态 |

## 6. `git status` / `git diff --stat` 与收尾核验

- RepoPilot `HEAD`：`26d2a2070634226183ada4354ba49fd77753ed2b`（零 git 写操作）。
- `application.properties`、根 `pom.xml`：**0 行改动**；`git diff -- src/test`：**0 行**（旧测试零删改）。
- 已修改跟踪文件（9 个）：

```text
 README.md                                          | 95 ++++++++++++++++++----
 frontend/src/App.vue                               |  1 +
 frontend/src/api/types.ts                          | 78 ++++++++++++++++++
 frontend/src/router/index.ts                       |  6 +-
 frontend/src/views/TicketDetail.vue                |  3 +
 .../java/com/lin/repopilot/common/ErrorCode.java   |  4 +
 .../repopilot/service/PatchDeliveryService.java    | 33 ++++++++
 .../lin/repopilot/service/TicketTextProcessor.java | 31 +++++++-
 src/main/resources/db/schema.sql                   | 43 ++++++++++
 9 files changed, 278 insertions(+), 16 deletions(-)
```

- 未跟踪文件（`??`，共 **32 个**）：20 个 Java 源码/测试（14 主代码 + 6 测试，含测试辅助 `KnowledgeServiceTestSupport`）+ 5 个前端文件 + 6 张 PNG 截图 + 1 份评估文档 `docs/evaluation/phase11-knowledge.md`。
- 后台进程与端口：后端（演示与评审后冒烟两次）、Vite、Chrome 均已停止；`netstat` 确认 **8083 / 5174 / 9223 无 LISTENING**。
- Docker 沙箱残留：`docker ps -a` 按 `label=repopilot.sandbox=true` 与 `name=repopilot-sbx` 过滤均为 **0**（Docker Desktop 守护进程本身仍运行属宿主软件）。
- 工作区干净：快照 #11、快照 #12 与夹具仓库 `target/scratch/phase6-payment-demo` 的 `git status --porcelain` 均为 **0 行**。
- 安全核验：`backend-phase11.log` 与 `backend-phase11-postreview.log` 中 `BIGMODEL_API_KEY` 与 `glm-4-plus` 字面量命中均为 **0**；根目录无 `hs_err*`/`replay*`；未执行 `mvn clean`，`target/scratch` 历史证据保留。

## 7. `code-review` 双轴评审结论与处置

- 评审方式：加载 `code-review` skill，以基线 `26d2a20` 与规格文件 `target/scratch/phase11-spec.md` 为输入，并行两个只读 Explore 子代理执行 **Standards** 与 **Spec** 两轴评审，结论均为 **PASS WITH FIXES**；下列问题均已处置并复测。

### 7.1 Standards 轴

- **Hard 1：README 未同步 Phase 11** → 已修复：README 顶部总述、目录结构、`## 知识沉淀（第 11 期）` 专章、两表与 FK 说明、7 个 API 契约、4 个错误码、安全基线第 22 条、已知限制、测试命令与 `486/486` 结果、新增 5 个测试类说明、截图 43–48 清单均已同步（UTF-8 校验通过）。
- **Hard 2：新增文件死代码/未使用导入** → 已修复：删除 `KnowledgeService` 未使用的 `HashSet`/`Set` 导入与未使用常量 `SIMILAR_DEFAULT_LIMIT`；删除未调用的 `KnowledgeRefMapper.deleteByKnowledgeId` 并修正 `KnowledgeRef` 注释；删除前端未使用的 `generateKnowledgeDraft` / `searchPublishedKnowledge` 包装与 `KnowledgeSearchResultView` 类型。
- **Judgement 处置**：`listManagement` 关键词校验改为复用 `TicketTextProcessor.optionalSingleLine`；`secretChanges` 重命名为 `redactionWouldChange`；`"RESOLVED"` 字面量改为 `TicketStateMachine.Status.RESOLVED.name()`；`ensureDraftFromResolvedTicket` 增加 `DuplicateKeyException` 并发兜底（返回已有条目）并补单测；保留 `KnowledgeService` 17 参构造器/草稿构建与检索同类的结构（避免为拆分引入额外映射/事务边界，记录为 judgement call）；`listManagement` 每行查工单/仓库的 N+1 在单页 ≤100 行下可接受（记录为 judgement call）；`TicketTextProcessor` 新增的 `containsRedactableSecret` / `redactStored` 为纯追加方法，用于脱敏命中标记与发布前复核。

### 7.2 Spec 轴

- **Missing：Phase 11 文档缺失** → 已补齐：本评估文档、README 同步、工作日志 `.workbuddy/memory/2026-12-26.md` 追加第 11 期记录。
- **Wrong：候选集 `LIMIT 200` 可能挤掉指纹精确命中** → 已修复：候选 SQL 增加 `<if test='fingerprint != null'>ORDER BY (error_fingerprint = #{fingerprint}) DESC, published_at DESC, id DESC LIMIT #{limit}</if>`，指纹精确匹配先于较新关键词条目召回；补 SQL 断言测试。
- **Wrong：排序测试名不副实 / 未验证 `id` 兜底** → 已修复：重命名测试并加入同分同发布时间不同 id 的用例，断言顺序 `[21, 27, 26, 23, 24]`（27 在 26 前）；指纹优先由独立用例验证。
- **Wrong：指纹大小写不一致** → 已修复：`KnowledgeKeywordExtractor.score` 对查询/条目指纹 `trim().toLowerCase()` 后比较；入库草稿复制指纹统一转小写；补 `scoreFingerprintMatchIsCaseInsensitive` 测试。
- **Wrong：相似查询关键词未脱敏即回显** → 已修复：`similarForTicket` 在提取关键词前对工单标题/描述调用 `redactStored`（再 `clean` + 截断 2000），`extractExplicitKeywords` 先 `redactStored` 再提取；补测试断言返回的 `keywords` 不含原始 `ghp_…`、只含掩码 `gh***12`。
- **Wrong：前端发布不会先保存未保存的编辑** → 已修复：`KnowledgeDetail.vue` 新增 `hasUnsavedEdits()`，发布前若检测到未保存修改先调用 `updateKnowledgeEntry` 保存草稿（失败则提示「保存草稿失败，未发布」并中止），成功后再用新 `lockVersion` 发布；确认框补充“将先自动保存草稿”和“发布人记为本地标识”提示。
- **Scope creep：未使用前端 API 包装** → 已移除（见 Standards Hard 2）。
- **符合项复核**：仅新增两表无 ALTER；DRAFT→PUBLISHED 单向、PUBLISHED 只读/不可重复发布、乐观锁与四个错误码正确；隔离测试五类证明齐全；G3 hook 兼容与隔离正确；脱敏与发布前复核有效；前端错误/空态区分、只读与发布确认、本地标识标注均实现。

## 8. 未实测项对账（绝不标通过）

1. **多实例并发**：并发草稿生成（`DuplicateKeyException` 兜底）、并发编辑/发布锁竞争仅单测覆盖；未做多实例压测/分布式锁验证。
2. **检索规模与边界**：候选召回 `LIMIT 200` 上限、>20 条相似候选截断、>100 条管理分页、>200 条同指纹/同关键词极端场景未实机触发（单测覆盖逻辑与 SQL）。
3. **中文分词召回**：关键词按空白/标点切分，长中文句不切词时依赖完整子串命中；语义相近但措辞不同的知识可能漏召回（本期设计不引入向量/ES/FULLTEXT，已知限制）。
4. **非常规密钥形态**：Base64 二次编码、拆行拼接等 `SecretScanner` 正则未覆盖的变形可能漏检；不声称能识别所有编码变体。
5. **已发布知识修订/回退/删除**：本期 `PUBLISHED` 只读、不可回退 `DRAFT`、无编辑历史版本、无删除/归档端点。
6. **物理删除工单级联删知识**：`knowledge_entry.source_ticket_id` 为 `ON DELETE CASCADE`，仅由 SQL 审查/单测约束确认，未实机物理删除真实工单。
7. **浏览器 UI 点击深度**：实机页面验证了列表渲染、草稿编辑页渲染、已发布只读渲染、相似面板展示、空态与后端不可达错误态；编辑/发布/发布前自动保存脏表单等按钮交互通过 API 脚本驱动（保存/发布/冲突/脱敏/重复发布均 API 实测），未逐按钮做浏览器级点击录制；发布后再次尝试在 UI 编辑按钮不存在（只读），`PUT` 409 为 API 实测。
8. **跨仓库隔离截图**：工单 #6（不同仓库、同指纹）返回空列表已通过 API 实测，未单独截图（截图 47 展示的是无指纹且关键词不匹配的空态不硬凑）。
9. **知识参考效果统计**：无采纳率/引用次数/人工反馈统计，仅展示参考。

## 9. 两笔演示工单与 LLM 调用披露

- 工单 #4：`BUG-20261226-0002`，真实 `glm-4-flash` 调查任务 #51（7 轮 / 6 工具 / 20936ms，首次即 `CONCLUDED`），`manual-knowledge-demo-fix` 补丁 #13 v1（复用 Phase 10 已验证 v3 修复 diff，**非模型生成**），验证 #19 `PASSED`，G2 审核 #2 `APPROVED`，G3 交付 #1，自动 DRAFT #1 → 编辑 → 发布 `PUBLISHED`。
- 工单 #7：`BUG-20261226-0005`，第 2 次 `glm-4-flash` 调查任务 #52（4 轮 / 3 工具 / 14395ms，首次即 `CONCLUDED`；**不是失败补跑，而是为保留未发布 DRAFT 做负向与草稿页演示**），`manual-knowledge-demo-fix-2` 补丁 #14 v1（同样复用 v3 diff，**非模型生成**），验证 #20 `PASSED`，G2 审核 #3，G3 交付 #2，自动 DRAFT #2 → 编辑脱敏验证 → 保留 `DRAFT` 未发布。
- 总 LLM 调查次数 **2 次**（上限 2 次），模型均为默认 `glm-4-flash`，未调用 `glm-4-plus`；知识沉淀/检索/编辑/发布功能本身零 LLM 调用。工单 1（`FIXING / lock=4`）与工单 3（`FIXING / lock=3`）全程未动。
