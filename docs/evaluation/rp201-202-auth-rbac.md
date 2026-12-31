# RP-201/202 登录与 RBAC 验收文档

日期：2026-12-31 · 基线 HEAD：`7dcf4e3`（RP-103 收口，699 测试）· 本轮未做任何 git 写操作、未 commit/push。

## 1. 范围与设计

- 鉴权：Spring Security 6（`spring-boot-starter-security`，版本由 Boot BOM 管理），服务端 Session Cookie（内存 Session，默认 8 小时，`REPOPILOT_SESSION_TIMEOUT_MINUTES` 可覆盖），写操作 CSRF（`CookieCsrfTokenRepository.withHttpOnlyFalse()` + `X-XSRF-TOKEN` 请求头）。
- 角色：`ADMIN` / `REVIEWER` / `OPERATOR` / `VIEWER`；方法级 `@PreAuthorize` 强制矩阵：
  - 查询类 GET：全部角色；
  - 普通写操作（工单、模块、仓库、事件映射、调查、补丁等）：`OPERATOR` + `ADMIN`；
  - G1 确认根因、G2 审批/交付、G3 交付、G4 创建 PR、知识发布：`REVIEWER` + `ADMIN`；
  - 用户管理 `/api/users`：仅 `ADMIN`。
- 数据：`V2__auth_users.sql` 仅新增 `app_user` 表（BCrypt 哈希、角色、启用状态），接口与日志永不返回 `password_hash`。
- 初始管理员：`AdminBootstrap` 仅在 `app_user` 为空且提供 `REPOPILOT_ADMIN_USERNAME` / `REPOPILOT_ADMIN_PASSWORD`（≥12 字符）时创建；表非空忽略环境变量；缺失/弱密码只记 WARN/ERROR，不阻止启动，不写死默认口令。
- 身份字段：控制器层把请求体/参数中的 `reporter` / `operator` / `reviewer` / `deliveredBy` 等覆盖为登录 principal（`CurrentUser.resolve`），service 签名不变；`CurrentUser.resolve(fallback)` 的 fallback 仅用于 standalone 单元测试。历史 `bug_ticket.reporter` / `ticket_audit.actor` 等旧值不回溯。
- 公开端点：`POST /api/auth/login`、`GET /api/auth/csrf`、`GET /api/health`，以及 4 个机器通道 `POST /api/events`、`/api/runtime/logs`、`/api/runtime/business-records`、`/api/runtime/pull`（保持 `X-Ingest-Token` 自己校验）；`/api/auth/me`、`/api/auth/logout` 需要登录。
- 错误信封：401 `AUTH_REQUIRED`（另有登录失败 `INVALID_CREDENTIALS` 401）、403 `FORBIDDEN`（含方法级 `AccessDeniedException`），沿用 `ApiResponse` 信封。新增 `GET /api/health` 仅返回 `{"status":"UP"}`。
- 前端：新增登录页、路由守卫、401 跳转 `/login?redirect=...`、当前用户展示与退出登录；移除本地操作者自由输入，身份仅只读展示（纯 reactive store，不引入 Pinia）。
- Compose：三个宿主端口仍只绑 `127.0.0.1`；backend healthcheck 改为 `curl -fsS http://127.0.0.1:8083/api/health`；`compose.yaml` 逐项映射 `REPOPILOT_ADMIN_USERNAME` / `REPOPILOT_ADMIN_PASSWORD`；`.env.example` 增加管理员占位变量（无 `env_file`、不写死卷名）。

## 2. 改动文件清单

新增：
- `src/main/resources/db/migration/V2__auth_users.sql`
- `src/main/java/com/lin/repopilot/security/SecurityConfig.java`、`CurrentUser.java`
- `src/main/java/com/lin/repopilot/service/AppUserService.java`、`AdminBootstrap.java`
- `src/main/java/com/lin/repopilot/mapper/AppUserMapper.java`、`model/entity/AppUser.java`
- `src/main/java/com/lin/repopilot/controller/AuthController.java`、`UserController.java`、`HealthController.java`
- `src/main/java/com/lin/repopilot/model/dto/LoginRequest.java`、`MeView.java`、`UserView.java`、`CreateUserRequest.java`、`UpdateUserRequest.java`
- `src/test/java/com/lin/repopilot/security/AuthIntegrationTest.java`、`AppUserServiceTest.java`
- `frontend/src/views/Login.vue`、`frontend/src/api/auth.ts`、`frontend/src/stores/auth.ts`
- `docs/evaluation/rp201-202-auth-rbac.md`（本文档）

修改：
- `pom.xml`（仅新增 `spring-boot-starter-security`）
- `src/main/java/com/lin/repopilot/common/ErrorCode.java`、`GlobalExceptionHandler.java`
- 控制器：`TicketController`、`PatchReviewController`、`TicketPullRequestController`、`BusinessModuleController`、`TicketModuleController`、`ImpactAnalysisController`、`KnowledgeController`、`EventController`、`RepositoryController`、`SnapshotController`、`InvestigationController`、`PatchController`、`PatchRepairController`、`TestQualityController`（写操作加 `@PreAuthorize` 并覆盖身份字段）
- DTO 注释：`PatchReviewRequest`、`UpdateKnowledgeRequest`、`PublishKnowledgeRequest`、`PullRequestRequest`
- `src/test/java/com/lin/repopilot/migration/FlywayMigrationTest.java`（已批准的 4 条断言窄例外：空库 2 条迁移/40 表、已有库 3 条历史/40 表、重复迁移 2 条、V1 表 38 张之外含 `app_user`；方法名与断言结构不变，测试零删除）
- 前端：`App.vue`、`main.ts`、`router/index.ts`、`api/http.ts`、`views/TicketList.vue`、`TicketDetail.vue`、`BusinessModuleList.vue`、`BusinessModuleDetail.vue`、`KnowledgeDetail.vue`、`KnowledgeList.vue`
- `compose.yaml`、`.env.example`、`README.md`

未改动：`application.properties`、`V1__baseline.sql`、G1–G4 业务规则、沙箱隔离参数、`docs/README-full.md`。

## 3. 测试与构建证据

- 后端全量（throwaway 库 `repopilot_flyway_suite`，不改真实库；`-Xmx512m`、不 clean、不并行）：
  - 命令：`env -u BIGMODEL_API_KEY -u REPOPILOT_ADMIN_USERNAME -u REPOPILOT_ADMIN_PASSWORD SPRING_DATASOURCE_URL='jdbc:mysql://localhost:3306/repopilot_flyway_suite?...&createDatabaseIfNotExist=true' MAVEN_OPTS=-Xmx512m ./mvnw -B -ntp -DargLine=-Xmx512m test`
  - 结果（`target/scratch/rp201-full-test-3.log`）：
    ```
    [INFO] Tests run: 725, Failures: 0, Errors: 0, Skipped: 0
    [INFO] BUILD SUCCESS
    ```
  - 分项：`FlywayMigrationTest` 5、`AppUserServiceTest` 15、`AuthIntegrationTest` 11；旧 699 + 新增 26 = 725，旧测试零删除，唯一旧测试文件改动为上述 4 条 Flyway 断言。
  - 说明：一次中间失败（721，13 errors）是因为测试命令误 `-u MYSQL_ROOT_PASSWORD` 导致测试数据源无法连接，修正命令后全绿，与应用代码无关。
- 前端构建（`frontend/npm run build` = `vue-tsc --noEmit && vite build`）：`✓ built in 25.86s`（`target/scratch/rp201-frontend-build-2.log`），仅既有 chunk >500kB 提示。
- Compose 配置校验：`env -u BIGMODEL_API_KEY -u MYSQL_ROOT_PASSWORD docker compose -f compose.yaml --env-file .env.example config -q` 通过；演练 env 校验通过。

## 4. 双轴 code-review 结论与修复

评审使用双轴（Standards / Spec）流程，结论与处置：

- Standards：已修复 `AppUser.toString()` 潜在哈希泄露（`@ToString.Exclude`）、删除未使用的 `CurrentUser.username()`、`UserController` 由类级改为方法级 `@PreAuthorize`、4 个 DTO 注释更新为「以登录用户覆盖」、删除前端未使用导出 `canOperate/canReview/fetchCsrf`、`App.vue` 登录页判断改为 `route.name === 'login'`、`http.ts` `apiDelete` 复用 `sendJson`、`KnowledgeList.vue` 文案更新、`AdminBootstrapTest` 重命名补齐为 `AppUserServiceTest`（增加 createUser 哈希不返回等断言）。
- Spec：缺失项（README、`.env.example`、`compose.yaml` healthcheck 与管理员变量、验收文档与已知限制）已在本轮补齐；超范围项（`FlywayMigrationTest` 改动过大）已收敛为 4 条断言 + 2 个常量，无 V2 解析或方法改名。
- 保留的判断项（不阻塞，记录在案）：控制器中约 25 处 record 重建身份字段为显式写法（为最小化 diff 与可读性，未抽 helper）；各控制器 `@PreAuthorize` 角色字符串未引用 `AppUserService.ROLE_*` 常量；`/error` 放行仅用于 Spring 错误分发；`http.ts` 401 清状态与 `main.ts` 跳转回调存在轻微职责重叠。未发现功能性或安全阻断问题。

## 5. 本地 throwaway 演练（端口 18085 + `repopilot_auth_drill`）

环境：`mvnw spring-boot:run` 独立端口 18085；数据源 `repopilot_auth_drill`；`REPOPILOT_WORKSPACE_ROOT=target/scratch/rp201-auth-workspace`；管理员与测试用户口令由 `openssl rand -hex` 生成并仅写入 `target/scratch` 临时 env（演练后删除，不在日志/本文出现）；`BIGMODEL_API_KEY` 与宿主管理员变量已用 `env -u` 隔离。

逐项结果（原始记录 `target/scratch/rp201-auth-drill-evidence-1.txt`）：

| 项 | 验证内容 | 结果 |
|---|---|---|
| 迁移 | 空库首启 Flyway | `Successfully applied 2 migrations to schema repopilot_auth_drill, now at version v2`；`flyway_schema_history` 2 行（`1 baseline SQL`、`2 auth users SQL`，均 success）；`information_schema.tables` 40 张（38 业务表 + `app_user` + 历史表） |
| 初始管理员 | 空表 + env | 日志 `已创建初始管理员账号: drill_admin`；`app_user` 1 行，`password_hash` 长度 60、前缀 `$2a$`；日志无口令/哈希 |
| A 未登录 | `GET /api/tickets`、`GET /api/auth/me` | 均 HTTP 401，`code=AUTH_REQUIRED` |
| B 健康检查 | `GET /api/health` | HTTP 200，`data={"status":"UP"}`（仅 1 字段） |
| C 登录防护 | 无 CSRF 登录 / 错密码 / 不存在用户 | 403 `FORBIDDEN` / 401 `INVALID_CREDENTIALS` / 401 `INVALID_CREDENTIALS` |
| D 登录成功 | admin 登录 + `/api/auth/me` | 200，`username=drill_admin`、`role=ADMIN`；me 同 |
| E 用户管理 | admin 创建 viewer/operator/reviewer | 均 HTTP 201；`role` 分别为 VIEWER/OPERATOR/REVIEWER，id=2/3/4 |
| F 哈希隐藏 | `GET /api/users`（admin） | 200，响应中 `password` 出现 0 次、`$2` 出现 0 次 |
| G 三角色登录 | viewer/operator/reviewer | 均 200，role 正确 |
| H GET 矩阵 | 四角色 `GET /api/tickets` | 均 200 `code=OK` |
| I VIEWER 限制 | POST 工单 / GET 用户列表 | 均 403 `FORBIDDEN` |
| J CSRF 生效 | operator POST 工单不带 `X-XSRF-TOKEN` | 403 `FORBIDDEN` |
| K 身份覆盖 | operator 伪造 `reporter=forged-attacker` 建单 | 首次 404（演练库缺少 `repository id=9001` 夹具，非鉴权问题）；插入与集成测试相同的仓库夹具后重跑：HTTP 201，`ticketId=1`，响应 `reporter=rp_operator`；DB `bug_ticket.reporter=rp_operator`、`ticket_audit (action=TICKET_CREATED).actor=rp_operator` |
| L OPERATOR 越权 | `patch-review` / `pull-request` / `confirm-root-cause`（999999） | 均 403 `FORBIDDEN` |
| M REVIEWER 门禁 | 同上三个接口（伪造 reviewer） | 均 404 `TICKET_NOT_FOUND`（未被角色拦截，进入业务层） |
| N 机器通道 | 无 Session/无 token `POST /api/events`、`/api/runtime/logs` | 均 503 `INGEST_NOT_CONFIGURED`（保持自身 token 校验，未被 401 拦截） |
| O 管理员保护 | admin 禁用自己 / 降级最后一个 ADMIN / reviewer 访问用户列表 | 409 `USER_OPERATION_NOT_ALLOWED` / 409 `USER_OPERATION_NOT_ALLOWED` / 403 `FORBIDDEN` |
| P 重启 | 停 18085 后以同一 env 重启 | Flyway `Schema repopilot_auth_drill is up to date. No migration necessary.`；日志无新建管理员（表非空跳过）；旧 admin Session 访问 `/api/auth/me` → 401 `AUTH_REQUIRED`；已有用户 `rp_operator` 重新登录 200 `role=OPERATOR`；`app_user` 仍 4 行、`flyway_schema_history` 仍 2 行 |

清理：停止 18085 进程（仅该 PID），`DROP DATABASE repopilot_auth_drill`，删除临时候选 env / cookie jar / 工作区；复核 `repopilot_auth_drill` 不存在。

## 6. Compose 演练（project `repopilot-rp201-drill` + 全新卷）

- 使用独立 env 文件 `target/scratch/rp201-drill.env`（演练后删除；随机口令不入库/不入文档）：宿主端口 `FRONTEND_PORT=18090`、`BACKEND_PORT=18091`、`MYSQL_PORT=13316`；`REPOPILOT_ADMIN_USERNAME=drill_admin` 与随机 `REPOPILOT_ADMIN_PASSWORD`；`BIGMODEL_API_KEY` 置空。
- 所有 `docker` 命令前缀 `env -u BIGMODEL_API_KEY -u MYSQL_ROOT_PASSWORD`（并额外 `-u REPOPILOT_ADMIN_USERNAME -u REPOPILOT_ADMIN_PASSWORD` 等宿主同名变量，避免覆盖 `--env-file`）。
- `docker compose -p repopilot-rp201-drill --env-file target/scratch/rp201-drill.env -f compose.yaml up -d --build` 成功；`ps` 结果：
  - `repopilot-rp201-drill-backend-1` Up (healthy)，`127.0.0.1:18091->8083/tcp`
  - `repopilot-rp201-drill-frontend-1` Up (healthy)，`127.0.0.1:18090->80/tcp`
  - `repopilot-rp201-drill-mysql-1` Up (healthy)，`127.0.0.1:13316->3306/tcp`
- 后端日志：`Successfully applied 2 migrations to schema repopilot, now at version v2`；`已创建初始管理员账号: drill_admin`。
- 经 nginx 入口（`http://127.0.0.1:18090`）逐项（原始记录 `target/scratch/rp201-compose-drill-evidence.txt`）：
  - `GET /` 200（`<title>RepoPilot</title>`）；`GET /login` 200（SPA 回退，与 `/` 同 index）；
  - `GET /api/health` 200，`data={"status":"UP"}`；
  - 未登录 `GET /api/tickets` → 401 `AUTH_REQUIRED`；
  - admin 经 `/api/auth/login` 登录 200 `role=ADMIN`，`/api/auth/me` 200；
  - admin 创建 `rp_viewer` / `rp_operator` → 201；
  - viewer 登录 200，GET `/api/tickets` 200，POST `/api/tickets` → 403 `FORBIDDEN`；
  - operator 登录 200，POST `/api/tickets` 伪造 `reporter=forged-attacker` → 201，`reporter=rp_operator`；
  - 无 token `POST /api/events` → 503 `INGEST_NOT_CONFIGURED`。
- 数据库核对（`docker exec repopilot-rp201-drill-mysql-1 ... mysql`）：`flyway_schema_history` 2 行（1 baseline、2 auth users，均 success）；`information_schema.tables` 40 张；`app_user` 3 行（`drill_admin/ADMIN`、`rp_viewer/VIEWER`、`rp_operator/OPERATOR`，哈希长度 60、前缀 `$2a$`）；`bug_ticket` 1 行 `reporter=rp_operator`；`ticket_audit` 1 行 `actor=rp_operator`。
- 清理：`docker compose -p repopilot-rp201-drill --env-file ... down -v --rmi local` 成功，仅删除该 project 的容器/网络/两个卷（`repopilot-rp201-drill_mysql-data`、`repopilot-rp201-drill_workspace`）与本地构建镜像 `repopilot-rp201-drill-backend:latest`、`repopilot-rp201-drill-frontend:latest`；删除临时 env 与 cookie jar。复核：无残留 `rp201` 容器/卷/网络/镜像。未执行 `docker system prune`，未执行裸 `down -v`，其他 project（`login-diagnosis-agent` 等）未触碰。

## 7. 清理复核

- 3306 监听 PID 6168、8083 监听 PID 29076（与演练前一致，未启停 8083）；`GET http://localhost:8083/api/tickets?page=1&size=1` 返回 200。
- 真实库 `repopilot`（只读查询）：`information_schema.tables` 仍 39 张；`flyway_schema_history` 仍 2 行（`0 << Flyway Baseline >>`、`1 baseline`，均 success）；不存在 `app_user` 表；不存在 `repopilot_auth_drill` 库。真实库的 V2 迁移未执行（按批准要求，待提交后另行安排）。
- 未执行任何 git 写操作；`git status` 见交付回复。

## 8. 已知限制与未实测项

已知限制（按设计接受并已在 README 记录）：
- 内存 Session：重启后所有登录失效，需要重新登录；仅支持单实例部署。
- 角色变更/禁用不即时失效已有 Session：禁用用户无法重新登录，但已登录 Session 在其到期或服务重启前仍可用；角色变更同理。
- 无登录失败锁定/限速；无用户管理前端界面（仅 `/api/users` API 与 API 文档）；初始管理员仅在空表时由环境变量创建。
- 历史 actor（旧工单 `reporter`、审计 `actor` 等）保留原值不回溯。
- 前端不引入 Pinia；身份输入框改为只读展示。
- Compose 沙箱仍不可用（不挂 `docker.sock`、不装 Docker CLI，返回 503 `SANDBOX_UNAVAILABLE`）；三端口仍只绑 `127.0.0.1`。

未实测/遗留：
- **未 commit / 未 push / CI 未运行**（按要求不执行 git 写操作）。
- **真实库 `repopilot` 的 V2 迁移未执行**，需在提交后按计划单独安排启动迁移。
- **本地 `target/repopilot-0.0.1-SNAPSHOT.jar` 打包异常（须关注）**：为准备本地演练执行 `./mvnw -DskipTests package` 时，因 8083 后端正在运行并占用该 jar，`maven-jar-plugin` 将磁盘上的 fat jar 覆盖为 thin jar（约 976 KB）后 `spring-boot:repackage` 重命名失败（`Unable to rename ... to ...jar.original`）。8083 进程仍正常响应（200，未重启）；但磁盘 jar 目前**不是可执行 fat jar**。本轮未停止 8083，因此未恢复；需要在允许停止 8083 后重新执行 `./mvnw -DskipTests package`（或 `./mvnw clean package`）恢复。该问题不影响源码、测试与 Compose 镜像构建（Compose 在容器内重新打包）。
- `docs/README-full.md` 为冻结存档，未同步本轮登录/RBAC 变更；`docs/README-full.md` 中仍有旧的无鉴权描述，以根 `README.md` 与本文档为准。
- 浏览器手工点击前端登录页、登出跳转等 UI 交互未在本轮以真实浏览器实测；仅通过 `npm run build`（含 `vue-tsc --noEmit`）与 nginx 入口 API/SPA 冒烟验证；前端冒烟覆盖了 `/login` 的 SPA 回退与 API 登录流程。
- 本机 MySQL 9.0 触发 Flyway「MySQL 9.0 is newer than supported 8.1」告警（既有环境限制，实测迁移成功）；CI 的 `mysql:8` 不受影响。
