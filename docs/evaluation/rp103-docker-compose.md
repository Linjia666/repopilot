# RP-103：Docker Compose 一键部署

- 日期：2026-12-31
- 基线：`382c703`（RP-102 Flyway 已收口，699 测试，Actions 双绿）
- 目标：`docker compose up` 一条命令启动 MySQL + 后端 + 前端；`.env` 配置密钥；数据卷持久化；本地开发方式保持可用。验收：全新卷空库 Flyway 建库启动、重启数据仍在、未配 LLM Key 调查明确 `LLM_NOT_CONFIGURED`、沙箱不可用明确 `SANDBOX_UNAVAILABLE` 且不降级宿主机。
- 范围：仅容器部署基建与文档；不改 `application.properties`、Java、`pom.xml`、`frontend/src`、测试、`.gitignore`、G1–G4 规则与沙箱隔离参数；不新增 Compose 之外技术栈。

## 1. 新增文件

| 文件 | 说明 |
|---|---|
| `compose.yaml` | 三服务（mysql / backend / frontend）、两卷、healthcheck、`depends_on`、`restart: unless-stopped`；无顶层 `name:`，默认项目名取目录名 `repopilot`，演练用 `-p` 隔离 |
| `.env.example` | 变量模板，密码为 `change-me-*` 占位符，token/LLM key 示例留空；无真实值 |
| `.dockerignore` | 构建上下文排除 `.git`、`.env`、`target/`、`workspace/`、`docs/`、`frontend/node_modules/`、`frontend/dist/`、`.workbuddy*` 等；保留 `design-system/`（前端 `src/styles/tokens.css` 需要 `@import '../../../design-system/repopilot/tokens.css'`） |
| `docker/backend/Dockerfile` | 多阶段：`maven:3.9-eclipse-temurin-17`（`mvn -DskipTests dependency:go-offline` + `mvn -DskipTests package`，Maven Central 无镜像源）→ `eclipse-temurin:17-jre`；安装 curl/tzdata；UID/GID 10001 `repopilot`、`USER 10001:10001`；`TZ=Asia/Shanghai`、`JAVA_TOOL_OPTIONS="-Xmx512m -Duser.timezone=Asia/Shanghai"`（compose 可覆盖）；`/app/workspace` 属主 10001；`ENTRYPOINT ["java","-jar","/app/app.jar"]`；**不装 Docker CLI** |
| `docker/frontend/Dockerfile` | `node:22-alpine` `npm ci` + `npm run build`（镜像内按仓库布局复制 `frontend/` 与 `design-system/`）→ `nginx:1.27-alpine` 静态服务 |
| `docker/frontend/nginx.conf` | SPA `try_files $uri $uri/ /index.html`；`location /api/ { proxy_pass http://backend:8083; }`（无尾斜杠，保留 `/api` 前缀）；超时 120s |
| `README.md` | 快速开始环境说明补充 Compose `.env` 口径；新增「Docker Compose 一键部署」小节（启动/停止/日志/备份/升级/数据卷/账号隔离/已知限制/LAN 与鉴权提示/环境变量优先级）；项目状态补 RP-103 行 |
| `docs/evaluation/rp103-docker-compose.md` | 本文档 |

## 2. 服务拓扑

| 服务 | 镜像 / 构建 | 宿主端口（全部 `127.0.0.1`） | 健康检查 | 依赖 | 卷 |
|---|---|---|---|---|---|
| `mysql` | `mysql:8.0` | `${MYSQL_PORT:-13306}:3306` | `MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqladmin ping -h 127.0.0.1 -uroot --silent`（5s/3s/20 次/30s） | — | `mysql-data:/var/lib/mysql` |
| `backend` | 根上下文 `docker/backend/Dockerfile` | `${BACKEND_PORT:-8084}:8083` | `curl -fsS 'http://127.0.0.1:8083/api/tickets?page=1&size=1'`（10s/5s/12 次/40s） | `mysql: service_healthy` | `workspace:/app/workspace` |
| `frontend` | 根上下文 `docker/frontend/Dockerfile` | `${FRONTEND_PORT:-8090}:80` | `wget -q -O /dev/null http://127.0.0.1/`（10s/5s/6 次/10s） | `backend: service_healthy` | — |

- MySQL 选 `8.0`：本机实测容器内 `SELECT VERSION()` = **8.0.46**，在 Flyway 11.7.2 支持上限 8.1 内，本次启动/迁移**未出现**版本告警（只有历史 `TINYINT(1)` 宽度 WARN）。CI 仍用 `mysql:8`（本机解析为 8.4），两者差异如实记录。
- 账号：`MYSQL_USER=repopilot_app` / `MYSQL_PASSWORD`；实测 `SHOW GRANTS` 为 `GRANT USAGE ON *.*` + `GRANT ALL PRIVILEGES ON repopilot.*`（足够 Flyway DDL 与 38 表）。
- 后端环境：`SPRING_DATASOURCE_URL=jdbc:mysql://mysql:3306/repopilot?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true`（去掉 `createDatabaseIfNotExist`，库由 `MYSQL_DATABASE` 初始化）、`SPRING_DATASOURCE_USERNAME/PASSWORD` 取应用账号、`REPOPILOT_WORKSPACE_ROOT=/app/workspace`；`MYSQL_ROOT_PASSWORD` **不映射进 backend**；不使用 `env_file` 整包注入。
- 卷不带固定全局 `name:`，实际名为 `<project>_mysql-data` / `<project>_workspace`；已删除清单中的 `maven-repo` 卷与 `REPOPILOT_SANDBOX_MAVEN_REPO_PATH` 映射（方案 A 不需要）。
- 沙箱：方案 A——不挂 `/var/run/docker.sock`、后端镜像无 `docker` 命令；`DockerSandboxRunner.preflight` 的 `docker version` 失败（`quickRun` 捕获异常返回 -1）→ `PatchValidationService` 抛 `SANDBOX_UNAVAILABLE`（503），不降级宿主机。本地开发（本机 Docker + `mvn spring-boot:run`）沙箱仍可用。

## 3. 演练环境与证据

演练只在独立项目 `repopilot-rp103-drill` 上进行：`--env-file target/scratch/rp103-drill.env`（一次性随机密码、`BIGMODEL_API_KEY=` 留空、端口 18090/18084/13307），演练后该 env 文件已删除。**不启停本地 8083 后端、不触碰真实库与本机 3306 数据。**

### 3.1 compose 配置校验

- `docker compose -p repopilot-rp103-drill --env-file target/scratch/rp103-drill.env -f compose.yaml config -q` → 通过（`CONFIG VALID`）
- `docker compose -f compose.yaml --env-file .env.example config -q` → 通过

### 3.2 构建与启动

- 首次 `up -d --build` 因 Docker Hub 层下载卡在 `49ec2dab01d9 Downloading 1.049MB` 约 14 分钟（未改镜像源/版本），停止后 `docker compose ... pull` 重试 36 秒成功；`mysql:8.0`、`node:22-alpine` 拉取完成。
- 首次构建前后端均失败并修复：
  1. 前端 `vite` 构建报 `ENOENT ../../../design-system/repopilot/tokens.css`：前端源码跨目录引用 `design-system/`；修正 `docker/frontend/Dockerfile` 在 `/app` 下同时复制 `design-system/` 与 `frontend/`，不改前端源码。
  2. 后端首次 `mvn dependency:go-offline` 出现 Maven Central TLS 握手失败（`Remote host terminated the handshake`）；重试构建成功（7m，仍走 Maven Central，未换镜像源）。
- 最终 `env -u BIGMODEL_API_KEY -u MYSQL_ROOT_PASSWORD docker compose -p repopilot-rp103-drill --env-file ... up -d` → `up_rc=0`；`ps` 显示 mysql/backend/frontend 全部 **healthy**。

### 3.3 环境隔离核对

`docker compose exec backend` 内检查（不打印密码）：

- `BIGMODEL_API_KEY_len=0`、`MYSQL_ROOT_PASSWORD_len=0`、`TZ=Asia/Shanghai`、`JAVA_TOOL_OPTIONS=-Xmx512m -Duser.timezone=Asia/Shanghai`
- `id` → `uid=10001(repopilot) gid=10001(repopilot)`

### 3.4 Flyway 空库建库（全新卷）

后端首次启动日志（`docker compose logs backend`）：

```
Database: jdbc:mysql://mysql:3306/repopilot?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&...
Schema history table `repopilot`.`flyway_schema_history` does not exist yet
Successfully validated 1 migration (execution time 00:00.044s)
All configured schemas are empty; baseline operation skipped. ...
Creating Schema History table `repopilot`.`flyway_schema_history` ...
Current version of schema `repopilot`: << Empty Schema >>
Migrating schema `repopilot` to version "1 - baseline"
Successfully applied 1 migration to schema `repopilot`, now at version v1 (execution time 00:02.452s)
Started RepoPilotApplication in 8.984 seconds
```

SQL 核对：

- `SELECT VERSION()` → `8.0.46`
- `information_schema.tables` → **39**（38 业务表 + 1 历史表）
- `flyway_schema_history` → **1 条**：`1 | 1 | baseline | SQL | success=1`（空库不写入 baseline 行）
- 空库业务表行数：`bug_ticket=0`、`repository=0`

### 3.5 前端与建工单冒烟

- `GET http://127.0.0.1:18090/` → `200 text/html`（396 bytes）
- `GET http://127.0.0.1:18090/tickets/24`（SPA 路由）→ `200 text/html`，返回 `index.html`
- `GET http://127.0.0.1:18090/api/tickets?page=1&size=1`（nginx 反代）→ `200 application/json`，`{"code":"OK",...}`
- 演练库 SQL 插入 1 条 `repository`（`drill/demo`）后，经 nginx 入口 `POST /api/tickets` → `HTTP 201`，`ticket.id=1`、`ticketNo=BUG-20261231-0001`、`status=OPEN`、`priority=P1`、`reporter=drill`。

### 3.6 未配置 LLM Key 负向

- 演练库 SQL fixture：`repository_snapshot`（`workspace_path=snapshots/drill-fixture`）+ `index_job`（`status=SUCCESS`）。
- `POST /api/investigations {"snapshotId":1,"question":"RP-103 drill: llm not configured check"}`（经 nginx）→ `HTTP 202`，`code=OK`，任务：`status=FAILED`、`errorCode=LLM_NOT_CONFIGURED`、`errorMessage="未配置 BIGMODEL_API_KEY 环境变量，调查任务无法调用模型"`、`stepCount=0`、`llmRounds=0`、`durationMs=0`。
- SQL：`investigation_task` 状态与错误码同上；`investigation_step` 计数 **0**（未调用模型、未产生步骤）。

### 3.7 沙箱不可用负向

- 演练库 SQL fixture：为上述任务插入 `patch_suggestion`（`version=1`、`status=READY`、`model_name=drill`、`diff_text` 非空）。
- `POST /api/investigations/1/patch/validate`（经 nginx）→ **`HTTP 503`**：

```json
{"code":"SANDBOX_UNAVAILABLE","message":"沙箱不可用，已拒绝执行（不会在宿主机执行构建/测试）：Docker 不可用（无法连接 Docker daemon）","data":null}
```

- 核对：`patch_validation` 计数 前 **0** → 后 **0**；`docker ps -a --filter label=repopilot.sandbox=true` = **0** 个容器；backend 容器内 `ps -ef | grep -E "mvn|git apply"` 无子进程（无宿主机/容器内构建执行）。

### 3.8 持久化（restart 与 down/up）

| 阶段 | GET /api/tickets/1 | 表数 | `flyway_schema_history` | `bug_ticket` |
|---|---|---|---|---|
| restart 前 | 200（id=1 `BUG-20261231-0001` OPEN） | 39 | 1 | 1 |
| `restart` 后（全部 healthy） | 200（同上） | 39 | 1 | 1 |
| `down`（不带 `-v`）后 | —（容器已删）；卷 `repopilot-rp103-drill_mysql-data`、`repopilot-rp103-drill_workspace` 仍在 | — | — | — |
| `up -d` 后（全部 healthy） | 200（同上） | 39 | 1 | 1（`repository_snapshot=1`） |

- restart 后日志：`Successfully validated 1 migration` → `Current version of schema repopilot: 1` → `Schema repopilot is up to date. No migration necessary.`；down/up 后同样 `up to date. No migration necessary.`。

## 4. 双轴评审与修复

评审对象：6 个新文件（`git diff --merge-base 382c703` 为空，全部为未跟踪新文件）。两轴结论：**Standards：无硬违规，仅文档冲突与判断项；Spec：核心符合，发现文档待补、顶层 `name:` 与 healthcheck 引号问题**。

已修复：

1. **删除 `compose.yaml` 顶层 `name: repopilot`**（符合“卷/项目名不写死”；默认项目名取目录名，演练用 `-p`）。
2. **MySQL healthcheck 改为 `MYSQL_PWD="$$MYSQL_ROOT_PASSWORD" mysqladmin ping ...`**（避免随机密码含特殊字符问题，也不在命令行暴露密码）；修改后重新 `config -q`、`up -d` 验证 mysql 仍 healthy、工单接口仍 200。
3. **README 文档补齐**：新增 Compose 小节、LAN/无鉴权提示、沙箱已知限制；修正快速开始环境句中“密钥不写任何文件”与 Compose `.env` 的口径冲突；`.env.example` 引用的 README 说明已存在。

保留/未采纳（判断项）：

- nginx 前端镜像 master 进程为 root（官方 `nginx:1.27-alpine` 默认；仅静态文件 + 反代，无写权限需求）。非 root nginx 需改监听端口与 `pid`/临时目录，超出本次确认清单，保留并如实记录为后续可选加固。
- `.env.example` 与 `compose.yaml`/`application.properties` 存在默认值重复（模板常见，便于用户查看；保持与代码默认一致）。
- `SPRING_DATASOURCE_URL` 比 `application.properties` 多 `useSSL=false&allowPublicKeyRetrieval=true`（容器 MySQL 8 默认 `caching_sha2_password` 所需；已在 compose 环境变量显式声明）。
- 评审建议的 MySQL `command` 字符集/时区参数、restart 策略、前端 healthcheck 等附加项保留（无害且满足验收）。

## 5. 本地测试与构建

- 后端全量测试（throwaway 目标库，不 clean、不并行、`-Xmx512m`）：`Tests run: 699, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS`（`target/scratch/rp103-test.log` L682/L685）。日志中测试数据源仅出现 `repopilot_flyway_test`（`FlywayMigrationTest`，5/5 通过，14.03s）与 `repopilot_flyway_suite`（Spring 上下文测试），**未对真实 `repopilot` 执行测试**。旧 699 条测试零删改。
- 前端 `npm run build`：成功（`✓ built in 18.66s`，`target/scratch/rp103-frontend-build.log`）。

## 6. 演练过程中的偏差与问题（如实记录）

1. **环境变量优先级导致首次演练误触发 LLM（违反“零 LLM 调用”约束）**：第一次 `up -d --build` 时 shell 环境中存在 `BIGMODEL_API_KEY` 与 `MYSQL_ROOT_PASSWORD`，Compose 插值优先级为 shell 环境 > `--env-file`，导致 backend 容器拿到真实 `BIGMODEL_API_KEY`。此时执行的调查冒烟任务真实调用了模型（`status=FAILED`、`error_code=REPORT_INVALID`、`step_count=9`、`llm_rounds=4`、`duration_ms=16024`，产生 9 条 `investigation_step`）。发现后立刻 `stop backend` 止损，并用 `docker compose -p repopilot-rp103-drill down -v` 清空演练容器与卷；随后所有 Compose 命令均用 `env -u BIGMODEL_API_KEY -u MYSQL_ROOT_PASSWORD` 隔离宿主变量，重新从空卷完整重做全部验收（本文第 3 节证据均来自重做后的干净环境）。该偏差已如实记录；README 已补充“shell 环境变量会覆盖 .env”的提示。
2. 首次 pull 卡住约 14 分钟（未换源/换版本），停止后重试 `pull` 成功。
3. 前端镜像构建失败（`design-system` 未在构建上下文布局内）与后端 Maven Central 首次 TLS 握手失败，已修复/重试成功。
4. 评审后修复项见第 4 节，修复后复跑：`config -q`、演练 `up -d` 健康检查、工单接口 200、本地全量 699 测试与前端构建均通过。

## 7. 清理复核

- `docker compose -p repopilot-rp103-drill --env-file ... down -v --rmi local`：移除演练容器 3 个、网络 `repopilot-rp103-drill_default`、卷 `repopilot-rp103-drill_mysql-data` / `repopilot-rp103-drill_workspace`、本地构建镜像 `repopilot-rp103-drill-backend:latest` / `repopilot-rp103-drill-frontend:latest`。
- 删除 `target/scratch/rp103-drill.env`（演练密码不再留存于文件）。
- 复核：无 `rp103` 容器/卷/网络/镜像；本机 `0.0.0.0:3306` 仍为 PID 6168、`0.0.0.0:8083` 仍为 PID 29076，本地 `GET 127.0.0.1:8083/api/tickets` HTTP 200；`docker compose ls` 仅剩既有 `login-diagnosis-agent`。
- 真实库只读复核（未写）：`repopilot` 表数 **39**、`flyway_schema_history` **2** 行、38 业务表合计 **15,982** 行，与 RP-102 收口状态一致。
- 说明：拉取的 `mysql:8.0`、`node:22-alpine` 基础镜像与 Docker 构建缓存保留（非演练本地构建镜像）；演练日志保留在 `target/scratch/rp103-*.log`（已被 gitignore）。

## 8. 未实测项

- 改动尚未 commit/push，未验证新提交的 GitHub Actions；本地未用默认 `.env`（真实密码）执行 `docker compose up`（仅用 `.env.example` 做 `config -q`、用演练 env 启动）；`docker compose up` 默认项目名 `repopilot` 未实跑（演练均带 `-p repopilot-rp103-drill`）。
- README 中的备份命令（`mysqldump`）未在演练中实际执行；升级路径（新增 V2 迁移在 Compose 中自动应用）未实测，沿用 RP-102 已验证的 Flyway 行为。
- 从本机既有 MySQL 数据迁移到 Compose MySQL 卷未实测（本次仅测全新空卷）。
- 局域网访问/端口绑定修改未实测（默认仅 127.0.0.1，无登录鉴权）；nginx 以官方镜像 root master 运行的非 root 加固未做。
- 第一次失败 pull/构建日志为环境证据，网络是否稳定取决于外部因素。
