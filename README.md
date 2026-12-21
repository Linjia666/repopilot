# RepoPilot

AI 代码缺陷诊断 Agent —— 本期实现「仓库接入与安全基线」：GitHub 公开仓库接入、JGit 克隆与快照、基于 Git Tree 的文件树浏览、敏感文件标记。本期不接 LLM、不做 AST/Agent。

## 技术栈

| 层 | 选型 |
|---|---|
| 后端 | Java 17、Spring Boot 3.5.7、MyBatis 3.0.4、MySQL 8 |
| 克隆 | JGit `7.8.1.202611041320-r` |
| 前端 | Vue 3 + TypeScript + Vite + Element Plus（端口 5174，`/api` 代理到 8083） |

JGit 版本说明：Maven Central 上最新版 `8.0.0.202612020050-r` 的父 POM 要求 `java.version=25`，与本项目 Java 17 不兼容；`7.8.1.202611041320-r` 的父 POM 要求 `java.version=17`，是最新的 Java 17 兼容版本，已锁定。

## 目录结构

```
RepoPilot/
├─ pom.xml
├─ src/main/resources/
│  ├─ application.properties      端口 8083、数据库、克隆/安全配置项
│  └─ db/schema.sql               启动时自动建表（CREATE TABLE IF NOT EXISTS）
├─ src/main/java/com/lin/repopilot/
│  ├─ common/                     ApiResponse、ErrorCode、BizException、全局异常处理
│  ├─ config/                     AppProperties、有界克隆线程池
│  ├─ controller/                 repositories / clone-jobs / snapshots 接口
│  ├─ service/                    UrlValidator、GitHubApiClient、RepositoryService、
│  │                              CloneWorker、WorkspaceManager、GitTreeInspector、
│  │                              FileTreeService、SensitiveRules
│  ├─ mapper/                     MyBatis 注解 Mapper
│  └─ model/                      entity / dto
├─ src/test/java/                 单元测试（URL、路径、敏感规则、Git Tree 夹具）
├─ frontend/                      Vue3 + TS + Vite + Element Plus 三页
├─ docs/agents/                   setup 产出的协作文档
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

### 启动恢复

进程启动时会把上次进程遗留的 `PENDING/CLONING` 任务标记为 `FAILED`（`CLONE_FAILED`，说明“服务重启导致任务中断”），并清理 `workspace/snapshots/` 下没有被任何快照记录引用的孤儿目录（含只读的 `.git` 对象文件）。

## 数据库表（`repopilot`）

- `repository`：唯一约束 `(owner, name)`
- `repository_snapshot`：唯一约束 `(repository_id, commit_sha)`；`workspace_path` 存相对路径
- `clone_job`：状态机 `PENDING → CLONING → SUCCESS / FAILED`，记录 `error_code`、`error_message`
- `analysis_task`：预留表

外键均为 `ON DELETE CASCADE`。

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
| `DELETE /api/repositories/{id}` | 物理删除 DB 行（级联）并清理工作区；存在 `PENDING/CLONING` 任务返回 `409` |

错误码：

| code | HTTP | 触发 |
|---|---|---|
| `INVALID_URL` | 400 | 非 `https://github.com/{owner}/{repo}`、其他协议/主机/内网/端口/用户信息/查询串、owner 连字符开头或结尾、仓库名为 `.`/`..` 等；请求体不是合法 JSON 也返回该码 |
| `PATH_FORBIDDEN` | 400 | 文件树 `path` 含穿越/绝对路径/反斜杠/指向非目录；或工作区路径越界（拒绝删除） |
| `NOT_PUBLIC` | 403 | GitHub API 返回 `private=true`（仅在携带可访问私有仓的 token 时出现） |
| `NOT_FOUND` | 404 | 仓库/快照/任务/树路径不存在；GitHub API 返回 404 |
| `CLONE_IN_PROGRESS` | 409 | 删除仓库时存在进行中的克隆任务 |
| `REPO_TOO_LARGE` | 413 / job | 仓库 `size` 超过 `max-size-mb`，或文件数超过 `max-files` |
| `GITHUB_API_ERROR` | 502 | GitHub API 403/429/5xx、重定向、解析失败、网络失败 |
| `CLONE_FAILED` | job | 克隆失败、配额不足、磁盘空间不足、队列已满等 |
| `CLONE_TIMEOUT` | job | 克隆超过 `timeout-seconds` |

## 安全基线实现映射

1. **URL 白名单**：`UrlValidator` 用 `URI` 解析 + 正则；只接受 `https` + `github.com` + 两段路径；拒绝百分比编码、反斜杠、空白、控制字符、端口、userinfo、query、fragment；规范化去掉 `.git` 后缀与末尾 `/`；克隆 URL 由服务端用校验后的 `owner/name` 重新拼接。
2. **GitHub API**：`GitHubApiClient` 仅访问 `api.github.com`，`HttpClient.Redirect.NEVER`；`private=true` → `NOT_PUBLIC`；`size > 200MB` → `REPO_TOO_LARGE`。URL / API / 大小校验失败时不创建 `repository` 行与 `clone_job`。
3. **克隆**：不浅克隆（完整历史），只拉默认分支（`setCloneAllBranches(false)` + `setBranchesToClone`），不拉 tags（`setNoTags`），不初始化 submodule（`setCloneSubmodules(false)`），不执行仓库脚本/构建。
4. **超时与清理**：JGit `setTimeout` + `Future.get(timeout)`；超时后 `interrupt` 并关闭 transport，克隆线程真正结束后才删除工作区；宽限期内未退出的，由克隆线程退出时自行清理（`WorkspaceManager` 的写入活跃集合防止边写边删）。Windows 下只读 `.git` 对象文件通过清只读属性后删除。
5. **工作区**：每快照独立 `workspace/snapshots/{uuid}`（服务端生成）；克隆前检查总配额（`quota-mb`，按已有文件字节 + API `size` 估算）与磁盘剩余空间（另留 16MB 余量），不足则 job `FAILED` 且不开始克隆。
6. **文件树**：始终从 Workspace 内 Git 对象的 commit tree 读取（`GitTreeInspector`），不遍历工作区文件系统，天然不跟随符号链接；`.git` 不展示；`SYMLINK` / `SUBMODULE(GITLINK)` 分别标记；返回大小与 blob id；`path` 规范化校验防穿越。
7. **敏感文件**：仅按文件名/后缀标记 `.env`、`.env.*`（`.env.example` / `.env.sample` 除外）、`*.pem`、`*.key`、`*.p12`、`*.pfx`、`*.jks`、`*.ppk`、`*.keystore`、`id_rsa*`、`id_dsa*`、`id_ecdsa*`、`id_ed25519*`（前缀匹配，如 `id_rsa_backup` 也会标记）、`.git-credentials`、`.netrc`、`.htpasswd`，不读取内容、不写日志。
8. **删除**：先校验所有快照工作区路径位于 workspace 根内且非根目录（越界则 `PATH_FORBIDDEN` 且不删除）；再删 DB 行（级联）并清理工作区。
9. **日志与配置**：数据库密码仅从 `MYSQL_ROOT_PASSWORD` 读取；日志不输出文件内容。

## 已知限制与残余风险

- **私有仓与不存在仓不可区分**：未认证的 GitHub API 对两者都返回 404，本服务统一映射为 `NOT_FOUND`；`NOT_PUBLIC` 只在 API 明确返回 `private=true` 时出现（即使用可访问该私有仓的 token 时）。匿名 API 限流额度为 60 次/小时，超限返回 `GITHUB_API_ERROR`。
- **JGit 传输层重定向 / DNS 控制有限**：克隆由 JGit 直接访问 `https://github.com/{owner}/{repo}.git`，服务端虽对 URL 做了白名单并禁用 GitHub API 重定向，但无法完全固定 JGit HTTP 传输层解析到的 IP、无法阻止 DNS 污染/中间人或 GitHub 侧重定向；这是残余风险。
- **多快照（同仓不同 SHA）未实测**：本期没有对同一仓库产生第二个不同 SHA 的快照，验收时可用 `Linjia666/repopilot` 两次 `sync` 之间推送新提交验证；同 SHA 幂等已实测。
- 配额与空间检查基于 GitHub API 返回的仓库 `size` 估算，并非精确值；磁盘空间不足分支未做真实耗尽测试。
- 无用户体系/鉴权，仅面向本机单实例使用；前端为开发服务器模式，未做生产构建部署。
- 前端 `npm run build` 会提示 Element Plus 全量引入导致 chunk 超过 500kB，不影响功能。

## 测试

```bash
# 单元测试（无需数据库）
mvn test -Dtest='UrlValidatorTest,SensitiveRulesTest,WorkspaceManagerTest,FileTreeServicePathTest,GitTreeInspectorTest'
```

`GitTreeInspectorTest` 用 JGit 构造本地夹具仓库，覆盖符号链接 (`SYMLINK`)、子模块 (`SUBMODULE`)、敏感文件与环境示例文件标记，并验证符号链接不可作为目录进入（不跟随）。

## 协作文档

- `CLAUDE.md`（本地入口，已 gitignore）
- `docs/agents/issue-tracker.md`（local markdown tracker：`.scratch/<feature>/`）
- `docs/agents/triage-labels.md`（默认 5 个标签）
- `docs/agents/domain.md`
