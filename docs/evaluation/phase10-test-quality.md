# Phase 10 测试质量验证中心 — 实机验收与评审记录

- 验收日期：2026-12-26
- RepoPilot 基线：`049cb60a24474ab6e5ab58ba24259065d0a2411c`（Phase 9，基线测试 383 个）
- 最终 HEAD：**仍为 `049cb60`**（RepoPilot 仓库未做任何 commit / branch / tag / reset 等 git 写操作）
- 未改动：`src/main/resources/application.properties`、`pom.xml`、全部既有表结构（只新增 `CREATE TABLE IF NOT EXISTS`，无 `ALTER`）、旧 383 个测试源码（零修改兼容）
- 模型纪律：调查与补丁生成只用 `glm-4-flash`，未调用 `glm-4-plus`；`BIGMODEL_API_KEY` 只注入进程环境变量，不落文件、不打印（后端两份日志字面量命中均为 0）
- 技能包纪律：mattpocock `setup` 前期已核对不重复执行；`code-review` **已加载**并完成 Standards / Spec 双轴评审；`diagnosing-bugs` 未加载（各异常均在当轮直接定位根因修复）；`tdd`、`improve-codebase-architecture` 未加载未使用；`cursor/plugins` 未启用

## 1. 范围与不可推翻裁定落实

| 裁定 | 落实情况 |
| --- | --- |
| 全部新增表，不 ALTER 旧表 | `schema.sql` 末尾追加 `test_quality_summary`（`patch_validation_id` UNIQUE + FK `ON DELETE CASCADE`）与 `test_case_result`（FK 只挂 `summary_id` CASCADE），全部 `CREATE TABLE IF NOT EXISTS` |
| 测试结论只认沙箱实际执行，LLM 不参与判定通过 | 仅解析沙箱内 Surefire XML 帧；非 `PASSED`/`TEST_FAILED` 沙箱状态、无帧、解析失败、属性不一致均保守判 `NOT_AVAILABLE` 或 `FAILED`；`glm-4-flash` 只用于生成补丁，不参与结论判定 |
| 覆盖率真实采集才展示，否则 `NOT_AVAILABLE` | 本期未接入 JaCoCo agent 采集，所有记录 `coverage_status='NOT_AVAILABLE'`、`lineCoveragePct=null`、`branchCoveragePct=null`，不估算不伪造 |
| 不新建执行器，扩展现有 Docker 沙箱输出采集 | 沿用 `DockerSandboxRunner` + `SandboxCommandBuilder`，在 `mvn -o … test` 分支（exit 0/14/13）追加 `emit_surefire`，以 base64 帧回传 `target/surefire-reports/TEST-*.xml` |
| 条数与字符有界 | 帧上限 200 文件 / 单文件 128KB / 总原始字节 128KB（超限 `oversize=1` → `TRUNCATED` → 整次 `NOT_AVAILABLE`）；日志采集改为头 128KB + 尾 160KB 双段；明细落库上限 2000（`cases_truncated` 阻断差集），接口内嵌最多 500（`caseListTruncated`）；失败 message ≤1000 字符、detail ≤4000 字符，统一脱敏 |
| 工单 / 验证卡片展示测试质量 | 新增共享组件 `TestQualityPanel.vue`，同时接入调查页沙箱验证卡片与工单详情「补丁审核与交付」候选区；`NOT_AVAILABLE` 只展示原因 Alert，不摆空表；终态先于摘要落库提交时，前端在摘要 `id == null` 时做最多 4 次 × 2.5s 有界静默重试 |

新增 API（只新增 2 个端点，旧 API 签名与语义不变）：

- `GET /api/patch-validations/{validationId}/test-quality`
- `POST /api/patch-validations/{validationId}/test-quality/baseline`（body 可空；`{}` 恢复自动基线）

错误码新增：`TEST_QUALITY_BASELINE_INVALID`（HTTP 409）。

## 2. 环境、夹具变更与新基线数据

### 2.1 运行环境

- OS：Windows 11（26100），Java 17.0.11，Maven wrapper（离线 `-o`）
- Docker Desktop：守护进程 29.7.2（WSL2）；沙箱镜像 `repopilot-sandbox-maven:17`，沙箱参数保持 `--rm`、`--read-only`、tmpfs `/work`、`--network none`
- MySQL 8（本机既有实例）
- 宿主机物理内存约 16GB，Maven 后续统一显式限堆 `MAVEN_OPTS="-Xmx512m"`、`-DargLine="-Xmx512m"`，且不与前端构建并行执行
- 前端：Vue 3 + TS + Vite 6.4.6 + Element Plus（5174 代理 `/api` → 8083）

### 2.2 支付夹具仓库变更（独立仓库新 commit，如实披露）

夹具独立仓库：`target/scratch/phase6-payment-demo`（该目录被 RepoPilot `.gitignore` 忽略，不是 RepoPilot 仓库提交）。

问题背景：原夹具 `pom.xml` 未固定 `maven-resources-plugin` 版本，离线沙箱（`--network none` + `mvn -o`）会在资源插件解析阶段报 `DEPENDENCY_UNAVAILABLE`，无法真实跑到测试阶段；原夹具也没有任何测试用例。

在夹具独立仓库内提交新 commit：

- commit：**`8fb590dfd3fd5d15a20c06b11de1d20dd88898bd`**（短 SHA `8fb590d`，message：`test: pin offline maven plugins and add PayCallbackService tests`）
- 父 commit：`560cb84`（`feat: mall-pay payment demo with callback duplicate-notify bug`，**原 `PayCallbackService` 重复入账 bug 代码未改**）
- 夹具仓库 `git status`：干净（0 行）

夹具 `pom.xml` 完整 diff（`560cb84` → `8fb590d`）：

```diff
--- a/pom.xml
+++ b/pom.xml
@@ -12,4 +12,31 @@
     <maven.compiler.target>17</maven.compiler.target>
     <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
   </properties>
+  <dependencies>
+    <dependency>
+      <groupId>org.junit.jupiter</groupId>
+      <artifactId>junit-jupiter</artifactId>
+      <version>5.12.2</version>
+      <scope>test</scope>
+    </dependency>
+  </dependencies>
+  <build>
+    <plugins>
+      <plugin>
+        <groupId>org.apache.maven.plugins</groupId>
+        <artifactId>maven-resources-plugin</artifactId>
+        <version>3.3.1</version>
+      </plugin>
+      <plugin>
+        <groupId>org.apache.maven.plugins</groupId>
+        <artifactId>maven-compiler-plugin</artifactId>
+        <version>3.14.1</version>
+      </plugin>
+      <plugin>
+        <groupId>org.apache.maven.plugins</groupId>
+        <artifactId>maven-surefire-plugin</artifactId>
+        <version>3.5.4</version>
+      </plugin>
+    </plugins>
+  </build>
 </project>
```

新增 `src/test/java/com/mall/pay/PayCallbackServiceTest.java`（4 个用例）：

| 用例 | 目的与预期 |
| --- | --- |
| `normalNotifyCreditsOnce` | 正常通知入账一次，原 bug 下通过 |
| `rejectsNonPositiveAmount` | 非正金额拒绝，原 bug 下通过 |
| `duplicateNotifyCreditsOnlyOnce` | 同一 `notifyId` 两次通知只入账 100，原 bug 下入账 200 → `FAILED`（`expected: <100> but was: <200>`） |
| `channelMaintenanceWindowSkipped` | `@Disabled` 渠道维护窗口跳过用例，固定为 `SKIPPED`（验证跳过不算失败、不算修复） |

### 2.3 新快照 #12 路径事故与恢复（如实记录）

1. 先向 `repository_snapshot` 插入 `id=12`，但 `workspace_path` 误写为绝对路径 `E:/ai_dmeo/...`，随后 clone 目录。
2. 后端启动时 `StartupRecovery` 按既有规则只识别相对 `workspace_path`，将该目录判为孤立工作区并清理，索引 job #13 报 `INDEX_FAILED 工作区路径包含非法字符`。
3. 修复：重新 clone 到 `workspace/snapshots/eb3ce09c-701b-4a07-b8b4-d23444710ecf` 并 checkout `8fb590d`；仅 UPDATE 我们本轮新建的 `id=12` 行，`workspace_path` 改为相对路径 `snapshots/eb3ce09c-701b-4a07-b8b4-d23444710ecf`。
4. 调用 `POST /api/snapshots/12/index` → job #14 `SUCCESS`（`totalFiles=6`、`parsed=4`、`skipped=2`、`symbolCount=17`、`callEdgeCount=24`）。

### 2.4 新工单与补丁来源（工单 1 不动，`manual-*` 绝不冒充模型）

- 新工单 **id=3**（绑定新快照 #12）：真实调用 `glm-4-flash` 调查任务 **id=50**（状态 `CONCLUDED`），经正式 G1 `confirm-root-cause` 确认后进入 `FIXING`（`lock=3`）。
- 旧工单 **id=1** 保持 Phase 9 末态 **`FIXING` / `lock=4`**（快照 #11），全程未动；工单 id=2 保持既有 `OPEN` / `lock=2`。
- 补丁建议（`investigation_task_id=50`）共 5 个版本，来源如下：

| patch version | patch_suggestion.id | `model_name`（来源标记） | 改动内容 |
| --- | --- | --- | --- |
| v1 | 8 | `baseline-manual`（人工基线补丁，非模型） | 只改 README 基线占位，不触碰业务逻辑，用于观察原始 bug 测试失败 |
| v2 | 9 | `manual-test-construct`（人工构造失败） | 把重复通知返回值 `"DUPLICATED_NOTIFY"` 改成 `"SUCCESS"`，制造新增失败 |
| v3 | 10 | `manual-fixture-construct`（人工修复夹具） | 用 `ConcurrentHashMap.newKeySet()` 记录 `processedNotifyIds` 真实修复幂等，重复返回 `DUPLICATE_IGNORED` |
| v4 | 11 | `manual-compile-construct`（人工编译失败） | 调用不存在的方法 `isIdempotentKeyValid(notifyId)`，验证编译失败 `NOT_AVAILABLE` |
| v5 | 12 | **`glm-4-flash`（真实模型生成）** | 正式 `POST /api/investigations/50/patch` 生成（耗时 2969ms），调用幻觉方法 `accountService.isCreditProcessed(notifyId)` |

说明：

- v1–v4 的 diff 均在快照目录内临时编辑后 `git diff` 生成，再 `git checkout` 还原，保证 unified diff 上下文精确；仅向 `patch_suggestion` 写入补丁文本，`model_name` 明确写 `manual-*` / `baseline-manual` 明示来源，**绝不冒充模型产出**。
- 全部 5 个版本的沙箱验证**没有手工插库**，全部调用正式 `POST /api/investigations/50/patch/validate?version=N`（`PatchController#validate` 按任务 id + version 启动，HTTP 202 `ACCEPTED`，随后轮询 `patch_validation` 终态；脚本见 `target/scratch/p10-validate.mjs`）走线上 `PatchValidationService` → Docker 沙箱管线真实执行。
- v5 由正式补丁生成 API 真实调用 `glm-4-flash` 产出，再由同一沙箱 API 验证。

## 3. 实机原始结果

### 3.1 沙箱验证 + 测试质量总表

数据来源：`target/scratch/p10-v{1..5}-validation.json`、`p10-v{1..5}-test-quality.json`（均 HTTP 200，`code=OK`），原始字段键名以响应为准（`caseDurationMs`、`lineCoveragePct`）。

| 场景 | 补丁（来源） | validation id | 沙箱状态 / exit / 耗时 | `reportStatus` / `testVerdict` | 总 / 通过 / 失败 / 错误 / 跳过 | 用例耗时 `caseDurationMs` | 覆盖率 | 基线 `baselineValidationId` / `compareStatus` | 新增 / 修复 / 未变失败 | `reasonCode` |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| V-base | v1 id=8（`baseline-manual`） | **14** | `TEST_FAILED` / 14 / 29985ms | `AVAILABLE` / `FAILED` | 4 / 2 / 1 / 0 / 1 | 116ms（1 文件） | `NOT_AVAILABLE`（null） | `null` / `NOT_COMPARED` | `null` / `null` / `null`（无更早版本） | null |
| V-fail | v2 id=9（`manual-test-construct`） | **15** | `TEST_FAILED` / 14 / 27120ms | `AVAILABLE` / `FAILED` | 4 / 1 / 2 / 0 / 1 | 124ms（1 文件） | `NOT_AVAILABLE`（null） | **14** / `COMPARED` | **1 / 0 / 1** | null |
| V-fix | v3 id=10（`manual-fixture-construct`） | **16** | **`PASSED` / 0 / 29702ms** | `AVAILABLE` / **`PASSED`** | 4 / 3 / 0 / 0 / 1 | 187ms（1 文件） | `NOT_AVAILABLE`（null） | **15** / `COMPARED` | **0 / 2 / 0** | null |
| 编译失败 | v4 id=11（`manual-compile-construct`） | **17** | `COMPILE_FAILED` / 12 / 10623ms | **`NOT_AVAILABLE` / `NOT_AVAILABLE`** | **`null` / `null` / `null` / `null` / `null`** | null | `NOT_AVAILABLE`（null） | 16（记录但不差集）/ `NOT_COMPARED` | `null` / `null` / `null` | **`NOT_EXECUTED`** |
| V-llm | v5 id=12（**真实 `glm-4-flash`**） | **18** | `COMPILE_FAILED` / 12 / 8926ms | **`NOT_AVAILABLE` / `NOT_AVAILABLE`** | **`null` / `null` / `null` / `null` / `null`** | null | `NOT_AVAILABLE`（null） | 17（记录但不差集）/ `NOT_COMPARED` | `null` / `null` / `null` | **`NOT_EXECUTED`** |

`NOT_EXECUTED` 原因文案（vid 17、18 一致）：

> `测试未正常完成（验证状态：COMPILE_FAILED，退出码 12），不作测试通过/失败判定`

### 3.2 逐用例状态与 `compareTag` 对账（跳过不算修复）

`compareTag` 口径：`FIXED_FAILURE`（基线 `FAILED`/`ERROR` → 本次 `PASSED`）、`NEW_FAILURE`（基线通过/不存在 → 本次 `FAILED`/`ERROR`）、`UNCHANGED_FAILURE`（基线失败/错误 → 本次失败/错误）、`NONE`（其余，含本次 `SKIPPED` 与本次通过且非修复）。匹配键：`SHA-256(classname + '\0' + testName)`。

**V-base（vid=14，自动基线无更早补丁版本，`compareStatus=NOT_COMPARED`）**

| `classname.testName` | `status` | 耗时 | `compareTag` | `failureMessage` |
| --- | --- | --- | --- | --- |
| `…PayCallbackServiceTest.duplicateNotifyCreditsOnlyOnce` | `FAILED` | 107ms | `NONE` | `duplicate notifyId must only credit once ==> expected: <100> but was: <200>` |
| `…PayCallbackServiceTest.normalNotifyCreditsOnce` | `PASSED` | 3ms | `NONE` | null |
| `…PayCallbackServiceTest.channelMaintenanceWindowSkipped` | `SKIPPED` | 0ms | `NONE` | null |
| `…PayCallbackServiceTest.rejectsNonPositiveAmount` | `PASSED` | 6ms | `NONE` | null |

**V-fail（vid=15，自动基线 #14，`COMPARED`，new=1 / fixed=0 / unchanged=1）**

| `testName` | `status` | 耗时 | `compareTag` | `failureMessage` |
| --- | --- | --- | --- | --- |
| `duplicateNotifyCreditsOnlyOnce` | `FAILED` | 108ms | `UNCHANGED_FAILURE` | `duplicate notifyId must only credit once ==> expected: <100> but was: <200>` |
| `normalNotifyCreditsOnce` | `FAILED` | 4ms | **`NEW_FAILURE`** | `expected: <SUCCESS> but was: <DUPLICATED_NOTIFY>` |
| `channelMaintenanceWindowSkipped` | `SKIPPED` | 0ms | `NONE`（跳过不计修复/新增） | null |
| `rejectsNonPositiveAmount` | `PASSED` | 12ms | `NONE` | null |

**V-fix（vid=16，自动基线 #15，`COMPARED`，new=0 / fixed=2 / unchanged=0）**

| `testName` | `status` | 耗时 | `compareTag` |
| --- | --- | --- | --- |
| `duplicateNotifyCreditsOnlyOnce` | `PASSED` | 110ms | **`FIXED_FAILURE`** |
| `normalNotifyCreditsOnce` | `PASSED` | 9ms | **`FIXED_FAILURE`** |
| `channelMaintenanceWindowSkipped` | `SKIPPED` | 0ms | `NONE` |
| `rejectsNonPositiveAmount` | `PASSED` | 68ms | `NONE` |

数据库直查 `TAG` 分组（`p10-db-verify.log`）与上述 summary 计数完全一致：vid=14 `tag=NONE cnt=4`；vid=15 `NEW_FAILURE=1, UNCHANGED_FAILURE=1, NONE=2`；vid=16 `FIXED_FAILURE=2, NONE=2`。

### 3.3 基线规则与历史验证边界实测

原始响应存于 `target/scratch/p10-baseline-and-history.json`：

| 操作 | HTTP / code | 实测结果 |
| --- | --- | --- |
| vid=16 显式指定基线 `{"baselineValidationId": 14}` | 200 `OK` | 基线变为 #14，差集重算：`new=0, fixed=1, same=0`（`duplicateNotifyCreditsOnlyOnce` 仍 `FIXED_FAILURE`；`normalNotifyCreditsOnce` 在 #14 中本就 PASSED → 变 `NONE`），同事务删旧明细写回 |
| vid=16 传 `{}` 恢复自动基线 | 200 `OK` | 恢复基线 #15，`new=0, fixed=2, same=0`，两条原失败用例均回到 `FIXED_FAILURE` |
| vid=16 指定跨快照基线 #12（快照 #11） | **409 `TEST_QUALITY_BASELINE_INVALID`** | `基线验证与当前验证不属于同一快照，无法保证代码与测试基线可比`；失败后 vid=16 原基线 #15 保持不变（未被污染） |
| vid=16 指定不存在基线 `999999` | **404 `PATCH_VALIDATION_NOT_FOUND`** | `基线验证不存在：999999` |
| 查询不存在验证 `999999` 测试质量 | **404 `PATCH_VALIDATION_NOT_FOUND`** | `沙箱验证不存在：999999` |
| 历史验证 **#12** 查询（Phase 9 旧记录，状态 `DEPENDENCY_UNAVAILABLE`） | 200 `OK` | `id=null`、`reportStatus=NOT_AVAILABLE`、`testVerdict=NOT_AVAILABLE`、`reasonCode=SUMMARY_MISSING`、计数与耗时全 `null`、`coverageStatus=NOT_AVAILABLE`、`compareStatus=NOT_COMPARED`、`cases=[]`（合成视图，不回放日志估算） |
| 历史验证 **#13** 查询（同上） | 200 `OK` | 同 #12，全 `NOT_AVAILABLE`、计数 `null` |

历史验证原因文案：

> `尚无可用测试质量摘要（验证未生成 Surefire 采集结果或已中断），不作为通过`

### 3.4 评审修复后新 jar 实机冒烟

评审修复后重新执行全量测试与打包，并用新打出的 jar 启动后端实测（原始响应：`target/scratch/p10-postreview-smoke.json`）：

| 请求 | HTTP / code | 结果 |
| --- | --- | --- |
| `GET /api/patch-validations/16/test-quality` | 200 `OK` | `AVAILABLE` / `PASSED` / `PASSED`，base=15，`new=0 fixed=2 same=0` |
| `POST …/16/test-quality/baseline` body `{}` | 200 `OK` | 走新 SQL `findLatestTerminalByPatchId` 在真实 MySQL 重算成功：`base=15, new=0, fixed=2, same=0` |
| `POST …/16/test-quality/baseline` body `{"baselineValidationId": 0}` | **400 `INVALID_PARAMETER`** | `参数 baselineValidationId 必须 >= 1` |
| `POST …/17/test-quality/baseline` body `{"baselineValidationId": 999999}`（当前为 `NOT_AVAILABLE` 且显式基线不存在） | **404 `PATCH_VALIDATION_NOT_FOUND`** | 先校验显式基线存在性，再判当前摘要是否可用，错误码优先级符合预期 |

### 3.5 数据库与诚实口径说明

数据库直查（`target/scratch/p10-db-verify.log`）：

- `test_quality_summary` 共 **5 行**（vid 14–18）；`test_case_result` 共 **12 行**（仅 3 笔 `AVAILABLE` × 4 用例）。
- `BAD_NA_ROWS=0`：所有 `NOT_AVAILABLE` 摘要行计数均为 `NULL`（不是 0）、`testVerdict='NOT_AVAILABLE'`、`coverage_status='NOT_AVAILABLE'`。
- 工单 1 `FIXING lock=4` 未动；工单 3 `FIXING lock=3` 且 `TICKET3_REVIEWS=0`（未触发 G2 审核、未改变 G2/G3 规则）。

诚实口径（不夸大实测覆盖）：

1. **`AVAILABLE` 用例级报告与差集结果来自走同一未改沙箱管线的 `manual-*` 构造补丁**。真实 `glm-4-flash`（v5）本轮生成的补丁调用了不存在的 `accountService.isCreditProcessed(notifyId)`（与 Phase 9 模型幻觉方法名情况一致），沙箱在 `mvn -o compile` 阶段以退出码 12 失败（`COMPILE_FAILED`），因此其测试质量如实判为 **`NOT_AVAILABLE`（`NOT_EXECUTED`）**，没有为了凑“模型补丁跑出测试报告”而放宽编译失败口径或伪造结果。
2. 历史验证 #12/#13 未执行 Surefire 采集，查询返回 `SUMMARY_MISSING` 合成视图，**不回放旧日志估算用例数**。
3. `manual-*` 与 `baseline-manual` 只写入 `patch_suggestion` 并以模型名前缀明示人工构造来源；`patch_validation` 全部由正式沙箱 API 真实跑出。

## 4. 自动化测试、打包与前端构建（评审修复后最终结果）

### 4.1 后端全量测试 `./mvnw -o test`（限堆 `-Xmx512m`）

命令：`MAVEN_OPTS="-Xmx512m" ./mvnw -o test -DargLine="-Xmx512m"`（完整日志：`target/scratch/mvn-test-phase10.log`，时间 `2026-12-26T13:58:06+08:00`）。

原始关键输出：

```text
[INFO] Running com.lin.repopilot.controller.TestQualityControllerTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.226 s -- in com.lin.repopilot.controller.TestQualityControllerTest
[INFO] Tests run: 16, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.554 s -- in com.lin.repopilot.service.PatchValidationServiceTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.030 s -- in com.lin.repopilot.service.SandboxCommandBuilderTest
[INFO] Tests run: 9, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.072 s -- in com.lin.repopilot.service.SurefireFrameCodecTest
[INFO] Tests run: 10, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.067 s -- in com.lin.repopilot.service.SurefireReportParserTest
[INFO] Tests run: 19, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.284 s -- in com.lin.repopilot.service.TestQualityServiceTest
...
[INFO] Results:
[INFO]
[INFO] Tests run: 431, Failures: 0, Errors: 0, Skipped: 0
[INFO]
[INFO] ------------------------------------------------------------------------
[INFO] BUILD SUCCESS
[INFO] ------------------------------------------------------------------------
[INFO] Total time:  39.905 s
[INFO] Finished at: 2026-12-26T13:58:06+08:00
[INFO] ------------------------------------------------------------------------
```

独立复核 `target/surefire-reports/TEST-*.xml`：**52 个测试类 XML，汇总 `[tests=431, failures=0, errors=0, skipped=0]`**。

测试构成对账：

- 基线 383 个测试源码 **零修改**（`git diff` 中旧测试文件仅有追加式修改：`SandboxCommandBuilderTest` +2 用例（3→5）、`PatchValidationServiceTest` +3 用例（13→16），原有用例方法与断言未删改）。
- 新增 48 个测试：`SurefireFrameCodecTest` 9 + `SurefireReportParserTest` 10 + `TestQualityServiceTest` 19 + `TestQualityControllerTest` 5 + `SandboxCommandBuilderTest` 新增 2 + `PatchValidationServiceTest` 新增 3 = 48；383 + 48 = **431**。
- 覆盖点：base64 帧闭合/未闭合剥离、帧边界与超限 `oversize`、日志头尾保留标记、XML XXE 防护（禁 DOCTYPE/外部实体）、四态解析、失败摘要脱敏与截断、属性与明细不一致 `attributesMismatch` 保守判 `FAILED`、非测试执行状态 `NOT_EXECUTED`、无报告 `NO_REPORT`、计数 `NULL` 口径、`ALL_SKIPPED`、自动基线只取最大低版本且**不回退更老版本**（`never()` 验证不查次老版本）、运行中验证不作为基线（`findLatestTerminalByPatchId` 排除 `PENDING`/`RUNNING`）、显式基线 400/404/409 优先级与跨快照拒绝、失败请求不污染旧对比、旧 11 参构造器与 `StartupRecovery` 兼容。

### 4.2 后端打包 `./mvnw -o -DskipTests package`（日志：`target/scratch/mvn-package-phase10.log`）

实际文件尾部原文（Python 直接读日志生成，无手工转抄）：

```text
[INFO] Tests are skipped.
[INFO] 
[INFO] --- jar:3.4.2:jar (default-jar) @ repopilot ---
[INFO] Building jar: E:\ai_dmeo\RepoPilot\target\repopilot-0.0.1-SNAPSHOT.jar
[INFO] 
[INFO] --- spring-boot:3.5.7:repackage (repackage) @ repopilot ---
[INFO] Replacing main artifact E:\ai_dmeo\RepoPilot\target\repopilot-0.0.1-SNAPSHOT.jar with repackaged archive, adding nested dependencies in BOOT-INF/.
[INFO] The original artifact has been renamed to E:\ai_dmeo\RepoPilot\target\repopilot-0.0.1-SNAPSHOT.jar.original
[INFO] ------------------------------------------------------------------------
[INFO] BUILD SUCCESS
[INFO] ------------------------------------------------------------------------
[INFO] Total time:  10.191 s
[INFO] Finished at: 2026-12-26T13:58:33+08:00
[INFO] ------------------------------------------------------------------------
```

### 4.3 前端构建 `npm run build`（目录 `frontend/`，日志：`target/scratch/frontend-build-phase10.log`）

```text
vite v6.4.6 building for production...
transforming...
✓ 1664 modules transformed.
rendering chunks...
computing gzip size...
dist/index.html                     0.40 kB │ gzip:   0.27 kB
dist/assets/index-R4rgs9hW.css    377.31 kB │ gzip:  51.03 kB
dist/assets/index-BwfeZQE6.js   1,250.95 kB │ gzip: 398.02 kB

(!) Some chunks are larger than 500 kB after minification. Consider:
- Using dynamic import() to code-split the application
- Use build.rollupOptions.output.manualChunks to improve chunking: https://rollupjs.org/configuration-options/#output-manualchunks
- Adjust chunk size limit for this warning via build.chunkSizeWarningLimit.
✓ built in 23.55s
```

构建通过；仅有既有的 chunk >500KB 体积提示，无 TS/Vite 错误。

## 5. 截图清单（38–42，已逐张 ViewImage 人工核对）

| 编号 | 文件路径 | 字节数 | 页面与核对要点 |
| --- | --- | --- | --- |
| 38 | `docs/screenshots/38-test-quality-new-failure.png` | 89,101 B | 调查页 v2 验证 **#15**（`TEST_FAILED`）：`AVAILABLE` / `测试未通过（FAILED）`，总数 4、通过 1、失败 2、跳过 1；基线 **#14** `COMPARED`，**新增失败 1 / 修复失败 0 / 持续失败 1**；`normalNotifyCreditsOnce` 显示「新增失败」、重复通知用例「持续失败」并展示 `expected: <SUCCESS> but was: <DUPLICATED_NOTIFY>`，跳过用例显示跳过且无修复标签；所有 el-tag 文字完整绘制 |
| 39 | `docs/screenshots/39-test-quality-fixed-baseline.png` | 179,666 B | 调查页 v3 验证 **#16**（`PASSED`）：`AVAILABLE` / `测试通过（PASSED）`，通过 3、失败 0、跳过 1；基线 **#15**，**修复失败 2**；两条修复用例标签均为「修复失败」，跳过用例不标修复；覆盖率明确显示 `NOT_AVAILABLE`；所有标签完整绘制 |
| 40 | `docs/screenshots/40-ticket-patch-review-test-quality.png` | 116,875 B | 新工单 3「补丁审核与交付」卡片：候选 #12 v5 `glm-4-flash` `READY` + 验证 **#18** `COMPILE_FAILED`；内嵌测试质量 `NOT_AVAILABLE` / `无法判定（NOT_AVAILABLE）`、计数显示 `-`、原因 Alert 明示 `NOT_EXECUTED`（编译失败不作测试判定）、**DOM 中测试用例 `<table>` 数为 0（不摆空表）**；下方 G2 批准/返工按钮按原规则禁用，G2 规则未改 |
| 41 | `docs/screenshots/41-test-quality-not-available.png` | 181,903 B | 调查页 v4 验证 **#17**（`COMPILE_FAILED`）：`NOT_AVAILABLE` + 计数 `-` + 原因 Alert + **0 个用例表**，覆盖率 `NOT_AVAILABLE` 不估算 |
| 42 | `docs/screenshots/42-test-quality-baseline-invalid.png` | 67,785 B | v3 面板输入基线 `12` 点击「应用基线对比」→ 内联红 Alert 显示 `基线对比失败：TEST_QUALITY_BASELINE_INVALID - 基线验证与当前验证不属于同一快照…`；原基线仍为 **#15**、修复失败 **2** 保持不变（已通过 API 复核 DB 未被污染） |

截图技术备注：CDP `clip`/`captureBeyondViewport` 或 `window.scrollTo` 后的部分截图会出现 Element Plus `.el-tag` 文字在 DOM 中存在但未绘制的现象。最终方案为滚动定位后点击面板「刷新测试质量」（或对 `.el-tag` 强制 `translateZ(0)` 图层重绘）后不再滚动、使用无 `clip` 的标准视口 `Page.captureScreenshot`，38–42 均已逐张打开人工核对标签完整、数字正确。

## 6. `git status` / `git diff --stat` 与仓库边界

- RepoPilot `HEAD`：`049cb60a24474ab6e5ab58ba24259065d0a2411c`（未做任何 git 写操作）。
- `application.properties`、`pom.xml`：**零改动**。
- 旧测试文件仅 `SandboxCommandBuilderTest.java`（+29 行）与 `PatchValidationServiceTest.java`（+42 行）追加新 `@Test` 方法及对应 import，未修改旧用例。
- `schema.sql` 仅末尾追加 59 行（两张新表 `CREATE TABLE IF NOT EXISTS` 与注释），无 `ALTER`、无 `DROP`。
- 最终跟踪文件改动统计（`git diff --stat`，写入本评估文档前复核值）：

```text
 README.md                                          | 90 +++++++++++++++++++---
 frontend/src/api/types.ts                          | 51 ++++++++++++
 frontend/src/views/Investigation.vue               |  7 ++
 frontend/src/views/TicketDetail.vue                |  8 ++
 .../java/com/lin/repopilot/common/ErrorCode.java   |  1 +
 .../repopilot/mapper/PatchValidationMapper.java    |  4 +
 .../lin/repopilot/service/DockerSandboxRunner.java | 77 +++++++++++++++---
 .../repopilot/service/PatchValidationService.java  | 28 +++++--
 .../repopilot/service/SandboxCommandBuilder.java   | 48 +++++++++++-
 .../repopilot/service/SandboxRunResult.java        | 15 +++-
 src/main/resources/db/schema.sql                   | 59 ++++++++++++++
 .../service/PatchValidationServiceTest.java        | 42 ++++++++++
 .../service/SandboxCommandBuilderTest.java         | 29 +++++++
 13 files changed, 426 insertions(+), 33 deletions(-)
```

- 未跟踪文件（`??`，共 **25 个**，不含任何 `target/` 或 `.workbuddy/` 产物）：**19 个源码/测试文件**（16 个 Java + 3 个前端 TS/Vue）+ **5 张 PNG 截图** + **1 份 Markdown 评估文档** `docs/evaluation/phase10-test-quality.md` = 25 个。根目录无 `hs_err*` / `replay*` 文件。

## 7. clean 损失与 JVM 崩溃记录（如实更正）

1. **`./mvnw -o clean test` 的清理范围与日志自删**
   - 2026-12-25 23:52 前后执行 `./mvnw -o clean test`，并将输出重定向到 `target/scratch/mvn-test-phase10.log`。Maven `clean` 先清空整个 `target/`，把刚打开重定向的日志文件一并删除，导致后续构建链路中断。
   - **实际损失范围**：仅限 `target/` 下 Maven 编译/打包产物（`classes/`、`test-classes/`、`repopilot-*.jar`、`surefire-reports/`）以及当时写入 `target/scratch/` 内被 `clean` 删掉的当次重定向日志。
   - **重要更正（不假装还在，也不误报全丢）**：此前口头反馈称「`target/scratch` 历史实机脚本与日志全丢」。次日实际核查 `target/scratch` **并未整体丢失**：当时目录内已有 368 项，`phase6-payment-demo` 夹具仓库、66 个 `p9-*` 文件、`phase9-demo.mjs`、`p9-postreject.mjs`、`cdp-shot2.mjs` 等历史文件均完整存在；截至本报告写入前，顶层条目已达 427 个（含本次新增 Phase 10 证据）。被清理后丢失的构建产物、`surefire-reports` 与 jar 已通过后续测试和打包重新生成。
2. **JVM 崩溃 `hs_err_pid42220.log` 原因与处理**
   - 同晚 23:52 根目录出现 `hs_err_pid42220.log`（64,394 B）与 `replay_pid42220.log`（498,554 B）。
   - 崩溃文件头部明确写明：**Native memory allocation (malloc) failed to allocate 1718096 bytes for Chunk::new**（`Out of Memory Error (arena.cpp:189)`，宿主物理内存 16159M，当时可用物理内存仅剩约 654M）。发生场景是 Maven 定向测试与前端构建并行占用内存，属于**宿主机物理/原生内存耗尽的 native OOM**，不是 Java 业务代码逻辑错误或 Surefire 解析器缺陷。
   - 处理：两份文件已移入 gitignored 的 `target/scratch/crash-evidence/`（`git check-ignore` 命中 `.gitignore:2:target/`），**根目录已无 `hs_err*`/`replay*`，不会进入提交**。
   - 防范：后续所有 Maven 命令均显式限制堆内存 `MAVEN_OPTS="-Xmx512m" -DargLine="-Xmx512m"`，且不再与 `npm run build` 并行执行，之后全量测试与打包均稳定通过。
3. **评审前一次 `ALL_EXIT=1` 的真实原因**
   - `mvn-test-phase10-final.log` 中测试本身为 `429/429` `BUILD SUCCESS`（评审修复前数量），但同一命令串联的 `package` 因后端进程正在运行、Windows 锁定 `target/repopilot-0.0.1-SNAPSHOT.jar`，Spring Boot `repackage` 重命名 `.original` 失败（`Unable to rename`）导致尾部 `ALL_EXIT=1`。
   - 停掉后端进程释放 jar 文件锁后重新打包已通过（`PKG_EXIT=0`），评审修复后又完整重跑了 431/431 与 `package`（13:58，均 `BUILD SUCCESS`）。

## 8. `code-review` 双轴评审结论与处置

- 评审方式：加载 `code-review` skill，以固定基线 `049cb60`、规格文件 `target/scratch/phase10-spec.md` 为输入，并行两个只读评审子代理分别执行 **Standards**（编码规范/仓库约束）与 **Spec**（规格符合度）两轴评审，结论均为 **PASS WITH FIXES**（无阻断合并的架构性反对意见，下列问题已全部处置并复测）。

### 8.1 Standards 轴

- **Hard 1：README 未同步 Phase 10** → 已修复。`README.md` 已同步总述、目录结构、「测试质量验证中心（第 10 期）」专章、两表说明与外键规则、2 个 API 契约、`TEST_QUALITY_BASELINE_INVALID` 错误码、安全基线第 21 条、已知限制、测试清单与 `431/431` 结果、截图 38–42 清单（UTF-8 无乱码已验证）。
- **Hard 2：沙箱硬超时分支未剥离 Surefire 帧** → 已修复。`DockerSandboxRunner` 正常完成与硬超时分支均调用 `SurefireFrameCodec.extract(...)`，保证入库 `log_text` 不含 base64 帧且帧数据可解析。
- **Judgement 处置**：
  - 已删死常量 `DockerSandboxRunner.MAX_CAPTURED_BYTES`、未使用的 `TestCaseResultMapper.findByValidationId` 与 `TestQualitySummaryMapper.findById`。
  - 已修前端切换 `validationId` 时 `data` / `baselineInput` / `baselineBusy` 残留，避免旧验证数据短暂串到新卡片。
  - 已修 `summary == null` 时调用基线更新错误码统一为 `TEST_QUALITY_BASELINE_INVALID(409)`；`baselineValidationId < 1` 报 `400 INVALID_PARAMETER`；显式基线校验顺序调整为：先查基线存在性（404）/合法性（409），再判当前摘要可用性，与 API 契约一致。
  - 保留项（记录理由）：`PatchValidationService` 的 setter 注入 `TestQualityService` 是按确认清单保留旧 11 参构造器兼容既有测试与调用方所必需；双重 try/catch 隔离是确保测试质量写库失败绝不影响 `patch_validation` 主状态落库的防御设计；`caseKeyHash` 用 Map 合并同名用例属可接受折中（Surefire 参数化测试默认带 `[index]` 用例名后缀区分）。

### 8.2 Spec 轴

- **尾缓冲规格 160KB 写成了 192KB** → 已将 `TAIL_COLLECT_BYTES` 改为 `160 * 1024`，与规格一致。
- **属性与明细不一致仍可能判 `PASSED`** → 已修复并补测：`buildDraft` 在 `attributesMismatch` 为真且其余条件看似通过时保守判 `FAILED` 并追加 `parseNote`（宁判未通过不作通过判定），新增 `attributeMismatchConservativelyMarksVerdictFailedEvenWhenSandboxPassed` 测试。
- **自动基线回退更老版本 / 含运行中验证** → 已修复：`resolveAutoBaseline` 先 `earlier.isEmpty()` 守卫，只取同任务严格 `version < 当前版本` 中**最大低版本**（不回退更老版本），再调用新增 `findLatestTerminalByPatchId`（SQL `status NOT IN ('PENDING','RUNNING') ORDER BY id DESC LIMIT 1`）取该版本最新终态验证；补测试 `autoBaselineDoesNotFallbackWhenNewestLowerVersionHasNoTerminalValidation` 用 `verify(..., never())` 验证不查次老版本。
- **显式基线 404 校验排在 `summary==null` 之后** → 已调整校验顺序（实测见 §3.4 的 `post17MissingBase` 返回 404 而非 409）。
- **超时 `log_text` 未剥离帧** → 同 Standards Hard 2，已修复。
- **验证终态先提交、`test_quality_summary` 后落库，前端停在 `SUMMARY_MISSING` 不刷新** → 已修复：`TestQualityPanel.vue` 在 `id == null`（合成视图）时安排最多 4 次、间隔 2.5s 的静默重试（拿到真实摘要 `id != null` 立即停止并清零计数），`validationId` 变化与 `onBeforeUnmount` 均清理定时器，无泄漏与无限轮询。
- **Missing：README / 评估文档 / 工作日志** → README 已同步；本评估文档已创建；工作日志已追加至 `.workbuddy/memory/2026-12-26.md`（该目录在 `.gitignore` 第 41 行忽略，不污染 git status）。
- **Scope creep 检查**：无。未改 G2/G3 状态机规则、未改旧 API DTO、未改 `application.properties`、未改根 `pom.xml`、未 ALTER 旧表。

## 9. 未实测项单列（绝不标通过）

以下项目**本轮未做实机触发验证**，仅代码逻辑实现或单元测试覆盖（若有），如实列为未实测：

1. **JaCoCo 真实覆盖率数值采集与展示**：本期未接入覆盖率 agent，实机全部为 `coverageStatus=NOT_AVAILABLE`；`lineCoveragePct`/`branchCoveragePct` 非空时的前端数值展示与单测未做实机验证。
2. **Surefire `<error>`（测试错误态）用例实机触发**：实机覆盖了 `PASSED`/`FAILED`/`SKIPPED`；`ERROR` 状态解析有单测覆盖，但沙箱实机未跑出 `<error>` 用例，`ERROR` 映射到差集失败侧的实机端到端未实测。
3. **`ALL_SKIPPED` 测试结论实机触发**：4 个用例中始终有 1 个未跳过用例，未构造「全部用例都被跳过」的沙箱实机场景。
4. **`TRUNCATED` / `oversize` 实机触发**：超 200 文件、单文件超 128KB、总 XML 原始字节超 128KB，以及日志超过头 128KB + 尾 160KB 触发截断标记的**沙箱实机大规模输出**未实机触发（编解码器与 collector 阈值有单元测试覆盖）。
5. **明细截断实机触发**：`cases_truncated`（落库 >2000 条并阻断差集）与 `caseListTruncated`（接口返回 >500 条）未用 2000+ 用例实机触发。
6. **多实例并发 / 高并发压测**：单后端实例串行触发验证与基线更新；多实例并发写同一验证基线未压测。
7. **G2 批准 → 交付成功路径**：本期明确不改 G2/G3 规则，新工单 3 最新候选 v5 为 `COMPILE_FAILED`，`TICKET3_REVIEWS=0`，未走 G2 批准或交付成功；仅核对既有 G2 拦截逻辑不受影响（全量 431 测试中 G2/G3 旧用例全过）。
8. **后端运行中重启导致验证中断后的恢复实机**：Phase 10 新增 `StartupRecovery` 零改动，未专门为了制造「运行中验证进程被重启打断」而重启后端做自然中断恢复实测（合成视图 `VALIDATION_RUNNING`/`SUMMARY_MISSING` 有单测覆盖）。

## 10. 收尾核验记录（全部实测通过）

- 后台任务：本会话启动的后端（评审前/评审后两次）、Vite dev server、CDP Chrome 均已通过任务停止（TaskStop）终止，无残留后台任务。
- 端口复核：`netstat -ano` 检查 **8083、5174、9223 均无 LISTENING**。
- Docker 沙箱残留：`docker ps -a --filter label=repopilot.sandbox=true` 计数 **0**，`docker ps -a --filter name=repopilot-sbx` 计数 **0**。（Docker Desktop 守护进程本身属于宿主机常驻软件，仍在运行属正常，非沙箱残留容器。）
- 工作区干净：快照 #11（`snapshots/...` 对应工单 1）与快照 #12（`workspace/snapshots/eb3ce09c-701b-4a07-b8b4-d23444710ecf`）`git status --porcelain` 均为 **0 行**；夹具仓库 `target/scratch/phase6-payment-demo` `git status` **0 行**。
- 日志安全：两份后端运行日志（评审前 `backend-phase10.log` 与评审后 `backend-phase10-postreview.log`）中 `BIGMODEL_API_KEY` 字面量命中 **0**、`glm-4-plus` 命中 **0**。
- 崩溃文件：根目录无 `hs_err*`/`replay*`，两份历史崩溃文件在 gitignored 的 `target/scratch/crash-evidence/`。
