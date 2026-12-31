# RP-102：Flyway 数据库迁移

- 日期：2026-12-31
- 基线：`eb69ea2`（Phase 16 已收口，694 测试，Actions run `52934587911` 双绿）
- 目标：Flyway 接管 schema 演进；现有结构冻结为 `V1` baseline，后续变更只新增 `V2/V3` 迁移文件；空库可从零建库启动，已有数据的旧库升级不丢数据，重复启动无副作用。
- 范围：仅数据库迁移基建（pom、配置、迁移文件、迁移测试、文档）；不改 G1/G2/G3/G4 业务规则，不新增 Flyway 之外依赖，零 LLM 调用。

## 1. 变更文件

| 文件 | 变更 |
|---|---|
| `pom.xml` | 新增 `org.flywaydb:flyway-core`、`org.flywaydb:flyway-mysql`，不写版本（Spring Boot 3.5.7 BOM 管 `flyway.version=11.7.2`） |
| `src/main/resources/application.properties` | `spring.sql.init.mode=always` → `never`；删除 `spring.sql.init.schema-locations=classpath:db/schema.sql`；新增 `spring.flyway.baseline-on-migrate=true`、`spring.flyway.baseline-version=0`、`spring.flyway.clean-disabled=true`；其余行未动，密钥仍为环境变量占位 |
| `src/main/resources/db/migration/V1__baseline.sql` | 新增；与原 `db/schema.sql` 逐字节一致（797 行、38 条 `CREATE TABLE IF NOT EXISTS`、无 DML/种子数据、`CREATE TABLE` 计数 38、分号 38） |
| `src/main/resources/db/schema.sql` | 删除（内容已原样搬入 V1） |
| `src/test/java/com/lin/repopilot/migration/FlywayMigrationTest.java` | 新增 5 条迁移测试，只用 `repopilot_flyway_test` 临时库，强制要求 `MYSQL_ROOT_PASSWORD`，密码不落文件 |
| `README.md` | 快速开始注释改为 Flyway 表述；新增「数据库迁移（Flyway）」小节；项目状态更新测试数与 RP-102 行 |
| `docs/evaluation/rp102-flyway.md` | 本文档 |

## 2. 现状核对（实施前只读）

- `schema.sql`：797 行、38 张表（含 Phase 16 的 `ticket_pull_request`），全部为 `CREATE TABLE IF NOT EXISTS`，无种子数据、无 ALTER、无独立 CREATE INDEX、无存储过程/触发器。
- 本地库 `repopilot`（MySQL 9.0.1）：38 张表与 `schema.sql` 表名完全一致；逐表列名与顺序全部一致（0 处列差异）；无 `flyway_schema_history`、无存储过程/触发器。
- 索引漂移（仅记录，不手写 DDL 对齐，按确认结论保留）：
  - `event_ingest`：库中索引为 `idx_event_ingest_merge_created(merge_key, created_at)`，schema 中为 `idx_event_ingest_merge(merge_key, created_at)`（同列、名字不同）；库中缺 `idx_event_ingest_fingerprint(error_fingerprint)`；库中多 `idx_event_ingest_ticket(ticket_id)`。
  - `event_service_mapping`：schema 中有 `KEY idx_event_service_repo(repository_id)`，库中无同名索引，仅外键自动索引 `fk_event_service_repository(repository_id)`（同列）。
  - 其余 3 处“库中有、schema 中无”索引均为外键自动索引，不属于漂移。
- 启动建表入口只有 `spring.sql.init` 执行 `db/schema.sql`；Java 代码中无启动 DDL（`CommandLineRunner`/`JdbcTemplate`/`ALTER TABLE` 等为 0）。
- 测试：仅 1 个 `@SpringBootTest`（`RepoPilotApplicationTests`）；CI 的 `mysql:8` service 通过 `MYSQL_DATABASE=repopilot` 直接创建空库。

## 3. 接入方案（选 B）

- 取值：`spring.flyway.baseline-on-migrate=true`、`spring.flyway.baseline-version=0`、`spring.flyway.clean-disabled=true`。
- 理由：V1 为 38/38 纯 `CREATE TABLE IF NOT EXISTS` 且零 DML，在旧库上幂等执行无副作用；本地库表名/列与 V1 完全一致，但 2 张表存在索引漂移，不满足“baseline-version=1 跳过 V1 要求结构与 V1 完全一致”的前提；B 方案还能对缺失表自愈。
- 空库路径：Flyway 判定 schema 为空时跳过 baseline，直接执行 V1。
- 旧库路径：Flyway 先写入 `0 BASELINE` 记录，再执行 V1（`IF NOT EXISTS` 全部 no-op），历史表最终为 `0 BASELINE + 1 SQL`。
- 已知限制：`IF NOT EXISTS` 不会对齐既有表的列/索引漂移；已发布迁移文件通过 `validate-on-migrate`（默认 true）校验 checksum，任何修正必须新增版本文件。

## 4. 版本告警与处置（已确认接受，继续实施）

本机 MySQL 9.0.1 + Flyway 11.7.2 启动/测试时的三类日志，均如实记录：

1. **Flyway 版本告警**：`Flyway upgrade recommended: MySQL 9.0 is newer than this version of Flyway and support has not been tested. The latest supported version of MySQL is 8.1.`
   - CI 使用 `mysql:8` 在官方支持范围内；本机 9.0.1 经迁移测试、两项 throwaway 演练与真实库切换实证可用；后续 Spring Boot 升级时复评 Flyway 版本。未升级 Flyway、未改动 pom 版本约定、未降级 MySQL。
2. **TINYINT 显示宽度提示**：`DB: Integer display width is deprecated and will be removed in a future release. (SQL State: HY000 - Error Code: 1681)`——来自原 schema 的 `TINYINT(1)` 写法；V1 保持与原 `schema.sql` 逐字节一致，不为该提示改动。
3. **旧库演练 `Table already exists` WARN**（`CREATE TABLE IF NOT EXISTS` 全部 38 条各一条）：B 方案在旧库幂等执行 V1 的预期行为。

## 5. 测试结果

- 命令：`SPRING_DATASOURCE_URL=jdbc:mysql://localhost:3306/repopilot_flyway_suite?...` 下 `MAVEN_OPTS=-Xmx512m ./mvnw -B -ntp -DargLine=-Xmx512m test`（不 clean、不并行）；测试目标 schema 以运行日志为准：`FlywayMigrationTest` 用 `repopilot_flyway_test`，Spring 上下文测试用 `repopilot_flyway_suite`，均为 `repopilot_flyway_` 前缀的 throwaway schema、不是 `repopilot`。
- 结果：`Tests run: 699, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS`；`FlywayMigrationTest` 5/5 通过（15.35s），旧 694 条零删改（694 + 5 = 699）。日志：`target/scratch/rp102-test-3-review.log`。
- 前端 `npm run build`：成功（25.04s，`target/scratch/rp102-frontend-build.log`）。
- 新增 5 条迁移测试：
  1. `emptySchemaMigratesFromScratch`：空 schema 上迁移，生成 38 表 + 历史表，历史仅 `1 SQL` success，`validate` 通过；
  2. `existingSchemaWithDataBaselinesAtZeroAndPreservesData`：先建旧结构并写合成样例数据，再以 `baseline-version=0` 迁移，历史为 `0 BASELINE + 1 SQL` success，逐表行数与数据保留；
  3. `repeatedMigrateIsNoOp`：二次迁移 `migrationsExecuted=0`，历史表与数据不变；
  4. `migratedSchemaMatchesV1Definition`：迁移后的 38 表列名、列类型、可空性、自增属性与 V1 解析结果逐列一致；
  5. `baselineFileIsPureIdempotentDdlAndConfigPointsAtFlyway`：V1 为 38 条纯 `CREATE TABLE IF NOT EXISTS ... ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`、旧 `db/schema.sql` 已删除、`application.properties` 指向 Flyway 且关闭 `spring.sql.init`。
- CI 空库路径：`ci.yml` 未改；`mysql:8` service 的 `repopilot` 为空库，现有 `RepoPilotApplicationTests.contextLoads` 在 CI 上会触发 Flyway 从零建库，新迁移测试也使用 throwaway schema。该 CI 运行将在本次改动提交推送后发生，当前尚未实测（如实标注）。

## 6. 真实库备份（切换前完成并校验）

- 备份文件：`target/scratch/backup/repopilot-pre-flyway-20261231-173824.sql`（`target/` 被 `.gitignore` 忽略；含业务数据，仅留本机 scratch，不提交、不外传）。
- 方式：`mysqldump --single-transaction --routines --triggers --events --set-gtid-purged=OFF --no-tablespaces --default-character-set=utf8mb4`，密码经 `MYSQL_PWD` 环境变量注入（未写入文件、未打印）。
- 校验：文件大小 **3,174,513 bytes**（>0）；sha256 `c2b856e1c29b624d655065bc9d8e00b1c1c9086c51e816016efca8cd8045a527`；`CREATE TABLE` 计数 **38**；`INSERT INTO` 块 38；末尾含 `Dump completed` 标记；stderr 为空。
- 行数快照：`target/scratch/backup/repopilot-counts-before.txt`，38 表合计 **15,982** 行（bug_ticket 20、repository 7、ticket_pull_request 1、ticket_audit 76、patch_suggestion 22、patch_validation 29、call_edge 11108、code_symbol 2713 等）。

## 7. throwaway 演练

### 7.1 空库 `repopilot_flyway_empty`（启动前 DROP，让应用 `createDatabaseIfNotExist=true` 新建空库）

- Flyway 日志：`All configured schemas are empty; baseline operation skipped.` → `Migrating schema repopilot_flyway_empty to version "1 - baseline"` → `Successfully applied 1 migration ... now at version v1`（2.394s）；`Started RepoPilotApplication in 13.592s`。
- 核对：总表数 **39**（38 业务表 + `flyway_schema_history`）；历史记录 1 条：`1 / baseline / SQL / success=1`（空库无 baseline 行）；38 张业务表全部 0 行；`GET /api/tickets` 返回 HTTP 200。
- 日志：`target/scratch/rp102-empty-rehearsal.log`。

### 7.2 旧库 `repopilot_flyway_old`（导入备份）

- 导入：`mysql repopilot_flyway_old < 备份.sql` 返回码 0；导入后 38 表合计 **15,982** 行，与切换前快照逐表一致。
- 首次启动（指向旧库）：
  - 日志：`Creating Schema History table ... with baseline ...` → `Successfully baselined schema with version: 0` → `Migrating schema repopilot_flyway_old to version "1 - baseline"` → `Successfully applied 1 migration ... now at version v1`（0.347s）；另有 38 条 `Table '...' already exists` WARN（预期）。
  - 核对：总表数 **39**；历史记录 2 条：`0 / << Flyway Baseline >> / BASELINE / success=1`、`1 / baseline / SQL / success=1`；38 表合计仍 **15,982** 行，逐表与迁移前完全一致；`GET /api/tickets` HTTP 200。
  - 日志：`target/scratch/rp102-old-rehearsal-1.log`。
- 二次启动：日志 `Current version of schema repopilot_flyway_old: 1`、`Schema repopilot_flyway_old is up to date. No migration necessary.`；历史表仍为 2 条（无新行）；`GET /api/tickets` HTTP 200。日志：`target/scratch/rp102-old-rehearsal-2.log`。

## 8. 真实库切换（`repopilot`）

- 前置：两项 throwaway 演练通过后执行；先停旧 8083 进程（原 PID 26204），再用新构建 `target/repopilot-0.0.1-SNAPSHOT.jar` 启动（环境变量从用户级注册表读入，不打印密钥）。
- 首次启动日志：`Creating Schema History table repopilot.flyway_schema_history with baseline ...` → `Successfully baselined schema with version: 0` → `Successfully applied 1 migration to schema repopilot, now at version v1`（0.296s）；`Started RepoPilotApplication in 11.345s`；无 ERROR。
- 核对：
  - 总表数 **39**（`flyway_schema_history` 已存在）；
  - 历史记录 2 条：`0 / << Flyway Baseline >> / BASELINE / success=1`、`1 / baseline / SQL / success=1`；
  - 38 张业务表合计 **15,982** 行，与 `repopilot-counts-before.txt` 逐表完全一致（diff 为空）；
  - `GET /api/tickets` HTTP 200（`total=19`）；`GET /api/tickets/24/pull-request` HTTP 200（PR #1 `OPEN`、`ciStatus=SUCCESS`、`tokenConfigured=true`）；
  - 日志无 ERROR（计数 0）。
  - 日志：`target/scratch/rp102-backend-real-1.log`。
- 二次启动：日志 `Current version of schema repopilot: 1`、`Schema repopilot is up to date. No migration necessary.`；历史表仍为 2 条（无新行）；总表数 39；`bug_ticket` 20 行；`GET /api/tickets` HTTP 200；无 ERROR。日志：`target/scratch/rp102-backend-real-2.log`。新后端保持在 8083 运行。

## 9. 双轴评审与修复

- 评审方式：code-review 双轴（Standards / Spec）并行子代理评审 `git diff eb69ea2` + 未跟踪文件；两轴结论均为 **PASS WITH NITS**（Standards：硬违规 0、判断项 8；Spec：缺失 0、越界 1 处、实现偏弱 2 处）。
- 已修复项：
  1. 删除未使用的 `V1_LOCATION` 常量，提取 `EXPECTED_TABLE_COUNT`、路径/资源常量，去掉重复字面量；
  2. 合并 3 处重复的 schema 前缀守卫为 `assertThrowawaySchemaName()`；
  3. 表集合比较改用 `Set` 语义，不再用无序的 `LinkedHashSet` 包装；
  4. 列比对从“仅列名”增强为“列名 + 列类型 + 可空性 + 自增属性”逐列比对；
  5. V1 静态检查由行首正则改为逐语句断言必须是 `CREATE TABLE IF NOT EXISTS ... ENGINE=InnoDB DEFAULT CHARSET=utf8mb4`；
  6. 新增对 `application.properties` 的断言（`spring.sql.init.mode=never`、无 `schema-locations`、`baseline-on-migrate=true`、`baseline-version=0`、`clean-disabled=true`），防止测试与生产配置漂移；
  7. 去掉 `application.properties` 中多余的空行，保持只改批准的行。
- 未采纳/保留说明：测试硬编码 `127.0.0.1:3306` root 与固定 schema 名（与现有 `RepoPilotApplicationTests` 依赖本机/CI MySQL 的方式一致）；`Files.exists("src/main/resources/...")` 依赖 Maven 以仓库根为工作目录（可接受）。
- 修复后复跑：`Tests run: 699, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS`（`target/scratch/rp102-test-3-review.log`）。

## 10. 未实测项与回滚

- 未实测：本次改动尚未提交推送，未宣称新提交的 GitHub Actions 结果；CI `mysql:8` 空库路径将在推送后由现有 `contextLoads` 验证。Flyway 11.7.2 在 MySQL 8 上尚无本地运行记录（CI 推送后可见）。MySQL 9.0.1 上的版本告警按决定接受。
- 回滚：停止 8083 → 如需回退代码则恢复 `application.properties`/`pom.xml` 并还原 `db/schema.sql` → 真实库本次仅新增 `flyway_schema_history` 表且 V1 为幂等空操作，可 `DROP TABLE flyway_schema_history` 或按备份恢复 `repopilot`；备份文件保留在 `target/scratch/backup/` 未删除。
