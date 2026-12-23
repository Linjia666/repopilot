# 评测汇总（runId: 20261223-134536）

- 生成时间：2026-12-23T13:59:39+08:00；运行时间：2026-12-23T13:45:36+08:00 → 2026-12-23T13:48:14+08:00
- 配置校验：ok=True，modelName=glm-4-plus，maxSteps=14，maxDurationSeconds=120
- 批次：aborted=False，abortReason=None

## 逐题结果

| 题号 | 快照 | taskId | 任务状态 | 收敛 | 证据命中 | 语义档 | 要点覆盖 | 综合通过 | 失败分类 |
|---|---|---|---|---|---|---|---|---|---|
| Q01 | #6 | 32 | BUDGET_EXCEEDED | 否 | 否 | NO_REPORT | 0/4 | 否 | 预算耗尽 |
| Q02 | #4 | 33 | CONCLUDED | 是 | 是 | WRONG | 0/5 | 否 | 读了没读懂 |
| Q03 | #4 | 34 | BUDGET_EXCEEDED | 否 | 否 | NO_REPORT | 0/5 | 否 | 预算耗尽 |
| Q04 | #6 | 35 | BUDGET_EXCEEDED | 否 | 否 | NO_REPORT | 0/5 | 否 | 预算耗尽 |
| Q05 | #4 | 36 | CONCLUDED | 是 | 是 | PARTIAL | 2/5 | 否 | 读了没读懂 |
| Q06 | #1 | 37 | BUDGET_EXCEEDED | 否 | 否 | NO_REPORT | 0/5 | 否 | 预算耗尽 |
| Q07 | #6 | 38 | BUDGET_EXCEEDED | 否 | 否 | NO_REPORT | 0/5 | 否 | 预算耗尽 |
| Q08 | #4 | 39 | FAILED | 否 | 否 | NO_REPORT | 0/5 | 否 | 其他失败 |
| Q09 | #4 | 40 | FAILED | 否 | 否 | NO_REPORT | 0/5 | 否 | 其他失败 |
| Q10 | #6 | 41 | FAILED | 否 | 否 | NO_REPORT | 0/6 | 否 | 其他失败 |

## 汇总指标（含计算过程）

| 指标 | 计算式 | 分子 | 分母 | 数值 |
|---|---|---|---|---|
| 收敛率 | CONCLUDED 题数 / 总题数 | 2 | 10 | 20.0% |
| 全对率（总题数） | FULL 题数 / 总题数 | 0 | 10 | 0.0% |
| 全对率（CONCLUDED） | FULL 题数 / CONCLUDED 题数 | 0 | 2 | 0.0% |
| 证据命中率（总题数） | 证据命中题数 / 总题数 | 2 | 10 | 20.0% |
| 证据命中率（CONCLUDED） | 证据命中题数 / CONCLUDED 题数 | 2 | 2 | 100.0% |
| 证据有效率（CONCLUDED） | Σ report.evidenceSummary.valid / Σ report.evidenceSummary.submitted（CONCLUDED 报告） | 9 | 9 | 100.0%（被剔除 0） |
| 综合通过率 | （收敛 ∧ 证据命中 ∧ 全对）题数 / 总题数 | 0 | 10 | 0.0% |

状态分布：CONCLUDED=2、BUDGET_EXCEEDED=5、FAILED=3

答对分档（总题数分母）：FULL=0、PARTIAL=1、WRONG=1、NO_REPORT=8

失败分类：预算耗尽=5、读了没读懂=2、其他失败=3

平均值（执行数 10；括号内为有值样本数）：
- stepCount: avg=29.8（sum=298, n=10）
- llmRounds: avg=10.0（sum=100, n=10）
- toolCallCount: avg=9.7（sum=97, n=10）
- durationMs: avg=13613.3（sum=136133, n=10）
- clientElapsedMs: avg=15778.9（sum=157789, n=10）

## 证据效率明细（CONCLUDED）

| 题号 | submitted | valid | rejected |
|---|---|---|---|
| Q02 | 3 | 3 | 0 |
| Q05 | 6 | 6 | 0 |

## 人工语义评分校验

- 校验结果：通过
- 引用校验：2/2 条 covered 要点引用可在报告原文中精确匹配

