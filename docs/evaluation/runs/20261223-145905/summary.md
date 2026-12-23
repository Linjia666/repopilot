# 评测汇总（runId: 20261223-145905）

- 生成时间：2026-12-23T15:15:02+08:00；运行时间：2026-12-23T14:59:05+08:00 → 2026-12-23T14:59:48+08:00
- 配置校验：ok=True，modelName=glm-4-flash，maxSteps=3，maxDurationSeconds=120
- 批次：aborted=False，abortReason=None

## 逐题结果

| 题号 | 快照 | taskId | 任务状态 | 收敛 | 证据命中 | 语义档 | 要点覆盖 | 综合通过 | 失败分类 |
|---|---|---|---|---|---|---|---|---|---|
| Q01 | #6 | 44 | CONCLUDED | 是 | 是 | WRONG | 0/4 | 否 | 读了没读懂 |

## 汇总指标（含计算过程）

| 指标 | 计算式 | 分子 | 分母 | 数值 |
|---|---|---|---|---|
| 收敛率 | CONCLUDED 题数 / 总题数 | 1 | 1 | 100.0% |
| 全对率（总题数） | FULL 题数 / 总题数 | 0 | 1 | 0.0% |
| 全对率（CONCLUDED） | FULL 题数 / CONCLUDED 题数 | 0 | 1 | 0.0% |
| 证据命中率（总题数） | 证据命中题数 / 总题数 | 1 | 1 | 100.0% |
| 证据命中率（CONCLUDED） | 证据命中题数 / CONCLUDED 题数 | 1 | 1 | 100.0% |
| 证据有效率（CONCLUDED） | Σ report.evidenceSummary.valid / Σ report.evidenceSummary.submitted（CONCLUDED 报告） | 2 | 4 | 50.0%（被剔除 2） |
| 综合通过率 | （收敛 ∧ 证据命中 ∧ 全对）题数 / 总题数 | 0 | 1 | 0.0% |

状态分布：CONCLUDED=1

答对分档（总题数分母）：FULL=0、PARTIAL=0、WRONG=1、NO_REPORT=0

失败分类：读了没读懂=1

平均值（执行数 1；括号内为有值样本数）：
- stepCount: avg=8.0（sum=8, n=1）
- llmRounds: avg=3.0（sum=3, n=1）
- toolCallCount: avg=2.0（sum=2, n=1）
- durationMs: avg=41101.0（sum=41101, n=1）
- clientElapsedMs: avg=42470.0（sum=42470, n=1）

## 证据效率明细（CONCLUDED）

| 题号 | submitted | valid | rejected |
|---|---|---|---|
| Q01 | 4 | 2 | 2 |

## 人工语义评分校验

- 校验结果：通过
- 引用校验：0/0 条 covered 要点引用可在报告原文中精确匹配

