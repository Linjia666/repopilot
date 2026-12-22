# RepoPilot

AI 代码缺陷诊断 Agent —— 阶段 0 实现「仓库接入与安全基线」（GitHub 公开仓库接入、JGit 克隆与快照、Git Tree 文件树、敏感文件标记）；阶段 1 在此基础上实现「代码理解与索引」（异步索引任务、符号与调用边、关键词搜索、只读源码预览）。当前不接 LLM、不做缺陷诊断 Agent。

## 技术栈

| 层 | 选型 |
|---|---|
| 后端 | Java 17、Spring Boot 3.5.7、MyBatis 3.0.4、MySQL 8 |
| 克隆 | JGit `7.8.1.202611041320-r` |
| 代码解析 | JavaParser `3.29.0`（`javaparser-symbol-solver-core`，传递引入 `javaparser-core:3.29.0`、`javassist:3.33.0-GA`、`guava:33.8.0-jre`、`checker-qual:3.55.1`） |
| 前端 | Vue 3 + TypeScript + Vite + Element Plus（端口 5174，`/api` 代理到 8083） |

JGit 版本说明：Maven Central 上最新版 `8.0.0.202612020050-r` 的父 POM 要求 `java.version=25`，与本项目 Java 17 不兼容；`7.8.1.202611041320-r` 的父 POM 要求 `java.version=17`，是最新的 Java 17 兼容版本，已锁定。

JavaParser 版本说明：`3.29.0` 的 `LanguageLevel` 枚举覆盖到 `JAVA_27`；项目默认解析级别 `JAVA_21`（可配置），与运行时 JDK 17 解耦，避免用 Java 21 语法的目标仓库大面积假性 `PARSE_FAILED`。

## 目录结构

```
RepoPilot/
├─ pom.xml
├─ src/main/resources/
│  ├─ application.properties      端口 8083、数据库、克隆/安全/索引/代理配置项
│  └─ db/schema.sql               启动时自动建表（CREATE TABLE IF NOT EXISTS）
├─ src/main/java/com/lin/repopilot/
│  ├─ common/                     ApiResponse、ErrorCode、BizException、全局异常处理
│  ├─ config/                     AppProperties、克隆/索引线程池、ProxyConfig
│  ├─ controller/                 repositories / clone-jobs / snapshots / index-jobs 接口
│  ├─ service/                    UrlValidator、GitHubApiClient、RepositoryService、
│  │                              CloneWorker、WorkspaceManager、GitTreeInspector、
│  │                              FileTreeService、SensitiveRules、Languages、TextLines、
│  │                              JavaParserSettings、JavaCodeAnalyzer、IndexJobService、
│  │                              IndexWorker、IndexPersistenceService、SourceService、
│  │                              StartupRecovery、RepositoryMutationLock
│  ├─ mapper/                     MyBatis 注解 Mapper
│  └─ model/                      entity / dto
├─ src/test/java/                 单元测试（URL、路径、敏感规则、Git Tree 夹具、解析器、索引持久化等）
├─ frontend/                      Vue3 + TS + Vite + Element Plus
│  └─ src/
│     ├─ views/                   RepoList / RepoDetail / SnapshotTree / SymbolSearch
│     ├─ components/              SourceViewer（纯文本源码查看器）
│     └─ api/                     http / repositories / types
├─ docs/agents/                   setup 产出的协作文档
├─ docs/screenshots/              阶段 0（01-03）与阶段 1（04-09）截图
└─ workspace/                     运行时快照工作区（已 gitignore）
```

## 快速开始

前置：JDK 17、Maven 3.6+、Node 18+（验证使用 Node 22）、MySQL 8 监听 `localhost:3306`；环境变量 `MYSQL_ROOT_PASSWORD` 必须已存在于进程环境中（不得写入任何文件）。

```bash
# 后端（8083，自动创建 repopilot 库表）
mvn spring-boot:run
# 或
mvn -DskipTests package && java -jar target/repopilot-0.0.1-SNAPSHOT.jar

# 前端（5174）
cd frontend
npm install
npm run dev
```

启动后访问 `http://localhost:5174/`。

### 配置项（`application.properties`）

| 配置 | 默认 | 说明 |
|---|---|---|
| `repopilot.workspace.root` | `workspace` | 快照工作区根目录（相对进程工作目录） |
| `repopilot.workspace.quota-mb` | `500` | workspace 总配额 |
| `repopilot.repo.max-size-mb` | `200` | GitHub API `size`（KB）上限 |
| `repopilot.repo.max-files` | `20000` | 单快照文件数上限，超限 job 失败为 `REPO_TOO_LARGE` 并清理工作区 |
| `repopilot.clone.timeout-seconds` | `120` | 克隆超时（JGit `setTimeout` + Future 超时双保险） |
| `repopilot.clone.core-pool-size` / `max-pool-size` | `2` / `2` | 克隆任务线程池 |
| `repopilot.clone.queue-capacity` | `20` | 克隆任务队列上限，满则 job 立即 `FAILED` 并写明原因 |
| `repopilot.github.api-base-url` | `https://api.github.com` | 固定为 `https://api.github.com`，启动时校验，其他值直接启动失败 |
| `repopilot.github.token` | 空（`${GITHUB_TOKEN:}`） | 可选，仅用于提高 API 限流额度；只会发往 api.github.com |
| `repopilot.github.connect-timeout-seconds` / `read-timeout-seconds` | `5` / `15` | GitHub API 连接/读取超时 |
| `repopilot.index.language-level` | `JAVA_21` | JavaParser 解析级别；大小写不敏感，空或非法（如 `JAVA_99`）启动直接失败 |
| `repopilot.index.core-pool-size` / `max-pool-size` | `1` / `1` | 索引线程池（串行执行，避免同机解析抢占） |
| `repopilot.index.queue-capacity` | `10` | 索引任务队列上限，满则 job `FAILED`（“任务队列已满…”） |
| `repopilot.index.min-free-mb` | `64` | 触发索引前要求的磁盘剩余空间；不足则不执行并 `FAILED`（另有 worker 侧二次检查） |
| `repopilot.proxy.enabled` | `false`（`${REPOPILOT_PROXY_ENABLED:false}`） | 可选 HTTP 代理总开关；默认关闭 |
| `repopilot.proxy.host` / `port` | 空 / `0`（`REPOPILOT_PROXY_HOST` / `REPOPILOT_PROXY_PORT`） | 启用时必填，host 非空、port 1–65535，否则启动失败 |

代理说明：启用后服务端会为 GitHub API 客户端与 JGit HTTP 传输统一配置 `ProxySelector`（启动时设为 JVM 默认并在关闭时恢复），未启用时直连。代理只影响服务端出站请求，不改变 URL 白名单、API 固定主机或重定向策略；但流量会经过配置的代理主机，这是显式开启代理时的预期行为。

### 启动恢复

进程启动时（在单例初始化完成之后、Web 容器开始接收请求之前）执行恢复：

- 克隆：遗留的 `PENDING/CLONING` 任务标记为 `FAILED`（`CLONE_FAILED`，说明“服务重启导致任务中断”）。
- 索引：遗留的 `PENDING/INDEXING` 任务保留 `index_job` 记录并标记为 `FAILED`（`INDEX_FAILED`，说明“服务重启导致索引任务中断，未完成的索引已作废，部分索引行已清理”）；**统计清零口径**为：`total_files / processed_files / parsed / parse_failed / skipped / skipped_sensitive / symbol_count / call_edge_count / resolved / unresolved` 全部置 0，`duration_ms` 置 `NULL`，`started_at` 保留原值（若之前已开始），`finished_at` 记为恢复时刻；同时删除该 job 的部分 `indexed_file / code_symbol / call_edge` 行（先删 `call_edge`、再 `code_symbol`、再 `indexed_file`）。**旧的成功索引版本（SUCCESS job 及其子行）不受影响**，仍可查询。
- 工作区：清理 `workspace/snapshots/` 下没有被任何快照记录引用的孤儿目录（含只读的 `.git` 对象文件）。

## 代码理解与索引

### 版本化与幂等

- 每次索引对应 `index_job` 一行；同一快照已有 `PENDING/INDEXING` 任务时再次 `POST /index` 直接返回该任务（幂等）。
- 索引结果按 `index_job_id` 版本化。新任务成功后，`IndexPersistenceService.switchIndex` 在**同一个事务**内：批量写入新 job 的全部 `indexed_file` → 逐条写入 `code_symbol` 并回填 `parent_symbol_id` → 批量写入 `call_edge` → 条件更新 `index_job` 为 `SUCCESS`（`WHERE status='INDEXING'`，更新行数不为 1 抛异常回滚）→ 删除该快照其它 `SUCCESS` 版本（子行级联删除）。任一步失败整个事务回滚，旧索引版本保留可用。
- 所有查询接口只读取该快照**最新 SUCCESS job**（`ORDER BY id DESC LIMIT 1`），没有可用索引时返回 `409 INDEX_NOT_READY`，绝不读取 `PENDING/INDEXING/FAILED` 版本或非最新版本。读接口在只读事务中执行，保证 job 与其子行来自同一一致性快照。
- `DELETE /api/repositories/{id}` 在克隆任务之外，还会拒绝存在 `PENDING/INDEXING` 索引任务的仓库（`409 INDEX_IN_PROGRESS`）；删除仓库与创建索引任务共用同一把进程内互斥锁，避免“检查后又被插入新任务”的竞态。

### 解析与符号口径

- **两遍解析**：第一遍用无符号求解器的 JavaParser 解析每个 Java 文件并取 `package` 推导源码根；第二遍将 Java 源码写入系统临时目录镜像（`Files.createTempDirectory("repopilot-java-index-")`，只在内存已有 Git blob 内容时写入，不读工作区文件系统），对每个源码根构建 `JavaParserTypeSolver(root, config)` 再加 `ReflectionTypeSolver(JRE_ONLY)` 组成 `CombinedTypeSolver`，由 `JavaSymbolSolver` 解析；分析结束在 `finally` 中删除临时目录。
- **语言级别**：解析器级别来自 `repopilot.index.language-level`（默认 `JAVA_21`）。高于配置级别的语法会如实 `PARSE_FAILED` 并记录首条问题（含行列与截断到 500 字符的错误信息），不会跳过或放宽解析。
- **符号种类**：`CLASS / INTERFACE / ENUM / RECORD / ANNOTATION / METHOD / CONSTRUCTOR / FIELD`。
  - 类型符号先于成员插入，`parent_symbol_id` 指向直接外层类型（行内无外键约束）；成员按声明顺序插入，父 id 由同批次已插入的 db id 回填；嵌套类型递归处理，嵌套关系正确。
  - `FIELD` 取每个变量声明一条；`METHOD` 记录简单签名 `name(T1, T2)`（可变参数写为 `T...`）与 `resolve().getQualifiedSignature()`；`CONSTRUCTOR` 同理；`AnnotationMemberDeclaration` 记为 `name()` 的 `METHOD`。
  - `RECORD`：record 组件记为私有 `FIELD`（签名 `Type comp`），同时生成隐式 public 访问器 `METHOD`（签名 `comp()`，限定签名 `pkg.Record.comp()`，与 JavaParser 对 `p.comp()` 的解析目标一致）；紧凑构造器（`CompactConstructorDeclaration`）记为 `CONSTRUCTOR`（签名取自 record 组件参数列表，限定签名由组件解析类型拼出，因为 JavaParser 3.29 无法直接解析紧凑构造器节点）。
  - 可见性：`public/protected/private/package`；接口/注解成员以及嵌套在接口/注解中的类型隐式 `public`；枚举构造器隐式 `private`；record 组件字段 `private`。
  - 匿名类/局部类内的方法**不建符号**；枚举常量类体中的方法不单独建符号。
- **调用边范围**：`MethodCallExpr`、`ObjectCreationExpr`、`ExplicitConstructorInvocationStmt`（`this()`/`super()`）、`MethodReferenceExpr`（`::name` 与 `::new`）。
  - 调用方归属：从调用点沿父节点向上找最近的 `MethodDeclaration / ConstructorDeclaration / CompactConstructorDeclaration`；**字段初始化表达式、实例/静态初始化块、注解成员默认值中的调用没有调用方归属，直接跳过不计入调用边**（写入本文档作为限制）。
  - **RESOLVED 判定**：调用点 `resolve()` 得到 `qualifiedSignature` 后，与本次 job 仓内所有 `METHOD/CONSTRUCTOR` 符号的 `qualified_signature` 做精确匹配，且必须**恰好命中 1 个**符号才记为 `RESOLVED` 并写入 `callee_symbol_id / callee_name / callee_signature / callee_qualified_name`（这些字段均取自目标符号的 `name / signature / qualified_name`）。命中 0 个或多个（歧义）、或 `resolve()` 抛异常/无解，均记为 `UNRESOLVED`，只保存 `callee_name` 与调用点，`callee_symbol_id / callee_signature / callee_qualified_name` 为 `NULL`；**绝不按名字或简单签名降级匹配**。
  - **隐式默认构造器**不会被建为符号，因此 `new Foo()` 对没有显式构造器的类归入 `UNRESOLVED`。
  - **JDK/第三方类型调用**不在仓内符号表内，一律 `UNRESOLVED`。
  - 仓库内方法若其参数/返回类型引用了类型求解器无法解析的第三方类型（例如 JGit 的 `Repository`、`ObjectId`、`Transport`），其自身的 `qualified_signature` 可能为 `NULL`，调用方无法精确匹配，如实计入 `UNRESOLVED`。
  - 泛型/可变参数：实测 `varargs(int...)`、泛型方法 `gen(T)`、`identity(T)` 的调用解析结果与声明 `qualified_signature` 一致并成功 `RESOLVED`；若个别场景匹配不上会如实进入 `UNRESOLVED`（不降级）。
- **文件分类与读取边界**（每个叶子条目都写入 `indexed_file`，非 Java 只记元数据不读内容）：
  - `SYMLINK` / `SUBMODULE` → `SKIPPED`（不读 blob，`language` / `line_count` 为 `NULL`）；
  - 命中 `SensitiveRules` 的敏感文件 → `SKIPPED_SENSITIVE`，**完全不读内容**（不调用 `readBlob`、不解码，只写路径、大小与状态，`language` / `line_count` 为 `NULL`）；
  - 非 Java 普通文件 → 只按路径识别 `language`（未知后缀带字母数字则大写后缀，否则 `OTHER`），写 `size_bytes` 与 `SKIPPED`，`line_count` 为 `NULL`，**不读内容**；
  - Java 普通文件 → 从 Git blob 读取字节，严格 UTF-8 解码（去 BOM），含 NUL 字节判为 `PARSE_FAILED`（“文件包含 NUL 字节，疑似二进制文件”），非法 UTF-8 判为 `PARSE_FAILED`（“文件不是有效的 UTF-8 文本”），其余交解析器判定 `PARSED` / `PARSE_FAILED`。`size_bytes` 记实际字节数，`line_count` 记归一化后的行数（`\r\n`/`\r` 统一为 `\n`，仅去掉最后一个末尾换行）。
- **统计口径**（`index_job` 与 `GET /api/snapshots/{id}/index`）：
  - `total_files` = 叶子条目总数（`= processed_files`）；`parsed + parse_failed + skipped + skipped_sensitive = total_files`；`skipped` 包含非 Java 普通文件、`SYMLINK`、`SUBMODULE`。
  - `parse_success_rate = parsed / (parsed + parse_failed)`，分母为 0 时为 `null`。
  - `call_edge_count = resolved + unresolved`；`call_resolution_rate = resolved / call_edge_count`，分母为 0 时为 `null`；二者均保留 4 位小数（`Math.round`）。
  - `duration_ms`：从 worker 取到任务开始，到调用持久化切换前的耗时（不含事务提交时间）；成功任务的 `started_at` 为 `markIndexing` 时刻，`finished_at` 为切换提交前时刻。
  - 失败任务（`FAILED`）的统计与进度列全部为 0，`duration_ms` 记录失败前耗时（启动恢复遗留任务时为 `NULL`），并写 `error_code`、`error_message`（单行截断 500 字符，不含源码内容）。
- **符号/源码接口**：
  - 定义查询：`name` 最长 200；`exact=true` 精确等于，否则大小写不敏感子串（`LOCATE(LOWER(name))`）；`kind` 必须为上述 8 种之一；`page >= 1`、`size` 1–100。
  - 搜索：`q` 去空白后非空且 ≤200；文件按路径、符号按 `name` 或 `qualified_name` 大小写不敏感子串匹配；文件与符号各最多返回 50 条并各带 `total`、`truncated` 语义由上限体现。
  - `GET /api/snapshots/{id}/source`：只读；先做路径规范化与穿越/绝对路径/反斜杠/控制字符校验（非法 `400 PATH_FORBIDDEN`），再按文件名判敏感（敏感 `400 PATH_FORBIDDEN`，且发生在读取任何内容之前），再确认条目为普通 `FILE`（`DIR/SYMLINK/SUBMODULE` 一律 `400 PATH_FORBIDDEN`），不存在返回 `404 NOT_FOUND`；文件大于 2MB、非 UTF-8、含 NUL 字节返回 `400 INVALID_PARAMETER`；`startLine` 缺省 1、`endLine` 缺省 `startLine + 199`；校验 `startLine >= 1`、`endLine >= startLine`、跨度 ≤ 200 行、`startLine <= totalLines`（否则 `400 INVALID_PARAMETER`；空文件在 `startLine` 缺省或为 1 时返回 `startLine=1, endLine=0, totalLines=0, lines=[]`，`startLine > 1` 返回 `400 INVALID_PARAMETER`），`endLine` 超出总行数时截断到 `totalLines`；仅从 Git blob 读取，不读工作区文件系统，不写日志，不写任何文件。
  - 前端 `SourceViewer.vue` 以**纯文本插值**（`{{ line.text }}`）逐行渲染，不使用 `v-html`；每次最多 200 行，支持上下段翻页与行号跳转；点击调用点会打开右侧源码抽屉并高亮对应行。
- **前端入口**：仓库详情页快照表新增「索引」列（最近任务状态、可用版本号）与「代码索引」按钮；文件树页新增「代码索引」按钮，非敏感普通文件可点击打开只读源码抽屉；索引页提供任务卡片（建立/重新建立索引、状态、耗时、统计、进度、失败说明、旧版本仍可用提示）、符号定义查询、关键词搜索、符号详情与调用方/被调用方分页。

## 数据库表（`repopilot`）

- `repository`：唯一约束 `(owner, name)`
- `repository_snapshot`：唯一约束 `(repository_id, commit_sha)`；`workspace_path` 存相对路径
- `clone_job`：状态机 `PENDING → CLONING → SUCCESS / FAILED`，记录 `error_code`、`error_message`
- `analysis_task`：预留表
- `index_job`：索引任务与版本，状态 `PENDING → INDEXING → SUCCESS / FAILED`；统计列见上；索引 `(snapshot_id)`、`(status)`；外键指向 `repository_snapshot`（级联）
- `indexed_file`：每个 job 的每个叶子条目一行，唯一 `(index_job_id, path)`；`parse_status` 为 `PARSED / PARSE_FAILED / SKIPPED / SKIPPED_SENSITIVE`；`line_count` 仅 Java 普通文件有值
- `code_symbol`：`kind / name / qualified_name / signature / qualified_signature / visibility / start_line / end_line`；`parent_symbol_id` **无外键**（由插入顺序保证回填），其余外键（`index_job_id`、`file_id`）级联
- `call_edge`：调用点行，`caller_symbol_id` / `callee_symbol_id`（可空，UNRESOLVED 为 NULL）/ `callee_name` / `callee_signature`（仅 RESOLVED）/ `callee_qualified_name`（仅 RESOLVED）/ `call_file_id` / `call_line` / `resolution_status`（`RESOLVED / UNRESOLVED`）

除 `parent_symbol_id` 外，外键均为 `ON DELETE CASCADE`；删除旧 `index_job` 会级联删除其全部子行。

## API 契约

统一响应：`{ "code": "OK", "message": "success", "data": ... }`；失败时 HTTP 状态码与 `code` 对应。

| 方法 & 路径 | 说明 |
|---|---|
| `POST /api/repositories` `{"url":"https://github.com/{owner}/{repo}"}` | 校验 URL → GitHub API 校验（公开/大小）→ 取默认分支最新 SHA → 同 SHA 幂等直接 `SUCCESS` → 否则建 `PENDING` job 异步克隆。返回 `202 {repositoryId, cloneJobId, snapshotId, status}` |
| `GET /api/repositories` | 仓库列表（含最近任务状态、快照数） |
| `GET /api/repositories/{id}` | 仓库详情 |
| `POST /api/repositories/{id}/sync` | 同步默认分支最新提交；同仓已有 `PENDING/CLONING` 任务时返回已有 job |
| `GET /api/clone-jobs/{id}` | 克隆任务状态轮询 |
| `GET /api/repositories/{id}/snapshots` | 快照列表 |
| `GET /api/snapshots/{id}/tree?path=` | 返回 `path` 目录的**直接子项**（`DIR` 带 `hasChildren`，前端懒展开）。`type`: `FILE/DIR/SYMLINK/SUBMODULE`，附 `size`、`blobId`、`sensitive` |
| `DELETE /api/repositories/{id}` | 物理删除 DB 行（级联）并清理工作区；存在 `PENDING/CLONING` 任务返回 `409 CLONE_IN_PROGRESS`，存在 `PENDING/INDEXING` 索引任务返回 `409 INDEX_IN_PROGRESS` |
| `POST /api/snapshots/{id}/index` | 为快照建立索引；返回 `202 IndexJobView`。已有活跃任务直接返回该任务；磁盘不足/队列满时任务记为 `FAILED` 并返回该 job |
| `GET /api/snapshots/{id}/index` | 返回该快照最近一次索引任务（无任务时 `data: null`）；`IndexJobView` 含 `latestSuccessJobId`、统计、`parseSuccessRate`、`callResolutionRate`、`durationMs`、`errorCode/errorMessage` |
| `GET /api/index-jobs/{id}` | 按 id 查询索引任务（轮询） |
| `GET /api/snapshots/{id}/symbols/definitions?name=&exact=false&kind=&page=1&size=20` | 在最新 SUCCESS 索引中查符号定义，分页返回 `PageView`；`exact` 缺省 false 为大小写不敏感子串 |
| `GET /api/snapshots/{id}/symbols/{symbolId}` | 查询单个符号详情（必须属于最新 SUCCESS 索引，否则 `404 NOT_FOUND`） |
| `GET /api/snapshots/{id}/symbols/{symbolId}/callers?page=1&size=50` | 调用方（`callee_symbol_id = symbolId`）分页；`CallEdgeView` 含调用方符号信息、调用点文件与行号、`resolutionStatus` |
| `GET /api/snapshots/{id}/symbols/{symbolId}/callees?page=1&size=50` | 被调用方（`caller_symbol_id = symbolId`）分页；RESOLVED 行带目标符号类型、路径、起始行；UNRESOLVED 行目标字段为空 |
| `GET /api/snapshots/{id}/search?q=` | 关键词搜索：返回 `{query, indexJobId, files, filesTotal, symbols, symbolsTotal}`，文件与符号各最多 50 条 |
| `GET /api/snapshots/{id}/source?path=&startLine=&endLine=` | 只读返回 Git blob 源码行（最多 200 行，纯文本），规则见上 |

错误码：

| code | HTTP | 触发 |
|---|---|---|
| `INVALID_URL` | 400 | 非 `https://github.com/{owner}/{repo}`、其他协议/主机/内网/端口/用户信息/查询串、owner 连字符开头或结尾、仓库名为 `.`/`..` 等；请求体不是合法 JSON 也返回该码 |
| `INVALID_PARAMETER` | 400 | 请求参数缺失/类型不合法（`page<1`、`size` 超出 1–100、`kind` 非白名单、`q`/`name` 为空或超长、`startLine/endLine` 非法、跨度超 200 行、`startLine` 超出总行数、`path` 缺失）；`source` 文件超过 2MB / 非 UTF-8 / 含 NUL 字节 |
| `PATH_FORBIDDEN` | 400 | 文件树/源码 `path` 含穿越/绝对路径/反斜杠/控制字符；源码请求命中敏感文件；源码目标为 `DIR/SYMLINK/SUBMODULE`；或工作区路径越界（拒绝删除） |
| `NOT_PUBLIC` | 403 | GitHub API 返回 `private=true`（仅在携带可访问私有仓的 token 时出现） |
| `NOT_FOUND` | 404 | 仓库/快照/任务/树路径不存在；GitHub API 返回 404；索引任务不存在；符号不存在或不属于当前可用索引；源码文件不存在 |
| `CLONE_IN_PROGRESS` | 409 | 删除仓库时存在进行中的克隆任务 |
| `INDEX_IN_PROGRESS` | 409 | 删除仓库时存在进行中的索引任务（`PENDING/INDEXING`） |
| `INDEX_NOT_READY` | 409 | 快照尚无可用（SUCCESS）索引，却请求符号/调用关系/搜索源码等读接口 |
| `REPO_TOO_LARGE` | 413 / job | 仓库 `size` 超过 `max-size-mb`，或文件数超过 `max-files` |
| `GITHUB_API_ERROR` | 502 | GitHub API 403/429/5xx、重定向、解析失败、网络失败 |
| `CLONE_FAILED` | job | 克隆失败、配额不足、磁盘空间不足、队列已满等 |
| `CLONE_TIMEOUT` | job | 克隆超过 `timeout-seconds` |
| `INDEX_FAILED` | job | 索引失败（磁盘不足、队列已满、解析/持久化异常、服务重启中断等）；不改变 HTTP 状态，体现在 job 记录中 |

## 安全基线实现映射

1. **URL 白名单**：`UrlValidator` 用 `URI` 解析 + 正则；只接受 `https` + `github.com` + 两段路径；拒绝百分比编码、反斜杠、空白、控制字符、端口、userinfo、query、fragment；规范化去掉 `.git` 后缀与末尾 `/`；克隆 URL 由服务端用校验后的 `owner/name` 重新拼接。
2. **GitHub API**：`GitHubApiClient` 仅访问 `api.github.com`，`HttpClient.Redirect.NEVER`；`private=true` → `NOT_PUBLIC`；`size > 200MB` → `REPO_TOO_LARGE`。URL / API / 大小校验失败时不创建 `repository` 行与 `clone_job`。
3. **克隆**：不浅克隆（完整历史），只拉默认分支（`setCloneAllBranches(false)` + `setBranchesToClone`），不拉 tags（`setNoTags`），不初始化 submodule（`setCloneSubmodules(false)`），不执行仓库脚本/构建。
4. **超时与清理**：JGit `setTimeout` + `Future.get(timeout)`；超时后 `interrupt` 并关闭 transport，克隆线程真正结束后才删除工作区；宽限期内未退出的，由克隆线程退出时自行清理（`WorkspaceManager` 的写入活跃集合防止边写边删）。Windows 下只读 `.git` 对象文件通过清只读属性后删除。
5. **工作区**：每快照独立 `workspace/snapshots/{uuid}`（服务端生成）；克隆前检查总配额（`quota-mb`，按已有文件字节 + API `size` 估算）与磁盘剩余空间（另留 16MB 余量），不足则 job `FAILED` 且不开始克隆。
6. **文件树**：始终从 Workspace 内 Git 对象的 commit tree 读取（`GitTreeInspector`），不遍历工作区文件系统，天然不跟随符号链接；`.git` 不展示；`SYMLINK` / `SUBMODULE(GITLINK)` 分别标记；返回大小与 blob id；`path` 规范化校验防穿越。
7. **敏感文件**：仅按文件名/后缀标记 `.env`、`.env.*`（`.env.example` / `.env.sample` 除外）、`*.pem`、`*.key`、`*.p12`、`*.pfx`、`*.jks`、`*.ppk`、`*.keystore`、`id_rsa*`、`id_dsa*`、`id_ecdsa*`、`id_ed25519*`（前缀匹配，如 `id_rsa_backup` 也会标记）、`.git-credentials`、`.netrc`、`.htpasswd`，不读取内容、不写日志。
8. **删除**：先校验所有快照工作区路径位于 workspace 根内且非根目录（越界则 `PATH_FORBIDDEN` 且不删除）；再删 DB 行（级联）并清理工作区；存在进行中的克隆/索引任务时拒绝删除。
9. **索引与源码只读**：敏感文件在索引阶段不读、在源码接口先判敏感返回 `PATH_FORBIDDEN` 后再读取；非 Java 文件索引只记元数据；源码接口仅从 Git blob 读取，不写工作区、不写日志、单次最多 200 行；解析用临时镜像目录仅包含已从 Git blob 读到的非敏感 Java 源码，分析结束删除（异常路径为尽力清理）。
10. **日志与配置**：数据库密码仅从 `MYSQL_ROOT_PASSWORD` 读取；日志不输出文件内容；代理仅在显式配置 `REPOPILOT_PROXY_*` 时启用，未启用时不影响出站链路。
11. **前端渲染安全**：源码以纯文本插值渲染，不使用 `v-html`，不把源码当 HTML/脚本执行。

## 已知限制与残余风险

- **私有仓与不存在仓不可区分**：未认证的 GitHub API 对两者都返回 404，本服务统一映射为 `NOT_FOUND`；`NOT_PUBLIC` 只在 API 明确返回 `private=true` 时出现（即使用可访问该私有仓的 token 时）。匿名 API 限流额度为 60 次/小时，超限返回 `GITHUB_API_ERROR`。
- **JGit 传输层重定向 / DNS 控制有限**：克隆由 JGit 直接访问 `https://github.com/{owner}/{repo}.git`，服务端虽对 URL 做了白名单并禁用 GitHub API 重定向，但无法完全固定 JGit HTTP 传输层解析到的 IP、无法阻止 DNS 污染/中间人或 GitHub 侧重定向；这是残余风险。启用代理时出站流量经过所配代理。
- **调用边解析限制**：字段初始化表达式、实例/静态初始化块、注解成员默认值中的调用不归因、不记边；匿名类/局部类方法不建符号（其内部调用按外层最近命名方法归因）；隐式默认构造器不建符号导致构造调用 `UNRESOLVED`；JDK/第三方调用、跨分支重复 `qualified_signature`（如仓库内同时存在 `initial` 与 `complete` 两套同名包/类时的歧义）一律 `UNRESOLVED`；参数类型引用类型求解器无法解析的第三方库的仓内方法自身 `qualified_signature` 可能为空，调用方只能记为 `UNRESOLVED`。
- **记录类型**：record 的组件字段与隐式访问器（合成位置取组件声明行）、紧凑构造器已建立符号；record 的显式访问器/其它成员按普通方法处理；未声明的隐式构造器不算符号。
- **源码接口**：单文件超过 2MB 返回 `INVALID_PARAMETER`（即使只取少量行）；`startLine/endLine` 按行切片，不支持只取某列；非 Java 普通文件在 UTF-8 且非敏感时也可预览（与 Java 文件共用行数上限）。
- **多快照（同仓不同 SHA）未实测**：本期没有对同一仓库产生第二个不同 SHA 的快照，验收时可用 `Linjia666/repopilot` 两次 `sync` 之间推送新提交验证；同 SHA 幂等已实测。
- **代理端到端克隆未完整实测**：见阶段 1 交付说明——直连网络下 JGit 克隆 `github.com` 失败，启用代理后 GitHub API 匿名配额耗尽（共享出口 IP 403），仅以 JGit 探针验证了代理克隆可用；未完成“创建仓库→克隆→建索引”全链路经代理的对比测试。
- 配额与空间检查基于 GitHub API 返回的仓库 `size` 估算，并非精确值；磁盘空间不足分支未做真实耗尽测试。
- `JavaCodeAnalyzer` 会把已读取的 Java 源码写入系统临时目录供 `JavaParserTypeSolver` 读取，分析结束后删除；磁盘异常时可能残留临时目录（尽力清理），但不影响工作区与数据库。
- 无用户体系/鉴权，仅面向本机单实例使用；前端为开发服务器模式，未做生产构建部署。前端 `npm run build` 会提示 Element Plus 全量引入导致 chunk 超过 500kB，不影响功能。经 Vite 代理访问且后端未启动时，前端显示 `SERVER_UNAVAILABLE - 无法连接后端服务…`（直连 fetch 失败时为 `NETWORK_ERROR`）。

## 测试

```bash
# 非 Spring 单元测试（无需数据库）
mvn test -Dtest='UrlValidatorTest,SensitiveRulesTest,WorkspaceManagerTest,FileTreeServicePathTest,GitTreeInspectorTest,JavaParserSettingsTest,JavaCodeAnalyzerTest,TextLinesTest,SourceServiceTest,ProxyConfigTest,IndexPersistenceServiceTest,IndexWorkerTest,IndexJobServiceTest'
```

新增/扩展测试说明：

- `JavaCodeAnalyzerTest`：符号与父子关系、5 类调用点（含 `this(...)`、`new`、构造器、方法引用）、字段初始化与静态块不归因、Java 21 语法在 `JAVA_17` 下 `PARSE_FAILED` 并在 `JAVA_21` 下成功、`JavaParserTypeSolver(JAVA_21)` + `ReflectionTypeSolver(JRE_ONLY)` 可解析仓内与 JDK 调用、隐式默认构造器 `UNRESOLVED`、可变参数/泛型方法解析匹配、record 组件/隐式访问器/紧凑构造器符号与调用归属。
- `JavaParserSettingsTest`：大小写解析、非法/空配置抛异常且消息包含配置名。
- `TextLinesTest`：`\r\n`/`\r` 归一、严格 UTF-8（含 BOM、非法序列）、NUL 检测、语言识别。
- `SourceServiceTest`：参数校验先于读取、敏感文件先行 `PATH_FORBIDDEN`、行切片、非 FILE/二进制/非法 UTF-8、空文件、200 行上限。
- `IndexPersistenceServiceTest`：同事务内文件/符号/调用边写入、`parent_symbol_id` 回填、RESOLVED/UNRESOLVED 字段、状态更新失败抛异常且不删旧版本、缺失文件记录报错。
- `IndexWorkerTest`：敏感/非 Java/符号链接不调用 `readBlob`、Java 文件解析结果与统计、解析失败记录错误信息、MOCK 的 `markIndexing=0` 时静默退出。
- `IndexJobServiceTest`：活跃任务幂等复用、无 SUCCESS 索引时 `INDEX_NOT_READY`、非法参数先校验、符号必须属于最新 SUCCESS job。
- `ProxyConfigTest`：代理关闭/开启校验与选择器地址。

`RepoPilotApplicationTests` 需要可用的 MySQL 与 `MYSQL_ROOT_PASSWORD`，不属于上述无需数据库的测试集合。

## 截图

- 阶段 0：`docs/screenshots/01-repo-list.png`、`02-repo-detail.png`、`03-file-tree.png`
- 阶段 1：`04-repo-detail-index.png`（快照表索引列与入口）、`05-index-symbol-callers.png`（符号详情与调用方）、`06-index-callees-unresolved.png`（被调用方 UNRESOLVED 行）、`07-tree-source-drawer.png`（文件树源码预览）、`08-keyword-search.png`（关键词搜索）、`09-backend-offline-error.png`（后端离线提示）

## 协作文档

- `CLAUDE.md`（本地入口，已 gitignore）
- `docs/agents/issue-tracker.md`（local markdown tracker：`.scratch/<feature>/`）
- `docs/agents/triage-labels.md`（默认 5 个标签）
- `docs/agents/domain.md`
