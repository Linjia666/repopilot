# RepoPilot

[![CI](https://github.com/Linjia666/repopilot/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/Linjia666/repopilot/actions/workflows/ci.yml)

AI 代码缺陷诊断 Agent：从工单到补丁交付的人机协作闭环。

## 业务闭环

```mermaid
flowchart TD
    A["工单 / 事件接入<br/>手工建单 · 事件零 LLM 自动建单"] --> B["仓库快照与代码索引<br/>JGit 快照 · JavaParser 符号/调用边 · 密钥扫描"]
    B --> C["Agent 证据调查<br/>只读工具白名单 · 代码与运行时证据校验"]
    C --> D["根因结论<br/>状态 WAITING_REVIEW"]
    D --> G1{"G1 人工门禁<br/>确认根因 / 退回 / 驳回"}
    G1 -->|退回重新调查| C
    G1 -->|驳回| X(["工单 REJECTED"])
    G1 -->|确认根因| E["补丁生成<br/>确定性校验 · unified diff"]
    E --> F["Docker 沙箱验证<br/>离线编译/测试 · Surefire 质量报告"]
    F -->|COMPILE_FAILED / TEST_FAILED| R["失败反馈自动修复循环<br/>最多 3 轮 · 脱敏反馈 · 预算受控"]
    R -->|生成新补丁版本| E
    R -.->|EXHAUSTED / FAILED 仍为 FIXING| G2
    F -->|PASSED| G2{"G2 人工门禁<br/>批准 / 驳回 / 返工"}
    G2 -->|返工| D
    G2 -->|驳回，保持 FIXING| E
    G2 -->|批准| G3{"G3 人工门禁<br/>交付已批准补丁"}
    G3 --> K["交付与知识沉淀<br/>导出 .patch · DRAFT 草稿 → 人工发布"]
    K --> G4["G4 补丁 PR 与 CI 回写<br/>人工触发 · 非 force 建分支与 PR · 手动刷新 CI 状态"]
    G4 -.->|不自动合并 / 不改工单状态| M(["PR 待人工合并"])
    classDef gate fill:#F8FAFC,stroke:#EA580C,stroke-width:2px,color:#1E293B;
    class G1,G2,G3 gate;
```

## 核心功能

1. **代码理解与索引**：接入公开仓库生成版本化快照，解析符号与调用边，提供只读源码预览与内容级密钥扫描。
2. **Agent 自主缺陷调查**：只读工具白名单与预算护栏，输出带代码级证据溯源校验的根因结论。
3. **事件接入与运行时证据**：业务异常零 LLM 自动建单；按 TraceId 只读拉取日志与业务记录，校验引用与置信度。
4. **补丁生成与沙箱验证**：确定性校验产出 unified diff，在一次性 Docker 隔离容器内离线编译/测试并解析 Surefire 用例结果。
5. **失败自动修复循环**：对可重试的编译/测试失败生成脱敏反馈并重生成，最多 3 轮；沙箱不可用即停、0 次 LLM、绝不宿主机执行。
6. **人工门禁与交付**：G1 确认根因、G2 批准补丁、G3 交付已批准 `.patch`；无豁免通道，不自动批准或交付。
7. **G4 补丁 PR 与 CI 回写**：仅对已 `RESOLVED` 且交付/审核/验证哈希一致的工单由人工显式触发；在白名单 GitHub 仓库建 `repopilot/ticket-{id}-patch-v{n}` 分支、非 force 推送补丁提交并创建 PR，手动刷新 CI 状态；不自动合并、不自动应用补丁、不改工单状态，token 仅从进程环境读取。
8. **知识沉淀与隔离**：已交付工单生成知识草稿，人工发布后仅供相似检索参考，不注入调查提示词、不作为调查证据。

## 技术栈

| 技术栈 |
|---|
| Java 17 · Spring Boot 3.5 · MyBatis · MySQL 8 · JGit · GitHub REST · JavaParser · LangChain4j（默认 `glm-4-flash`）· Vue 3 + TypeScript + Vite + Element Plus · Docker 离线沙箱 · GitHub Actions（JDK 17 / Node 22） |

## 快速开始

环境：JDK 17、Maven 3.6+、Node 22、MySQL 8（`localhost:3306`）。本地开发时 `MYSQL_ROOT_PASSWORD` 与 `BIGMODEL_API_KEY` 仅注入进程环境、不写入任何文件；Docker Compose 部署改用本机未跟踪的 `.env`（由 `.env.example` 复制，`.env` 已被 `.gitignore` 忽略、绝不提交，`.env.example` 仅含占位符）；未配置 LLM key 时调查任务记为 `FAILED / LLM_NOT_CONFIGURED`，不伪造报告。首次启动可用 `REPOPILOT_ADMIN_USERNAME` / `REPOPILOT_ADMIN_PASSWORD`（≥6 字符）在空 `app_user` 表中创建初始 ADMIN，启动后即可用该账号登录。

```bash
# 后端（8083，Flyway 迁移建库与升级 repopilot）
mvn spring-boot:run

# 前端（5174）
cd frontend && npm install && npm run dev

# 测试（不跑 clean，限堆，不并行）
MAVEN_OPTS=-Xmx512m ./mvnw -o -DargLine=-Xmx512m test
cd frontend && npm run build
```

启动后访问 `http://localhost:5174/`，未登录会跳转登录页。全部配置项、启动恢复与目录结构见[完整 README 存档](docs/README-full.md)。

### 登录与 RBAC（RP-201/202）

- 鉴权方式：Spring Security 服务端 Session Cookie（`JSESSIONID`，内存 Session，默认 8 小时超时，可用 `REPOPILOT_SESSION_TIMEOUT_MINUTES` 覆盖），写操作启用 CSRF（`XSRF-TOKEN` Cookie + `X-XSRF-TOKEN` 请求头）。后端重启后 Session 失效，需要重新登录。
- 角色与权限矩阵（方法级 `@PreAuthorize` 强制）：

  | 能力 | ADMIN | REVIEWER | OPERATOR | VIEWER |
  |---|:---:|:---:|:---:|:---:|
  | 查询类 GET 接口 | ✓ | ✓ | ✓ | ✓ |
  | 工单/模块/仓库/事件映射等普通写操作 | ✓ |  | ✓ |  |
  | G1 确认根因、G2 审批/交付、G3 交付、G4 创建 PR、知识发布 | ✓ | ✓ |  |  |
  | 用户管理 `/api/users` | ✓ |  |  |  |

- 初始管理员：仅当 `app_user` 表为空且提供 `REPOPILOT_ADMIN_USERNAME` / `REPOPILOT_ADMIN_PASSWORD`（≥6 字符）时创建；表非空时忽略环境变量；缺失或弱密码只记 WARN/ERROR，**不阻止启动**，不写死默认口令。密码以 BCrypt 哈希保存，接口与日志不返回 `password_hash`。
- 身份字段：请求体中的 `reporter` / `operator` / `reviewer` / `deliveredBy` 等身份字段在控制器层一律覆盖为当前登录用户，service 签名不变；历史工单已记录的 actor 原值保留。
- 公开端点：`POST /api/auth/login`、`GET /api/auth/csrf`、`GET /api/health` 与 4 个机器通道（`POST /api/events`、`/api/runtime/logs`、`/api/runtime/business-records`、`/api/runtime/pull`，保持 `X-Ingest-Token` 校验）；其余接口（含 `/api/auth/me`、`POST /api/auth/logout`）均需登录。未登录返回 `401 AUTH_REQUIRED`，权限不足返回 `403 FORBIDDEN`，均走既有 `ApiResponse` 信封。
- 已知限制：内存 Session（重启需重新登录、单实例部署）；角色变更或禁用**不会立即失效**已有 Session（禁用后无法重新登录，已有 Session 到期或重启后失效）；无登录失败锁定/限流；无用户管理前端页面（仅 API）；历史 actor 保留原值。详见 [RP-201/202 验收文档](docs/evaluation/rp201-202-auth-rbac.md)。

### Docker Compose 一键部署

前置：Docker Desktop（Docker Engine + Docker Compose v2+）。默认宿主端口全部只绑定 `127.0.0.1`：前端 **8090**、后端 **8084**、MySQL **13306**（避开本地开发的 5174/8083/3306，可改 `.env` 的 `FRONTEND_PORT`/`BACKEND_PORT`/`MYSQL_PORT`）。**已启用登录与 RBAC**（见上节）：首次启动前在 `.env` 设置 `REPOPILOT_ADMIN_USERNAME` / `REPOPILOT_ADMIN_PASSWORD`（≥6 字符）创建初始管理员；如需局域网访问，请自行修改 `compose.yaml` 中的端口绑定并自行评估风险。

```bash
cp .env.example .env    # 必改 MYSQL_ROOT_PASSWORD / MYSQL_PASSWORD / REPOPILOT_ADMIN_PASSWORD；按需填 BIGMODEL_API_KEY 等
docker compose up -d --build
docker compose ps       # 三个服务均为 healthy 后访问 http://localhost:8090/
docker compose logs -f backend
```

- 健康检查：后端 healthcheck 走公开的 `GET /api/health`，前端 healthcheck 走 nginx 根路径，`docker compose ps` 三服务均为 healthy 后再访问。
- 停止（保留数据卷）：`docker compose down`
- 清空数据（⚠️ 删除 MySQL 与 workspace 卷，不可恢复）：`docker compose down -v`
- 备份数据库：`docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqldump -uroot --single-transaction --routines --triggers --events --no-tablespaces --default-character-set=utf8mb4 repopilot' > repopilot-backup.sql`
- 升级：先备份 → `git pull` → `docker compose up -d --build`；后端启动时由 Flyway 自动应用新增 `Vn` 迁移（空库直接执行 `V1__baseline.sql`，数据卷保留不丢数据）。
- 数据卷：`mysql-data`（`/var/lib/mysql`）与 `workspace`（`/app/workspace`）两个项目作用域命名卷，不写死全局卷名；与本地 `./workspace`、本机 MySQL 数据、`~/.m2` 互不共享。
- 账号隔离：后端只拿应用账号 `MYSQL_USER`/`MYSQL_PASSWORD`（`repopilot_app`，仅 `repopilot.*` 库级权限，满足 Flyway DDL），`MYSQL_ROOT_PASSWORD` 只用于 MySQL 初始化与容器内 healthcheck，不进入后端进程；`application.properties` 零改动。
- 已知限制：本 Compose 方案**不挂载 `/var/run/docker.sock`**、后端镜像**不安装 Docker CLI**，补丁沙箱验证会明确返回 `503 SANDBOX_UNAVAILABLE`（不降级宿主机）；需要沙箱验证请使用本地开发方式（本机 Docker + `mvn spring-boot:run`）。未配置 `BIGMODEL_API_KEY` 时调查任务返回 `FAILED / LLM_NOT_CONFIGURED`。
- 注意：Compose 的 shell 环境变量优先级高于 `.env` 文件（如 shell 已存在同名 `MYSQL_ROOT_PASSWORD`/`BIGMODEL_API_KEY` 会覆盖 `.env`）；建议在干净环境启动并核对 `docker compose config`。详见 [RP-103 验收文档](docs/evaluation/rp103-docker-compose.md)。

### 数据库迁移（Flyway）

表结构演进由 Flyway 接管，`spring.sql.init` 已关闭（`spring.flyway.clean-disabled=true`）。`src/main/resources/db/migration/V1__baseline.sql` 为冻结基线（38 张表，与历史 `db/schema.sql` 逐字节一致，旧 `schema.sql` 已删除）。`V2__auth_users.sql` 仅新增 `app_user` 表（BCrypt 哈希、角色、启用状态），空库/已有库启动时自动应用；迁移后业务表为 39 张（另加 `flyway_schema_history` 共 40 张表）。空库首次启动直接执行 V1、V2；已有库首次启动以 `baseline-version=0` 记录 baseline 后幂等执行 V1，再执行 V2，不丢数据，重复启动无副作用。

后续加表/改列流程：

1. 新建 `src/main/resources/db/migration/V2__<小写下划线描述>.sql`（版本号递增，只写本次增量；当前已占用到 `V2`，下一个新迁移从 `V3` 开始）；已发布的迁移文件禁止修改、改名或删除（checksum 由 `validate-on-migrate` 校验），修正只能追加新版本文件。
2. 本地用 throwaway 库跑测试（不要把真实库当测试库）：`SPRING_DATASOURCE_URL='jdbc:mysql://localhost:3306/repopilot_flyway_suite?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&createDatabaseIfNotExist=true' MAVEN_OPTS=-Xmx512m ./mvnw -B -ntp -DargLine=-Xmx512m test`，必要时在 `FlywayMigrationTest` 补充迁移断言。
3. 迁移约定与版本告警说明见 [RP-102 验收文档](docs/evaluation/rp102-flyway.md)。

## 项目状态

- 后端全量 **725** 测试通过（`-Xmx512m`、不 clean、不并行，旧 699 条零删除、仅 `FlywayMigrationTest` 4 条断言适配 V2，新增 26 条：`AuthIntegrationTest` 11 + `AppUserServiceTest` 15）；前端 `npm run build` 通过。
- RP-201/202（登录与 RBAC，2026-12-31）：Spring Security 服务端 Session Cookie + CSRF（`XSRF-TOKEN`/`X-XSRF-TOKEN`），4 角色矩阵（ADMIN/REVIEWER/OPERATOR/VIEWER，方法级 `@PreAuthorize`）；`V2__auth_users.sql` 仅新增 `app_user` 表（BCrypt，接口/日志不返回哈希）；`AdminBootstrap` 仅空表 + 环境变量创建初始 ADMIN（≥6 字符，弱密码/缺失不阻止启动）；身份字段控制器层以 principal 覆盖、历史 actor 保留原值；新增公开 `GET /api/health` 并作为 Compose backend healthcheck；401 `AUTH_REQUIRED` / 403 `FORBIDDEN` 走既有信封；前端新增登录页/路由守卫/当前用户展示并移除本地操作者输入。本地 18085 + `repopilot_auth_drill` 演练与 Compose `repopilot-rp201-drill` 演练逐项通过并已清理（演练期间未触碰 8083/3306/真实库）；真实库已于 2027-01-01 完成 V2 迁移（40 表、Flyway 历史 3 行 `0 BASELINE`/`1`/`2`、`app_user` 创建 1 个 ADMIN 账号、38 张原业务表 15,982 行不变），新版 8083 已启动并通过登录、重启后旧 Session 失效与重新登录验证；已知限制：内存 Session（重启失效、单实例）、角色变更/禁用不即时失效已有 Session、无登录失败锁定、无用户管理 UI、`docs/README-full.md` 未同步。详见 [RP-201/202 验收文档](docs/evaluation/rp201-202-auth-rbac.md)。
- RP-103（Docker Compose 一键部署，2026-12-31）：新增根 `compose.yaml` / `.env.example` / `.dockerignore`、`docker/backend/Dockerfile`、`docker/frontend/Dockerfile` + `docker/frontend/nginx.conf`；三服务（`mysql:8.0` + 多阶段后端 + nginx 前端），默认仅 `127.0.0.1:8090/8084/13306`；演练项目 `repopilot-rp103-drill` 实测空库 Flyway 建库（39 表、历史 1 条 `1 baseline SQL`）、nginx 入口建工单与 SPA 回退、`LLM_NOT_CONFIGURED` 与 `503 SANDBOX_UNAVAILABLE` 负向、restart 与 down/up 持久化全部通过；Compose 下沙箱不可用为已知限制（不挂 docker.sock、不降级宿主机）；本地 699 测试通过、旧测试零删改，`application.properties`/Java/`pom.xml`/`frontend/src`/`.gitignore` 零改动，详见 [RP-103 验收文档](docs/evaluation/rp103-docker-compose.md)。
- RP-102（Flyway 数据库迁移，2026-12-31）：Flyway 11.7.2 接管 schema 演进，`V1__baseline.sql` 冻结 38 表基线（`schema.sql` 已移除）；新增 5 条迁移测试（694+5=699）；throwaway 空库与导入备份的旧库演练均通过（baseline 0 + V1 success、逐表行数不变、二次启动无新历史行）；真实库 `repopilot` 切换后 `flyway_schema_history` 为 `0 BASELINE + 1 SQL`、39 表、38 业务表 15,982 行与切换前一致、二次启动无副作用。本机 MySQL 9.0.1 触发 Flyway 官方最高支持 8.1 的版本告警（CI `mysql:8` 在支持范围内，本机经实测可用），详见 [RP-102 验收文档](docs/evaluation/rp102-flyway.md)。
- Phase 15 实机：工单 #23 自动修复循环 3 轮均 `COMPILE_FAILED`，终态 `EXHAUSTED`，**模型修复成功率 0/3 轮（0/1 案例）**；工单保持 `FIXING`，G2 正确拦截批准（`canApprove=false`，无豁免），未自动批准/交付、不回写业务仓库。
- 第 16 期「补丁 PR 创建与 CI 状态回写（G4）」已实现并实机闭环（2026-12-30）：演示仓库 `Linjia666/repopilot-phase16-demo` 工单 #24 由 `glm-4-flash` 调查定位根因，模型首版补丁因片段空白 `NO_VALID_EDITS` 失败后改用如实标注的 `manual-phase16-demo` 人工构造补丁经真实 Docker 沙箱 `PASSED`（5/5），G2 批准、G3 交付后创建 PR #1（提交 `c5aa86d`，非 force），GitHub Actions CI 转绿后手动刷新 `ciStatus=SUCCESS`；409/403/503/同名分支/幂等/后端不可达负向已实测或标注单测范围；生产恢复确认仍未实现。

## 文档导航

### 完整存档与评测入口

- [完整 README 存档（1455 行：Phase 0–15 细节、API 契约、配置项、数据库表、安全基线、已知限制、测试明细与 74 张截图逐张说明）](docs/README-full.md)
- [调查评测基线报告](docs/evaluation/report.md) · [评测集](docs/evaluation/questions.json) · [运行器](docs/evaluation/run_eval.py) · [评分脚本](docs/evaluation/score_eval.py)

### 阶段验收文档

**RP 迭代**
- [登录与 RBAC（RP-201/202）](docs/evaluation/rp201-202-auth-rbac.md)
- [Docker Compose 一键部署（RP-103）](docs/evaluation/rp103-docker-compose.md)
- [Flyway 数据库迁移（RP-102）](docs/evaluation/rp102-flyway.md)

**第 0–3 期**（仓库接入、代码索引、Agent 调查与模型评测；阶段细节见完整存档）
- 模型验证：[glm-4.7-flash](docs/evaluation/model-validation-glm-4.7-flash.md) · [glm-4.5-flash](docs/evaluation/model-validation-glm-4.5-flash.md) · [强制收尾与限流重试](docs/evaluation/model-validation-improvement2.md)

**第 4–5 期**
- [Patch 生成实机（task 30）](docs/evaluation/patch-validation-task30.md)
- [Docker 沙箱与内容级密钥扫描](docs/evaluation/phase5-sandbox-secret-scan.md)

**第 6–9 期**
- [缺陷工单中心](docs/evaluation/phase6-ticket-center.md)
- [业务上下文与代码关联](docs/evaluation/phase7-business-context.md)
- [影响范围分析](docs/evaluation/phase8-impact-analysis.md)
- [G2 审核与 G3 交付](docs/evaluation/phase9-patch-review-delivery.md)

**第 10–12 期**
- [测试质量验证中心](docs/evaluation/phase10-test-quality.md)
- [知识沉淀](docs/evaluation/phase11-knowledge.md)
- [支付业务示例](docs/evaluation/phase12-payment-example.md)

**第 13–16 期**
- [事件接入中心](docs/evaluation/phase13-event-ingestion.md)
- [运行时证据中心](docs/evaluation/phase14-runtime-evidence.md)
- [补丁自动修复闭环](docs/evaluation/phase15-patch-repair-loop.md)
- [补丁 PR 创建与 CI 状态回写（G4）](docs/evaluation/phase16-pull-request-ci.md)

### 证据与协作

- 截图目录：[docs/screenshots/](docs/screenshots/)（含第 15 期 83–88 与第 16 期 89–96 实机截图；逐张说明见完整存档与各期验收文档）
- 协作文档：[领域词汇](docs/agents/domain.md) · [议题跟踪](docs/agents/issue-tracker.md) · [标签约定](docs/agents/triage-labels.md)
