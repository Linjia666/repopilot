# 第 4 期：修复建议 Patch 实机验证记录（task 30，2026-12-23）

- **验证对象**：第 4 期「修复建议 Patch 生成与校验」未提交工作区（HEAD `18bb0ea`，本地未 git 写）
- **被测任务**：调查任务 30（`CONCLUDED`，快照 #6，索引版本 #3，`glm-4-plus` 历史报告；`report_json` 有效证据 4 条，涉及 3 个 Java 文件：`GitHubApiClient.java:109-111`、`RepositoryService.java:58` 与 `97`、`CloneWorker.java:73-74`）
- **运行配置**：jar 重新打包后以 `BIGMODEL_MODEL=glm-4-flash java -jar target/repopilot-0.0.1-SNAPSHOT.jar` 启动（`application.properties` 未改动；`MYSQL_ROOT_PASSWORD` / `BIGMODEL_API_KEY` 仅进程环境注入，未打印未落盘；未调用 `glm-4-plus`）
- **验证内容**：POST 生成（异步 202 + 轮询）→ 逐条校验 → unified diff → 下载 `.patch`（响应头/文件名/内容一致）→ 再次 POST 验证新版本与历史保留 → 错误分支 → 快照工作区未被改动 → 日志不含 diff/源码内容

## 1. 首次生成（v1，2026-12-23 21:01:52 → 21:02:01）

`POST /api/investigations/30/patch` → `HTTP 202`

```json
{"id":1,"taskId":30,"version":1,"status":"PENDING","modelName":"glm-4-flash","diff":null,"edits":[],"validation":null,"errorCode":null,"errorMessage":null,"durationMs":null,"createdAt":"2026-12-23T21:01:52","startedAt":null,"finishedAt":null}
```

轮询 `GET /api/investigations/30/patch`：`PENDING → GENERATING → READY`（21:01:57 首次看到 `GENERATING`，21:02:01.321 完成，`durationMs=9125`）。

终态元数据：`status=READY`、`version=1`、`modelName=glm-4-flash`、`errorCode=null`、`durationMs=9125`。

### 1.1 逐条校验结果

| # | 文件 | 结果 | 匹配行 | 原因 |
|---|---|---|---|---|
| 1 | `src/main/java/com/lin/repopilot/service/GitHubApiClient.java` | ACCEPTED | 110 | — |
| 2 | `src/main/java/com/lin/repopilot/service/RepositoryService.java` | ACCEPTED | 79 | — |
| 3 | `src/main/java/com/lin/repopilot/service/RepositoryService.java` | REJECTED | — | originalSnippet 在文件原文中未找到（必须逐字符精确匹配，含缩进） |

汇总：`submitted=3`、`accepted=2`、`rejected=1`、`filesChanged=[GitHubApiClient.java, RepositoryService.java]`。

### 1.2 模型提交的编辑明细（`edits`）

| # | 文件 | rationale | originalSnippet | replacementSnippet |
|---|---|---|---|---|
| 1 | `GitHubApiClient.java` | 移除注释中的错误信息，简化错误描述，避免混淆。 | `throw new BizException(ErrorCode.NOT_FOUND, "仓库不存在或不可访问（未认证请求无法区分私有仓库与不存在仓库）")` | `throw new BizException(ErrorCode.NOT_FOUND, "仓库不存在或不可访问")` |
| 2 | `RepositoryService.java` | 简化错误描述，提高可读性。 | `throw new BizException(ErrorCode.INTERNAL_ERROR, "保存仓库记录失败")` | `throw new BizException(ErrorCode.INTERNAL_ERROR, "仓库记录处理失败")` |
| 3 | `RepositoryService.java` | 统一错误描述，避免混淆。 | `throw new BizException(ErrorCode.NOT_FOUND, "仓库记录不存在")` | `throw new BizException(ErrorCode.NOT_FOUND, "仓库不存在或不可访问")` |

### 1.3 unified diff 原文（v1，`GET /api/investigations/30/patch` 的 `diff` 字段，与下载文件逐字节一致）

```diff
--- a/src/main/java/com/lin/repopilot/service/GitHubApiClient.java
+++ b/src/main/java/com/lin/repopilot/service/GitHubApiClient.java
@@ -107,7 +107,7 @@
             }
         }
         if (status == 404) {
-            throw new BizException(ErrorCode.NOT_FOUND, "仓库不存在或不可访问（未认证请求无法区分私有仓库与不存在仓库）");
+            throw new BizException(ErrorCode.NOT_FOUND, "仓库不存在或不可访问");
         }
         if (status >= 300 && status < 400) {
             throw new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 返回重定向（HTTP " + status + "），已拒绝跟随");
--- a/src/main/java/com/lin/repopilot/service/RepositoryService.java
+++ b/src/main/java/com/lin/repopilot/service/RepositoryService.java
@@ -76,7 +76,7 @@
                 }
             }
             if (repo == null) {
-                throw new BizException(ErrorCode.INTERNAL_ERROR, "保存仓库记录失败");
+                throw new BizException(ErrorCode.INTERNAL_ERROR, "仓库记录处理失败");
             }
             return refreshMetadataAndStartJob(repo, info, sha);
         }
```

### 1.4 下载验证

`GET /api/investigations/30/patch/download?version=1`：

```text
HTTP/1.1 200
Content-Disposition: attachment; filename="repopilot-investigation-30-patch-v1.patch"
Content-Type: text/x-diff;charset=UTF-8
Content-Length: 1156
```

- 文件大小 1156 字节，sha256 `37c75917a0d2692f36ed100dbbed8bd4f7d46c48865823b481567e617ac288c0`；与该版本 `diff` 字符串 UTF-8 字节（1156 字节）完全一致。
- 文件名由服务端生成，不取自任何用户输入。

## 2. 再次生成（v2，2026-12-23 21:05:42 → 21:05:53）验证新版本与历史保留

再次 `POST /api/investigations/30/patch` → `HTTP 202`，`id=2`、`version=2`、`status=PENDING`、`modelName=glm-4-flash`；轮询 `GENERATING → READY`（`durationMs=10507`）。

`GET /api/investigations/30/patches`（历史版本列表，按 version 倒序）：

| version | id | status | model | durationMs | errorCode | createdAt | finishedAt |
|---|---|---|---|---|---|---|---|
| 2 | 2 | READY | glm-4-flash | 10507 | — | 2026-12-23T21:05:42 | 2026-12-23T21:05:53.247 |
| 1 | 1 | READY | glm-4-flash | 9125 | — | 2026-12-23T21:01:52 | 2026-12-23T21:02:01.321 |

v2 校验结果：`submitted=3`、`accepted=3`、`rejected=0`，匹配行 `GitHubApiClient.java:110`、`RepositoryService.java:79`、`CloneWorker.java:74`，`filesChanged` 为 3 个文件。v2 unified diff 原文（1754 字节，sha256 `c94cc4dec6973c957c3afea378f2a4c4def43ed3f07ebdee44c391c8c09349dc`）：

```diff
--- a/src/main/java/com/lin/repopilot/service/GitHubApiClient.java
+++ b/src/main/java/com/lin/repopilot/service/GitHubApiClient.java
@@ -107,7 +107,7 @@
             }
         }
         if (status == 404) {
-            throw new BizException(ErrorCode.NOT_FOUND, "仓库不存在或不可访问（未认证请求无法区分私有仓库与不存在仓库）");
+            throw new BizException(ErrorCode.NOT_FOUND, "仓库不存在或不可访问");
         }
         if (status >= 300 && status < 400) {
             throw new BizException(ErrorCode.GITHUB_API_ERROR, "GitHub API 返回重定向（HTTP " + status + "），已拒绝跟随");
--- a/src/main/java/com/lin/repopilot/service/RepositoryService.java
+++ b/src/main/java/com/lin/repopilot/service/RepositoryService.java
@@ -76,7 +76,7 @@
                 }
             }
             if (repo == null) {
-                throw new BizException(ErrorCode.INTERNAL_ERROR, "保存仓库记录失败");
+                throw new BizException(ErrorCode.INTERNAL_ERROR, "仓库记录不存在或不可访问");
             }
             return refreshMetadataAndStartJob(repo, info, sha);
         }
--- a/src/main/java/com/lin/repopilot/service/CloneWorker.java
+++ b/src/main/java/com/lin/repopilot/service/CloneWorker.java
@@ -71,7 +71,7 @@
         try {
             RepositoryEntity repo = repositoryMapper.findById(job.getRepositoryId());
             if (repo == null) {
-                throw new BizException(ErrorCode.NOT_FOUND, "仓库记录不存在");
+                throw new BizException(ErrorCode.NOT_FOUND, "仓库不存在或不可访问");
             }
 
             long estimatedBytes = Math.max(1L, repo.getSizeKb() == null ? 1L : repo.getSizeKb()) * 1024L;
```

- 历史保留核验：v2 生成后 `GET /api/investigations/30/patch?version=1` 仍返回 v1 原始内容；再次下载 v1 的 sha256 仍为 `37c75917...`（与生成时一致）。
- v2 下载响应头：`HTTP/1.1 200`、`Content-Disposition: attachment; filename="repopilot-investigation-30-patch-v2.patch"`、`Content-Type: text/x-diff;charset=UTF-8`、`Content-Length: 1754`。

## 3. 接口错误分支（实机）

| 请求 | 响应 |
|---|---|
| `POST /api/investigations/47/patch`（task 47 `BUDGET_EXCEEDED`） | `HTTP 409` `{"code":"PATCH_NOT_ALLOWED","message":"仅 CONCLUDED 调查任务可生成修复建议（当前状态：BUDGET_EXCEEDED）","data":null}` |
| `GET /api/investigations/30/patch?version=99` | `HTTP 404` `{"code":"PATCH_NOT_FOUND","message":"修复建议版本 v99 不存在","data":null}` |
| `GET /api/investigations/30/patch?version=0` | `HTTP 400` `{"code":"INVALID_PARAMETER","message":"参数 version 必须 >= 1","data":null}` |
| `GET /api/investigations/99999/patch` | `HTTP 404` `{"code":"NOT_FOUND","message":"调查任务不存在","data":null}` |
| `GET /api/investigations/30/patch/download?version=99` | `HTTP 404` `{"code":"PATCH_NOT_FOUND","message":"该调查任务尚未生成修复建议","data":null}` |

说明：`PATCH_NO_ELIGIBLE_FILES`（400，无可用证据 Java 文件）、`PATCH_NOT_READY`（409，下载非 READY 版本）、`NO_VALID_EDITS` / `PATCH_INVALID` / `PATCH_FAILED` / `LLM_ERROR` / `LLM_NOT_CONFIGURED` 等失败落库路径未在实机构造（由单元测试覆盖）；实机未构造敏感文件/非 Java 证据任务。

## 4. 安全与只读边界核验

- **快照工作区未被改动**：生成前后对快照 #6 工作区 `workspace/snapshots/f588b2b9-79d1-486b-b3d8-c0f6d145ac09` 核对：`HEAD=f116d2b15a33c4cc7addaf3e2bf12384ce7ef8f5`、`git status --porcelain` 0 行；三个可能被编辑的文件 sha256 前后一致（`GitHubApiClient.java` `9b301fb8...`、`RepositoryService.java` `243cc4e6...`、`CloneWorker.java` `b662950c...`）。
- **diff 可应用性（只读检查）**：v1（下载文件，sha256 `37c75917...`）与该版本 `diff` 字节一致；v2 下载 `Content-Length=1754`，与 `GET` 返回的 `diff` 长度一致，按 `GET` 原文重放文件 sha256 与 `GET` diff 相同（`c94cc4de...`）；两份 diff 分别在快照 #6 工作区执行 `git apply --check <file>` 均通过（`--check` 只校验不写文件，检查后 `git status --porcelain` 仍为 0 行）。未执行实际 `git apply`。
- **后端日志不含 diff/源码**：日志对本次生成仅有 `Patch suggestion 1 READY: taskId=30, version=1, submitted=3, accepted=2, rejected=1, files=2` 与 `Patch suggestion 2 READY: taskId=30, version=2, submitted=3, accepted=3, rejected=0, files=3` 两行；日志中 `GitHubApiClient` / `RepositoryService` / `CloneWorker` 子串检索 0 次命中（diff 与源码路径均未进日志）；`BIGMODEL_API_KEY` 字面量 0 次命中；启动日志仅记录工作区初始化路径，未打印数据源密码或配置项。
- **无自动应用、无构建/测试/命令、无 git 写**：生成流程只读取 Git blob 源码与数据库，未执行目标仓库代码/构建/测试；本轮未做任何 git 写操作。
- **前端**：`docs/screenshots/17-investigation-patch.png` 为实机页面截图（task 30、v2 READY、历史版本 v1/v2、diff 增删着色、逐条校验表、展开第一条编辑的 originalSnippet/replacementSnippet 纯文本）；diff 与片段均以 `{{ }}` 纯文本插值渲染，未使用 `v-html`。

## 5. 结果评价（诚实结论）

- 功能链路（异步 202 → 轮询 → 确定性校验 → unified diff → 下载 → 新版本保留历史）**实机通过**；校验器按规则准确拒绝第 3 条（v1 中 `RepositoryService.java` 的 `"仓库记录不存在"` 片段在文件中不存在，被 `originalSnippet 在文件原文中未找到` 拒绝，不产生假 diff 条目）；v2 三条全部精确定位并应用，改动行号（110 / 79 / 74）与证据行位置一致。
- **语义质量受免费模型能力限制**：task 30 的报告根因是「GitHubApiClient 在未认证 404 时无法区分私有仓库与不存在仓库，统一返回 NOT_FOUND」，但 `glm-4-flash` 两次生成的建议都只是**改写错误提示文案**（v1 甚至删除了“无法区分”一类的说明），没有实现报告 fixSuggestions 中的“区分 `NOT_PUBLIC` 与 `NOT_FOUND`”方案。即“可校验、可下载的合法 Patch”已验证，但**建议是否真的修复根因不可靠**，需人工审阅；这与默认免费模型语义准确率低的能力边界一致。
- 校验只保证：文件属于证据涉及的快照内非敏感 Java 文件、`originalSnippet` 逐字符唯一匹配、替换后整文件可被 JavaParser 解析、diff 由确定性生成器产出；**不做编译/类型检查/测试执行**（本期边界）。

## 6. 未实测清单

- `NO_VALID_EDITS`（全部被拒）、`PATCH_INVALID`（repair 1 次后仍非法）、`LLM_ERROR`、`LLM_NOT_CONFIGURED`、`PATCH_FAILED`（队列满/空 diff/异常）的实机路径（单测覆盖）。
- `PATCH_NO_ELIGIBLE_FILES`（证据仅涉及敏感/非 Java/未索引文件 → 400 不建记录）实机路径（单测覆盖）。
- `PATCH_NOT_READY`（下载 PENDING/GENERATING/FAILED 版本 → 409）实机路径（单测覆盖；v1/v2 均在 READY 后下载）。
- 多任务并发触发同一任务“已有进行中记录则复用”的实机路径（单测覆盖）。
- 服务重启时把 `PENDING/GENERATING` 修复建议标记为 `FAILED / PATCH_FAILED` 的实机路径（`StartupRecovery` 改动，未在本次实机触发；单测/启动恢复逻辑未单独验证）。
- 前端“生成中”轮询态、失败态卡片、无可用文件 400 错误提示的界面截图（本轮只截图 READY 态；生成中轮询由 1s 间隔轮询与终态提示代码实现，未经视觉验证）。
- 生成期间切换任务/卸载组件时停止轮询的实机验证。
- 未实际执行 `git apply` 应用 diff（仅 `git apply --check` 通过）与后续编译/测试验证（超出本期边界）。

## 7. 评审后修正与只读冒烟

交付前 code-review 双轴（Standards + Spec）后做的后端修正：`PatchGenerationService.download` 补 `requireTask`（不存在任务下载由 `PATCH_NOT_FOUND` 改为与查询一致的 `NOT_FOUND`）、`READY` 但 diff 为空单独报“修复建议版本缺少 diff 内容，无法下载”、合并重复的异常摘要兜底（移除 `failQuietly`）、`LLM_NOT_CONFIGURED` 改用 `ErrorCode` 枚举名、`PatchPromptBuilder` 追加源码行前检查 `max-input-chars` 预算；前端 diff 着色仅在 `--- a/` / `+++ b/` 时判为文件头（避免以 `--`/`++` 开头的增删行被误判）。`mvn test` 全量 **160/160** 通过（含新增 `rejectsInvalidPatchConfig` 与空 diff/未知任务下载断言，日志 `workspace/mvn-test-patch-final.log`），前端 `npm run build` 通过；重新打包 jar（核验 `application.properties` 占位符/默认模型/`max-steps=14` 未变）。

修正后仅做**只读冒烟**（未重新调用模型生成）：启动新 jar 后 `GET /api/investigations/30/patches` 仍返回 v2（10507ms）、v1（9125ms）；下载 v1 sha256 仍为 `37c75917...`；下载 v2 响应 `200`、`filename="repopilot-investigation-30-patch-v2.patch"`、`Content-Length: 1754`；`GET /api/investigations/99999/patch/download?version=1` → `404 NOT_FOUND`（新行为）；`GET /api/investigations/30/patch/download?version=99` → `404 PATCH_NOT_FOUND`。§1–§5 的生成结果对应评审修正前构建，修正仅涉及下载任务存在性校验/提示文案/日志与提示词预算检查，未改变生成与校验主逻辑。
