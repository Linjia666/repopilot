# 第 5 期实机验证记录：Patch 沙箱验证 + 内容级密钥扫描（2026-12-23 首测 / 2026-12-24 Docker 补测）

> 范围：第 5 期未提交工作区（固定点 HEAD `3c15aa2`，未做 git 写）上的实机验证原始结果。2026-12-23 首测时本机 Docker daemon 未运行，沙箱只实测到 `503 SANDBOX_UNAVAILABLE` 拒绝、不建记录、不降级；**2026-12-24 Docker Desktop 启动后完成补测**：构建派生镜像，真实执行 task 30 v1/v2（均 `TEST_FAILED`）与合成夹具 `PASSED / COMPILE_FAILED / APPLY_FAILED`。补测期间修正了 4 处容器脚本/夹具适配问题（见 §3.1），并据实更新未实测清单（§7.2）。

## 1. 环境与构建

- 后端：`./mvnw -o -q -DskipTests package`（不 clean）→ `target/repopilot-0.0.1-SNAPSHOT.jar`；启动 `java -jar target/repopilot-0.0.1-SNAPSHOT.jar`（`MYSQL_ROOT_PASSWORD`、`BIGMODEL_API_KEY` 仅从进程环境注入，未写入文件、未出现在日志；默认模型 `glm-4-flash`，未调用 `glm-4-plus`；两轮验证均未触发任何 LLM 调用）。
- 启动前发现 8083 被早前 IntelliJ 启动的旧后端进程（PID 31780）占用，已停止该进程后改用新 jar 启动；启动后 `GET /api/repositories` 返回 `200`。
- 数据库：启动时 `schema.sql` 自动创建三张新表（`show tables` 确认 `patch_validation`、`secret_scan`、`secret_finding` 均存在）。
- 前端：`cd frontend && npm run build`（`vue-tsc --noEmit && vite build`）通过（仅既有的 Element Plus chunk >500kB 提示）；截图使用 Vite 开发服务器（5174；5173 当时被其他应用占用）+ 无头 Chrome CDP（9223）。
- 补测期间代码变更仅限：`src/main/java/com/lin/repopilot/service/SandboxCommandBuilder.java` 与其测试 `SandboxCommandBuilderTest.java`（见 §3.1/§9）、夹具快照 pom/README diff、文档与截图；未改动 `application.properties`、`pom.xml`、`frontend/package.json`。

## 2. Docker 与沙箱镜像（2026-12-24 补测）

```
client=29.7.2 server=29.7.2
docker images（相关）：
docker.m.daocloud.io/maven:3.9-eclipse-temurin-17   1a352420f7ab   775MB
maven:3.9-eclipse-temurin-17                        1a352420f7ab   775MB
```

- 本地已有基础镜像 `maven:3.9-eclipse-temurin-17`，无需外网拉取；按 `docker/sandbox/Dockerfile` 构建派生镜像：

```
docker build --progress=plain -t repopilot-sandbox-maven:17 -f docker/sandbox/Dockerfile docker/sandbox
… apt-get install -y --no-install-recommends git ca-certificates …
#7 naming to docker.io/library/repopilot-sandbox-maven:17 done
EXIT=0
```

- 镜像校验（`--network none --read-only --user 1000:1000 --tmpfs /tmp:...`）：`id -u` 输出 `1000`、`git version 2.43.0`、`mvn 3.9.16`、`repopilot-sandbox-maven:17` 大小 800MB；只读绑定挂载快照目录（E 盘）与 `~/.m2/repository` 到 `/src`、`/m2` 可读。
- `~/.m2/repository` 存在（337MB，有 `spring-boot-starter-parent:3.5.7`、`junit-jupiter:5.12.2`、`maven-compiler-plugin:3.14.1`、`maven-surefire-plugin:3.5.4`、`maven-resources-plugin:3.3.1/3.5.0` 等）；`repopilot.sandbox.maven-repo-path` 保持默认空（`${user.home}/.m2/repository`）。
- 容器内 Jansi 因 `/tmp` tmpfs 为 `noexec` 打印 native library 警告（`failed to map segment from shared object`），Maven 自动降级继续、不影响退出码与结果（已出现在验证日志中，属已知噪声）。

## 3. 沙箱验证实机结果

### 3.1 补测期间暴露并修复的适配问题（真实运行发现）

1. **`cp -a` 在 Windows 只读绑定挂载失败 → 准备阶段 exit 30**：首跑 task 30 v1（`patch_validation id=1`）返回 `FAILED / SANDBOX_ERROR / exitCode=30 / durationMs=6081`，日志 `cp: preserving times for '/work/.': Operation not permitted`。修复：`cp -a` → `cp -R`（丢弃属主/时间戳保留），`chmod -R u+w /work` → `find /work -mindepth 1 -exec chmod u+w {} + 2>/dev/null || true`（tmpfs 根 `/work` 归 root，chmod 根目录会失败）；另加 `--env MAVEN_CONFIG=/tmp/.m2` 消除 Maven 入口脚本对 `/root/.m2` 的权限拒绝噪声。
2. **CRLF 工作区与 LF diff 不匹配 → `APPLY_FAILED`（误报）**：修复 `cp` 后 task 30 v1 仍 `APPLY_FAILED / exit 10`（`id=2、3`）：`error: patch failed: src/main/java/com/lin/repopilot/service/GitHubApiClient.java:107`，但同一 diff 在宿主机快照 `git apply --check` 通过。定位：快照 #6 工作树文件为 CRLF（`GitHubApiClient.java` 120 对 CRLF，`RepositoryService.java` 216 对 CRLF），宿主全局 `core.autocrlf=true` 而容器内无该配置，`git apply` 以 LF 补丁逐字节匹配失败（容器内 `git status` 也显示全部文件 modified）。修复：脚本在容器内 `git config --global core.autocrlf true`。
3. **离线仓库来源标记 → `DEPENDENCY_UNAVAILABLE`（误报）**：v1 应用成功后（`id=4`）`mvn -o compile` 报 `spring-boot-starter-parent:pom:3.5.7 (present, but unavailable): Cannot access central … in offline mode and the artifact … has not been downloaded from it before`（exit 12）。本机缓存条目 `_remote.repositories` 记录来源 id 为 `central-8fac3ebd…`，与容器内默认仓库 id `central` 不符。修复：两个 Maven 命令加 `-Daether.enhancedLocalRepository.trackingFilename=_repopilot_untracked`（仍严格 `-o`）。容器内手工验证：`mvn -o compile` `BUILD SUCCESS`，`Total time: 33.428 s`。
4. **夹具 Maven 默认插件版本不在缓存**：夹具 v1 首跑（`id=7`）`mvn -o compile` 报 `maven-resources-plugin:3.4.0` 无法离线解析（镜像内 Maven 3.9.16 的默认版本；缓存只有 `3.3.1` 与 `3.5.0`）。修复：夹具 `pom.xml` 固定 `maven-resources-plugin:3.3.1`，`git commit --amend` 为新提交 `bca7673905c9634bd6c5b81ab8dfbcc57f0cb43d` 并同步更新 DB 快照 #10 的 `commit_sha`（仅夹具数据，未动真实快照）。

修复后 `SandboxCommandBuilderTest` 同步断言 `--env MAVEN_CONFIG=/tmp/.m2`、`cp -R /src/. /work/`、`find /work -mindepth 1 -exec chmod u+w {} +`、`git config --global core.autocrlf true`、`-Daether.enhancedLocalRepository.trackingFilename=_repopilot_untracked`。

### 3.2 task 30（快照 #6，旧版 repopilot）patch v1 / v2

原始响应保存在 `target/scratch/p5-task30-v1.json`、`p5-task30-v2.json`（轮询轨迹 `p5-task30-v1.txt`、`p5-task30-v2.txt`）。

| 项 | v1 | v2 |
|---|---|---|
| `patch_validation.id` | 5 | 6 |
| `patchSuggestionId` / `patchVersion` | 1 / 1 | 2 / 2 |
| `status` | `TEST_FAILED` | `TEST_FAILED` |
| `exitCode` | 14 | 14 |
| `durationMs` | 122522 | 125787 |
| `errorMessage` | `mvn -o test 失败（退出码 14）` | `mvn -o test 失败（退出码 14）` |
| `image` | `repopilot-sandbox-maven:17` | `repopilot-sandbox-maven:17` |
| `logText` 字符数 | 12000（原始 158202，已截断） | 12000（已截断） |
| 运行时间（UTC+8） | 12:15:19 → 12:17:22 | 12:17:46 → 12:19:52 |

- 两份验证均先 `git apply` 成功、再 `mvn -o compile` 成功（v1 日志可见 `BUILD SUCCESS`，`Total time: 38.834 s`）；随后 `mvn -o test` 中 5 个非 Spring 测试类共 10 个测试通过：`WorkspaceManagerTest 3`、`UrlValidatorTest 2`、`SensitiveRulesTest 2`、`GitTreeInspectorTest 1`、`FileTreeServicePathTest 2`；接着 `RepoPilotApplicationTests`（`@SpringBootTest`，需要 MySQL）在无网络/无 MySQL 的容器内启动失败，导致 `mvn -o test` 非 0（exit 14）→ `TEST_FAILED`。属预期的环境性失败，非补丁或沙箱实现错误。
- **日志截断说明**：日志按开头 12000 字符保留，Spring 启动失败的条件评估报告占满前半部分，最终断言失败摘要落在截断之后，`log_text` 中未保留（仅可从已保留的 `Tests run` 行与退出码 14 判断）。此为当前“保留开头”截断策略的已知局限（README 已知限制已记录）。
- 修复前迭代记录：`id=1 FAILED(exit 30)`、`id=2/3 APPLY_FAILED`、`id=4 DEPENDENCY_UNAVAILABLE`，均对应 §3.1 的 1–3 项修复，已保留在表中。

### 3.3 合成夹具（快照 #10，全部假凭据）

夹具任务 `investigation_task#48`，三份补丁最终结果（原始响应 `target/scratch/p5-fixture-v1.json`、`p5-fixture-v2.json`、`p5-fixture-v3-fixed.json`）：

| 用例 | 内容 | `patch_validation.id` | `status` | `exitCode` | `durationMs` | 日志摘要 |
|---|---|---|---|---|---|---|
| v1 | README 追加两行（合法 diff） | 8 | `PASSED` | 0 | 40846 | `mvn -o compile` `BUILD SUCCESS` 8.9s；`Tests run: 1, Failures: 0, Errors: 0, Skipped: 0 … SecretConfigTest`；`BUILD SUCCESS` |
| v2 | `SecretConfig.java` 插入 `this is not valid java;`（语法错误） | 9 | `COMPILE_FAILED` | 12 | 15597 | `[ERROR] /work/src/main/java/com/fixture/SecretConfig.java:[16,108] ';' expected`、`[17,9] not a statement` 等 4 个编译错误，`BUILD FAILURE` |
| v3 | 上下文不匹配的 README diff | 11 | `APPLY_FAILED` | 10 | 3411 | `error: patch failed: README.md:1` / `error: README.md: patch does not apply` |

- **v3 夹具修正**：最初构造的 v3 diff 上下文行恰好匹配 README 第 3 行，实跑为 `PASSED`（`id=10, exit 0, durationMs=36718`），属夹具构造错误；已把上下文改为真正不存在的行（`THIS CONTEXT LINE IS NOT IN THE README`）并重测得 `APPLY_FAILED`（`id=11`）。
- 修复前迭代：`id=7 DEPENDENCY_UNAVAILABLE`（resources 插件 3.4.0 缺失，见 §3.1-4）→ 修正夹具 pom 后 `id=8 PASSED`。

### 3.4 `patch_validation` 最终记录（迭代历史保留）

```
id=1  patch=1 status=FAILED                 exit=30 durMs=6081   logLen=211   err=SANDBOX_ERROR        （cp -a 失败）
id=2  patch=1 status=APPLY_FAILED           exit=10 durMs=3495   logLen=354                             （CRLF 未适配）
id=3  patch=1 status=APPLY_FAILED           exit=10 durMs=2798   logLen=354                             （同上重跑）
id=4  patch=1 status=DEPENDENCY_UNAVAILABLE exit=12 durMs=10825  logLen=2492                            （仓库来源标记）
id=5  patch=1 status=TEST_FAILED            exit=14 durMs=122522 logLen=12000                           （最终 task 30 v1）
id=6  patch=2 status=TEST_FAILED            exit=14 durMs=125787 logLen=12000                           （最终 task 30 v2）
id=7  patch=3 status=DEPENDENCY_UNAVAILABLE exit=12 durMs=8593   logLen=1934                            （夹具插件 3.4.0）
id=8  patch=3 status=PASSED                 exit=0  durMs=40846  logLen=3878                            （最终夹具 v1）
id=9  patch=4 status=COMPILE_FAILED         exit=12 durMs=15597  logLen=2945                            （最终夹具 v2）
id=10 patch=5 status=PASSED                 exit=0  durMs=36718  logLen=3878                            （错误夹具 diff 误通过）
id=11 patch=5 status=APPLY_FAILED           exit=10 durMs=3411   logLen=71                              （最终夹具 v3）
```

每个 patch 版本经 `GET .../patch/validation` 返回的最新记录即上表对应终态（id 5/6/8/9/11）；验证日志与 `error_message` 中无宿主路径/密钥（`grep -E "E:/ai_dmeo|C:/Users|31351|MYSQL_ROOT_PASSWORD|BIGMODEL_API_KEY"` 对 5 份最终响应均 0 命中，宿主路径替换为 `<workspace>`/`<maven-repo>`，容器内路径保持 `/work`）。

### 3.5 不可用与参数分支（2026-12-23 首测；2026-12-24 未再制造停止 daemon 场景）

Docker daemon 未运行时实测（原始响应 `target/scratch/p5-sandbox-api-results.txt`）：

```
POST /api/investigations/30/patch/validate?version=1 → 503 {"code":"SANDBOX_UNAVAILABLE","message":"沙箱不可用，已拒绝执行（不会在宿主机执行构建/测试）：Docker 不可用（无法连接 Docker daemon）","data":null}
POST /api/investigations/30/patch/validate?version=2 → 503 同上
GET  /api/investigations/30/patch/validation?version=1 → 404 PATCH_VALIDATION_NOT_FOUND
POST /api/investigations/30/patch/validate?version=0   → 400 INVALID_PARAMETER  「参数 version 必须 >= 1」
POST /api/investigations/30/patch/validate?version=99  → 404 PATCH_NOT_FOUND    「修复建议版本 v99 不存在」
POST /api/investigations/999999/patch/validate         → 404 NOT_FOUND          「调查任务不存在」
```

503 时 `patch_validation` 保持 0 行、未执行宿主机 mvn/脚本、未降级。

## 4. 内容级密钥扫描实机结果

### 4.1 合成夹具仓库与快照

- 目录：`workspace/snapshots/cc62f143-1a12-47a1-a811-abfd03e69f0f`（git 仓库，`main`；初始 commit `d1106e84…`，2026-12-24 仅因固定 `maven-resources-plugin:3.3.1` 追加修改并 amend 为 `bca7673905c9634bd6c5b81ab8dfbcc57f0cb43d`；10 个文件 / 3140 字节，工作区 `git status --porcelain` 0 行）。
- 数据库记录：`repository#12`（`fixture/secret-scan-fixture`，`https://example.invalid/...`）、`repository_snapshot#10`（commit_sha 已同步为 `bca76739…`）。
- 夹具内容（全部为明显的假凭据）：
  - `src/main/java/com/fixture/SecretConfig.java`：假 `API_KEY`（掩码 `sk***GH`）、假 `GITHUB_TOKEN`（`ghp_…` 掩码 `gh***ij`）、假 `password`（掩码 `Fa***YZ`）；
  - `src/main/resources/application.properties`：`fixture.db.password`（`Fa***34`）、`fixture.api_key`（`Fa***ef`）、`fixture.auth_token`（`Fa***90`）；
  - `src/main/resources/application.yml`：`secret:`（`Fa***56`）与假私钥头（`-----BEGIN ***PRIVATE KEY-----`）；
  - `src/test/resources/application.properties`：`${DB_PASSWORD:}`、`<your-token>` 占位符（不命中）；
  - `.env.example`：`your_api_key_here`、`changeme`（非敏感模板，不命中）；
  - `.env`（敏感文件诱饵，含假密钥）、`docs/fake-private.pem`（敏感扩展名诱饵，含假私钥）——**不读内容、不命中**；
  - `README.md`：含一行假 `api_key=`（非 Java/配置文件，不扫描）；
  - `pom.xml`、`src/test/java/com/fixture/SecretConfigTest.java`（最小可离线编译的 Maven 模块 + 可通过单测；`pom.xml` 固定 resources 3.3.1）。
- 索引：`POST /api/snapshots/10/index` → job #11 `SUCCESS`：`totalFiles=10, parsed=2, parseFailed=0, skipped=6, skippedSensitive=2, symbolCount=8, callEdgeCount=6, durationMs=1134`（夹具 commit amend 后未重跑索引，扫描结果仍属 job #11；pom 修改不涉及密钥）。

### 4.2 `GET /api/snapshots/10/secret-findings` 原始结果

```json
{"snapshotId":10,"indexJobId":11,"scanned":true,"filesScanned":7,"filesSkippedSensitive":2,"findingCount":8,"truncated":false,
 "findings":[
  {"path":"src/main/java/com/fixture/SecretConfig.java","line":8,"type":"API_KEY","maskedSnippet":"sk***GH"},
  {"path":"src/main/java/com/fixture/SecretConfig.java","line":9,"type":"TOKEN","maskedSnippet":"gh***ij"},
  {"path":"src/main/java/com/fixture/SecretConfig.java","line":10,"type":"PASSWORD","maskedSnippet":"Fa***YZ"},
  {"path":"src/main/resources/application.properties","line":2,"type":"PASSWORD","maskedSnippet":"Fa***34"},
  {"path":"src/main/resources/application.properties","line":3,"type":"API_KEY","maskedSnippet":"Fa***ef"},
  {"path":"src/main/resources/application.properties","line":4,"type":"TOKEN","maskedSnippet":"Fa***90"},
  {"path":"src/main/resources/application.yml","line":2,"type":"SECRET","maskedSnippet":"Fa***56"},
  {"path":"src/main/resources/application.yml","line":4,"type":"PRIVATE_KEY","maskedSnippet":"-----BEGIN ***PRIVATE KEY-----"}
 ]}
```

- `filesScanned=7`：2 个 Java、`application.properties`（主）、`application.yml`、`src/test/resources/application.properties`、`.env.example`、`pom.xml`（`.xml` 在配置允许清单内）。
- 未扫描：`README.md`（非 Java、非配置扩展名）；`.env` 与 `docs/fake-private.pem` 为敏感文件，**完全不读取**，仅计入 `filesSkippedSensitive=2`。
- 占位符 `${DB_PASSWORD:}`、`<your-token>`、`your_api_key_here`、`changeme` 未产生命中。
- DB `secret_scan` 行：`id=1, index_job_id=11, files_scanned=7, files_skipped_sensitive=2, finding_count=8, truncated=0`；`secret_finding` 8 行与上表一致。
- 旧快照未重索引：`GET /api/snapshots/6/secret-findings` → `200 {"snapshotId":6,"indexJobId":3,"scanned":false,"filesScanned":0,"filesSkippedSensitive":0,"findingCount":0,"truncated":false,"findings":[]}`；快照 #6 保持 `index_job_id=3`（按裁定 ⑦）。不存在快照 → `404 NOT_FOUND`。

### 4.3 完整假密钥不落库/不回显核验

用夹具中 12 个完整假凭据字面量（含 `.env`、`.pem`、README 中的诱饵值与私钥体）逐一 `grep -F -f` 检索：

```
== scan API response ==      NO_FULL_SECRET_IN_API_RESPONSE
== scan DB secret tables ==  NO_FULL_SECRET_IN_DB_FINDINGS
== scan backend log ==       NO_FULL_SECRET_IN_BACKEND_LOG
```

即 `GET /api/snapshots/10/secret-findings` 响应体、DB `secret_scan`/`secret_finding` 全部行、后端日志均不含任何完整假密钥；仅保存 `前2字符 + *** + 后2字符` 掩码片段与 `PRIVATE_KEY` 固定掩码。（夹具源码文件本身按设计仍保存在快照工作区与 Git 对象中，不属于“存储的密钥结果”。）

## 5. 前端与截图

- `docs/screenshots/18-investigation-sandbox.png`（2026-12-24 重拍）：快照 #6 / task 30 的「修复建议 Patch v2」卡片，可见统一 diff、沙箱验证区块真实结果——`TEST_FAILED` 标签、`验证版本 v2`、`耗时 125.79 s（125787 ms）`、`退出码 14`、`镜像 repopilot-sandbox-maven:17`、`完成时间 2026-12-24T12:19:52.735`、`mvn -o test 失败（退出码 14）`、`执行日志（已脱敏、截断，纯文本）` + 「展开日志」按钮（折叠态）与逐条编辑校验表。首测 503 拒绝画面已被替换（其原始证据保留在 §3.5 与历史日志）。
- `docs/screenshots/19-repo-secret-scan.png`：夹具仓库密钥扫描结果弹窗，显示扫描统计（扫描文件数 7、跳过敏感文件数 2、命中数 8、结果截断：未截断）与 8 条命中表（路径、行号、类型、脱敏片段，均为纯文本插值）。
- `docs/screenshots/20-repo-secret-scan-table.png`：夹具仓库详情页快照表（横向滚动到右侧）显示「密钥扫描」列 `命中 8` + 「查看」。
- 前端 `vue-tsc --noEmit && vite build` 通过。

## 6. 清理与只读边界核验（2026-12-24 补测后）

- 快照工作区：快照 #6 `HEAD=f116d2b15a33c4cc7addaf3e2bf12384ce7ef8f5`、`git status --porcelain` 0 行、`README.md`/`pom.xml` sha256 与验证前一致；夹具快照 #10 `HEAD=bca7673905c9634bd6c5b81ab8dfbcc57f0cb43d`、`git status --porcelain` 0 行、`README.md`/`SecretConfig.java` sha256 与验证前一致（无残留 `target/` 等未忽略文件）。
- 容器：`docker ps -a --filter label=repopilot.sandbox=true` 输出 0 行（无 `repopilot-sbx-*` 残留）；其它无关容器未受影响。
- 镜像：仅新增本地镜像 `repopilot-sandbox-maven:17`（800MB，存于 Docker 数据目录，不在 E 盘快照目录）；无其它新增镜像。
- 临时目录：无 `workspace/sandbox*` / `target/sandbox*` 临时工作目录（容器内复制仅在 `/work` tmpfs，容器退出即销毁）；E 盘可用空间验证前后均为 `1.1G`（`df -h /e`）。
- 进程与端口：验证结束后已停止后端 jar、Vite 与无头 Chrome，`8083/5174/9223` 均无监听，无残留 `chrome-profile-phase5`/vite/后端进程。
- 未做 git 写操作；`application.properties`、`pom.xml`、`frontend/package.json` 无改动。`patch_validation` 11 行为本地验证迭代记录（含 §3.1 修正前后），保留供复查。

## 7. 测试结果与未实测清单

### 7.1 全量单元测试

`./mvnw -o test`（日志 `workspace/mvn-test-phase5-final.log`，2026-12-24 补测修正后重跑）：**190 个测试全部通过**（`Tests run: 190, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS`，总耗时 31.189s，含需 MySQL 的 `RepoPilotApplicationTests`）。较第 4 期 160 增加 30 个：

- `SecretScannerTest` 6：6 类规则命中与掩码、占位符忽略、日志脱敏保持占位符、配置允许清单、短值/长值掩码、上限与 `truncated`、非法配置。
- `SecretScanServiceTest` 3：快照不存在 404、无索引 409 `INDEX_NOT_READY`、无扫描记录 `scanned=false`、命中映射。
- `SandboxCommandBuilderTest` 3：`--network none`/`--read-only`/`--cap-drop ALL`/`--user 1000:1000`/内存/CPU/pids/tmpfs 限额、只读挂载快照与 m2、`HOME=/tmp`/`MAVEN_CONFIG=/tmp/.m2`/`MAVEN_OPTS`、固定脚本（`cp -R`、`find chmod u+w`、`safe.directory`、`core.autocrlf true`、`trackingFilename` 覆盖、离线与各阶段 `timeout` 退出码）、Windows 路径转换与含逗号路径拒绝。
- `SandboxResultClassifierTest` 3：exit 0/10/11/12/13/14/15/30 映射（含离线依赖模式识别为 `DEPENDENCY_UNAVAILABLE`）、硬超时、docker daemon 不可用模式。
- `PatchValidationServiceTest` 13：202 建 PENDING 并提交异步、活动记录复用、参数/状态前置校验、Docker 不可用 503 不建记录不降级、队列满 `FAILED/SANDBOX_ERROR`、PASSED 日志脱敏与宿主路径替换、`APPLY_FAILED/COMPILE_FAILED/TEST_FAILED`、`DEPENDENCY_UNAVAILABLE/TIMEOUT`、Docker 运行时异常、非 PENDING 跳过与 patch 不再 READY、超长日志截断、`getLatest` 校验、非法配置构造失败。
- `IndexWorkerTest` 新增 1（扫描非敏感配置与 Java、敏感文件不读、`filesScanned/skippedSensitive/findings` 断言）；`IndexPersistenceServiceTest` 新增 1（`secret_scan` 汇总与掩码 finding 落库）。

### 7.2 未实测清单（如实，2026-12-24 更新）

1. **已实测**：Docker daemon 可用、`docker/sandbox/Dockerfile` 构建派生镜像（800MB，含 git 2.43.0）、容器只读/非 root/`--network none`/tmpfs/只读挂载下真实执行 `cp -R` → `git apply` → `mvn -o compile` → `mvn -o test`、退出后无容器残留、无快照改动；task 30 v1/v2（`TEST_FAILED`，环境性）与夹具 `PASSED`（exit 0，测试 1 个通过）/`COMPILE_FAILED`（exit 12，javac 4 错）/`APPLY_FAILED`（exit 10，上下文不匹配）；日志脱敏/路径替换/12000 字符截断；`DEPENDENCY_UNAVAILABLE` 在修复前迭代中真实出现过（`id=4/7`，离线仓库来源标记/缺插件），修复后正常路径不再触发；前端真实 `TEST_FAILED` 结果卡片截屏（18）。
2. **仍未实机触发（由单元测试覆盖）**：
   - 阶段超时（apply 20s / compile 120s / test 180s）与宿主机硬超时 360s 强杀、`TIMEOUT` 三种 exit（11/13/15）与硬超时 `exitCode=null`；
   - `--cpus 1`、`--pids-limit 128`、`--memory 1024m` 触顶时的行为（OOM/进程数拒绝）与 `no-new-privileges`/`--cap-drop ALL` 的对抗性验证（容器内未尝试提权或逃逸）；
   - 服务重启将 `PENDING/RUNNING` 标记为 `FAILED/SANDBOX_INTERRUPTED`（`StartupRecovery.failStale` 真实数据库路径）、残留容器在硬杀进程场景下的清理；
   - 队列已满拒绝、`409 PATCH_NOT_READY`（非 READY 或 diff 空）、`FAILED/SANDBOX_ERROR`（容器异常退出/启动失败/内部异常）、并发 POST 活动记录复用（单测已覆盖，未并发压测）；
   - Docker daemon 在 2026-12-24 未再次停止，503 不建记录/不降级为 2026-12-23 实测结果；`docker` 命令不在 PATH、镜像缺失、m2 路径无权限的 preflight 失败分支仅单测覆盖；
   - 其它仓库（非本机 `.m2` 缓存、无 `core.autocrlf` 设置、LF 工作区、无 `pom.xml` 的非 Maven 项目）的沙箱表现未测；LF 快照下 `core.autocrlf true` 仍可正常应用（理论上无害），未实机验证；
   - 日志截断只保留开头，长日志末尾的失败详情丢失（task 30 实测暴露）；未实现头尾保留。
3. **密钥扫描边界仍未实机触发**：总命中/单文件命中上限的 `truncated=true`、索引失败/重试时无扫描记录、扫描与索引事务回滚路径、`.env.example` 之外的大小写变体等由单元测试覆盖；未对真实公开仓库重跑索引（按裁定 ⑦ 不对快照 #6 重索引）；夹具 commit amend 后未重跑索引（扫描结果属 amended 前的 job #11，pom 改动不涉及密钥）。

## 8. 交付前 code-review 双轴与修正（2026-12-23）

固定点 `3c15aa2`，两只读子代理分别做 Standards 与 Spec 轴审查；处置如下：

**Standards 轴 HARD（已修）**

1. `PatchValidationService.startValidation` 原先在 `synchronized(mutationLock)` 内调用会 spawn Docker 子进程的 `sandboxRunner.preflight`，会阻塞仓库增删/索引/调查等共用该锁的操作 → 改为两阶段：锁内只做参数/状态/活动记录/快照路径校验（短 DB 操作），释放锁执行 preflight，再进入锁二次检查活动记录后插入 `PENDING` 并提交；并发下后到请求复用先到记录。新增行为由既有 13 个 `PatchValidationServiceTest` 用例覆盖（含 503 不建记录、活动记录复用）。
2. `DockerSandboxRunner.run` 原先同步写整个 diff 到 stdin 后才 `waitFor(hardTimeout)`，大 diff 在管道缓冲满时可能阻塞导致硬超时失效 → 改为独立 daemon 线程 `sandbox-stdin-writer` 写 stdin 并关闭，主线程直接 `waitFor`。
3. `forceRemoveContainer` 原先先 `in.readAllBytes()` 再 `waitFor(15s)`，`docker rm -f` 卡住时读取无限阻塞 → 改为独立 daemon reader 线程读取输出后再 `waitFor(15s)`，超时 `destroyForcibly`。
4. `BoundedOutputCollector` 的 `consume` 与 `text()` 无同步存在数据竞争 → 写入块与 `text()` 均 `synchronized`；超时路径先强杀进程再 `collector.text()`，容器清理统一放到 `finally`（去掉重复 `docker rm -f` 与未使用的 `strippedEnvKeys()`）。
5. `SecretScanner.redactText` 原先只掩码私钥头 `-----BEGIN … PRIVATE KEY-----`，后续密钥体行原样保留 → 改为跨行状态机：命中头部后，后续到 `-----END … PRIVATE KEY-----` 之前的行统一替换为 `****`，END 行保留；`SecretScannerTest.redactsSecretsInLogsButKeepsPlaceholders` 增加多行密钥体断言。

**Spec 轴 WRONG / 文档失实（已修）**

- 沙箱日志截断原为 `substring(0, maxChars) + 后缀`，总长可超过裁定 ④ 的“≤12000 字符” → 改为预留后缀长度后截断正文，总长 ≤ `max-log-chars`；`PatchValidationServiceTest.truncatesOversizedLogs` 收紧为 `length <= 1000`。
- README 第 4 期限制段“未实现构建/测试沙箱验证”与第 5 期矛盾 → 改为说明第 4 期未实现、第 5 期已新增。
- README 密钥扫描表述“单文件字节/行数/条数上限超限置 `truncated`”不准确 → 改为“超过 `max-file-bytes` 跳过、行按 `max-line-chars` 截断后匹配，命中总数/单文件命中数超限置 `truncated`”。
- README 关于基础镜像 `git`、镜像构建、启动恢复遗留容器清理等表述已改为如实描述。
- 沙箱日志净化补充清理 OSC 序列与孤立 ESC/BEL/BS 控制字符。

**judgement（接受/已修）**：`SandboxCommandBuilder` 挂载路径仅拒逗号（路径均由服务端 `WorkspaceManager` 派生，风险低，接受）；`errorMessage` 已全部来自内部固定文案或经 `sanitizeMessage`，接受；`SecretScanner` 5–8 位值掩码保留前后 2 字符（与“前后各留 2 字符”裁定一致，接受）；`Investigation.vue` 轮询失败持续重试（接受）；`RepoDetail.vue` `error` 与 `idle` 同显示 `-`（低风险，接受）；前端 `loadSandboxState` 切换版本先清空旧结果（已修）。

**评审后复核（2026-12-23 23:30）**

- 全量 `./mvnw -o test`：**190/190** 通过，`BUILD SUCCESS`；前端 `npm run build` 通过。
- 重新打包并冒烟：Docker 不可用时 `POST /api/investigations/30/patch/validate?version=1` 仍 `503 SANDBOX_UNAVAILABLE`（不降级）；`GET /api/snapshots/10/secret-findings` 仍 `scanned=true, filesScanned=7, filesSkippedSensitive=2, findingCount=8`，响应中无完整假密钥；`GET /api/snapshots/6/secret-findings` 仍 `scanned=false, indexJobId=3`；`patch_validation` 仍 0 行。

## 9. Docker 补测后代码变更与复核（2026-12-24）

- 代码变更：`SandboxCommandBuilder.java`（`MAVEN_CONFIG=/tmp/.m2`、`cp -R`、`find chmod u+w`、`git config core.autocrlf true`、Maven 命令加 `-Daether.enhancedLocalRepository.trackingFilename=_repopilot_untracked`）与 `SandboxCommandBuilderTest.java` 断言同步；`README.md`、本文档、`docs/evaluation/report.md` §14、`.workbuddy/memory/2026-12-24.md`；截图 `18-investigation-sandbox.png`。未改 `application.properties`、`pom.xml`、`frontend/package.json`、`frontend/src/**`。
- 复核：全量 `./mvnw -o test` **190/190** 通过（31.189s，`workspace/mvn-test-phase5-final.log`）；前端 `npm run build` 通过；`target/repopilot-0.0.1-SNAPSHOT.jar` 重新打包后完成 §3.2/§3.3 全部实机验证；快照 #6 与夹具快照工作区 `git status --porcelain` 0 行、sha256 未变；`docker ps -a --filter label=repopilot.sandbox=true` 为空；`8083/5174/9223` 无监听；未 git 写（HEAD 仍 `3c15aa2`）。
