#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""RepoPilot 第 3 期评测评分脚本（确定性汇总 + 人工语义打勾校验，无 LLM 裁判）。

输入：
  - docs/evaluation/questions.json（标准答案要点、期望证据、判定规则）
  - docs/evaluation/runs/<run-id>/results.json 与逐题 qXX-*.json（run_eval.py 产物）
  - docs/evaluation/runs/<run-id>/manual-semantic.json（逐题人工打勾，必须附报告原文引用）

输出：
  - <run-dir>/summary.json（逐题结论 + 汇总指标，含分子/分母/计算式）
  - <run-dir>/summary.md（可读汇总）
不修改原始产物、不调用任何 LLM。
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import sys

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
SEMANTIC_SOURCES = ("problemRestatement", "rootCauseHypotheses", "evidence.note")

TIER_FULL = "FULL"
TIER_PARTIAL = "PARTIAL"
TIER_WRONG = "WRONG"
TIER_NO_REPORT = "NO_REPORT"


def now_iso() -> str:
    return dt.datetime.now().astimezone().isoformat(timespec="seconds")


def load_json(path: str):
    with open(path, "r", encoding="utf-8") as fp:
        return json.load(fp)


def pct(num: float, den: float) -> str:
    if den == 0:
        return "n/a"
    return f"{num / den * 100:.1f}%"


def semantic_source_text(report: dict, source_field: str) -> str:
    if not isinstance(report, dict):
        return ""
    if source_field == "problemRestatement":
        return str(report.get("problemRestatement") or "")
    if source_field == "rootCauseHypotheses":
        return "\n".join(str(h.get("hypothesis") or "") for h in (report.get("rootCauseHypotheses") or []) if isinstance(h, dict))
    if source_field == "evidence.note":
        return "\n".join(str(e.get("note") or "") for e in (report.get("evidence") or []) if isinstance(e, dict))
    return ""


def all_semantic_text(report: dict) -> str:
    return "\n".join(semantic_source_text(report, s) for s in SEMANTIC_SOURCES)


def ranges_overlap(a, b) -> bool:
    try:
        a0, a1 = int(a[0]), int(a[1])
        b0, b1 = int(b[0]), int(b[1])
    except Exception:
        return False
    return max(a0, b0) <= min(a1, b1)


def excerpt(text: str, limit: int = 400) -> str:
    if text is None:
        return ""
    t = str(text)
    return t[:limit]


def main() -> int:
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass

    parser = argparse.ArgumentParser(description="RepoPilot evaluation scorer (deterministic + manual semantic checklist)")
    parser.add_argument("--run-dir", required=True)
    parser.add_argument("--questions", default=os.path.join(SCRIPT_DIR, "questions.json"))
    parser.add_argument("--manual", default=None)
    args = parser.parse_args()

    run_dir = os.path.abspath(args.run_dir)
    questions_path = os.path.abspath(args.questions)
    manual_path = os.path.abspath(args.manual) if args.manual else os.path.join(run_dir, "manual-semantic.json")
    results_path = os.path.join(run_dir, "results.json")

    qdoc = load_json(questions_path)
    questions = qdoc["questions"]
    results = load_json(results_path)
    manual = load_json(manual_path)

    run_id = results.get("runId")
    if manual.get("runId") and manual.get("runId") != run_id:
        print(f"ERROR: manual-semantic.json runId={manual.get('runId')} 与 results.json runId={run_id} 不一致", file=sys.stderr)
        return 1

    manual_qs = manual.get("questions") or {}
    results_by_id = {e["id"]: e for e in results.get("questions", []) if isinstance(e, dict) and e.get("id")}

    issues = []
    quote_checks = []
    per_question = []

    for q in questions:
        qid = q["id"]
        entry = results_by_id.get(qid)
        if entry is None:
            issues.append(f"{qid}: results.json 缺少该题记录")
            continue
        m = manual_qs.get(qid)
        if not isinstance(m, dict):
            issues.append(f"{qid}: manual-semantic.json 缺少该题评分")
            m = {}

        # 读取报告原文（以 detail 原始响应为准，避免依赖 results 摘要字段）
        detail_file = (entry.get("files") or {}).get("detail")
        report = None
        detail_obj = None
        if detail_file:
            detail_path = os.path.join(run_dir, detail_file)
            if os.path.exists(detail_path):
                try:
                    detail_obj = load_json(detail_path)
                except Exception:
                    detail_obj = None
                data = detail_obj.get("data") if isinstance(detail_obj, dict) else None
                if isinstance(data, dict) and isinstance(data.get("report"), dict):
                    report = data["report"]

        status = entry.get("status") or "UNKNOWN"
        converged = status == "CONCLUDED"

        # 语义要点逐条校验
        points = m.get("points")
        answer_points = q["answerPoints"]
        if not isinstance(points, list):
            issues.append(f"{qid}: manual points 不是数组")
            points = []
        if len(points) != len(answer_points):
            issues.append(f"{qid}: manual points 数量 {len(points)} != answerPoints 数量 {len(answer_points)}")

        point_results = []
        covered_count = 0
        combined_text = all_semantic_text(report) if isinstance(report, dict) else ""
        for i, ans_point in enumerate(answer_points):
            mp = points[i] if i < len(points) and isinstance(points[i], dict) else {}
            covered = mp.get("covered")
            reason = str(mp.get("reason") or "").strip()
            quote = str(mp.get("quote") or "").strip()
            source_field = mp.get("sourceField")
            if not isinstance(covered, bool):
                issues.append(f"{qid} 要点#{i + 1}: covered 不是布尔值")
                covered = False
            if not reason:
                issues.append(f"{qid} 要点#{i + 1}: 缺少判定理由 reason")
            quote_ok = None
            if covered:
                covered_count += 1
                if source_field not in SEMANTIC_SOURCES:
                    issues.append(f"{qid} 要点#{i + 1}: sourceField 必须是 {SEMANTIC_SOURCES} 之一（fixSuggestions 不能单独作为根因覆盖依据）")
                if not quote:
                    issues.append(f"{qid} 要点#{i + 1}: covered=true 必须附报告原文引用 quote")
                    quote_ok = False
                elif not isinstance(report, dict):
                    issues.append(f"{qid} 要点#{i + 1}: 未收敛或无报告，不得标记 covered=true")
                    quote_ok = False
                else:
                    quote_ok = quote in combined_text
                    if not quote_ok:
                        issues.append(f"{qid} 要点#{i + 1}: quote 未在报告原文（problemRestatement/rootCauseHypotheses/evidence.note）中找到：{excerpt(quote, 120)}")
                    # 同时记录是否出现在声明的 sourceField 中（仅供参考，不强制）
                quote_checks.append({"questionId": qid, "pointIndex": i, "sourceField": source_field, "quoteFoundInReport": bool(quote_ok)})
            else:
                if quote:
                    quote_checks.append({"questionId": qid, "pointIndex": i, "sourceField": source_field, "quoteFoundInReport": None, "note": "未覆盖要点，quote 仅作参考"})
            point_results.append({
                "index": i,
                "answerPoint": ans_point,
                "covered": covered,
                "sourceField": source_field,
                "quote": quote,
                "quoteFoundInReport": quote_ok,
                "reason": reason,
            })

        coverage_num = covered_count
        coverage_den = len(answer_points)
        coverage_ratio = round(coverage_num / coverage_den, 4) if coverage_den else 0.0
        if not converged or not isinstance(report, dict):
            tier = TIER_NO_REPORT
        elif coverage_num == coverage_den:
            tier = TIER_FULL
        elif coverage_num == 0:
            tier = TIER_WRONG
        else:
            tier = TIER_PARTIAL

        # 证据命中（确定性）
        expected_files = list(q.get("expectedFiles") or [])
        valid_items = [e for e in (report.get("evidence") or []) if isinstance(e, dict)] if isinstance(report, dict) else []
        valid_files = [e.get("file") for e in valid_items]
        rejected_items = [e for e in (report.get("rejectedEvidence") or []) if isinstance(e, dict)] if isinstance(report, dict) else []
        rejected_files = [e.get("file") for e in rejected_items]

        hit_files = [f for f in expected_files if f in valid_files]
        evidence_hit = len(hit_files) > 0
        expected_rejected = []
        for f in expected_files:
            if f in rejected_files:
                reasons = []
                for rej in rejected_items:
                    if rej.get("file") == f and isinstance(rej.get("reasons"), list):
                        reasons.extend(str(x) for x in rej["reasons"])
                expected_rejected.append({"file": f, "reasons": reasons})

        # 行范围重叠辅助
        overlap_hits = []
        for ee in (q.get("expectedEvidence") or []):
            for rng in (ee.get("lineRanges") or []):
                for ev in valid_items:
                    if ev.get("file") == ee.get("file") and ev.get("startLine") is not None and ev.get("endLine") is not None:
                        if ranges_overlap([ev.get("startLine"), ev.get("endLine")], rng):
                            overlap_hits.append({
                                "file": ee.get("file"),
                                "expectedRange": rng,
                                "actualRange": [ev.get("startLine"), ev.get("endLine")],
                            })

        # 步骤中是否出现期望文件（用于失败分类：没定位 vs 读了没读懂）
        steps_payload = None
        steps_file = (entry.get("files") or {}).get("steps")
        if steps_file:
            sp = os.path.join(run_dir, steps_file)
            if os.path.exists(sp):
                try:
                    steps_payload = load_json(sp)
                except Exception:
                    steps_payload = None
        steps = steps_payload.get("data") if isinstance(steps_payload, dict) else []
        steps = steps if isinstance(steps, list) else []
        steps_files = set()
        steps_text_blob = []
        steps_evidence_refs = []
        for s in steps:
            if not isinstance(s, dict):
                continue
            for ref in (s.get("evidenceRefs") or []):
                if isinstance(ref, dict) and ref.get("file"):
                    steps_files.add(ref["file"])
                    steps_evidence_refs.append({"seq": s.get("seq"), "stepType": s.get("stepType"), "toolName": s.get("toolName"), "file": ref.get("file"), "startLine": ref.get("startLine"), "endLine": ref.get("endLine")})
            if isinstance(s.get("toolArgs"), str):
                steps_text_blob.append(s["toolArgs"])
            if isinstance(s.get("resultSummary"), str):
                steps_text_blob.append(s["resultSummary"])
        steps_text = "\n".join(steps_text_blob)
        expected_in_steps = [f for f in expected_files if (f in steps_files or f in steps_text)]

        # 确定性失败分类
        failure_category = None
        failure_detail = None
        if status == "CONCLUDED" and evidence_hit and tier == TIER_FULL:
            failure_category = None
        elif status == "BUDGET_EXCEEDED":
            failure_category = "预算耗尽"
            failure_detail = f"errorCode={entry.get('errorCode')} stepCount={entry.get('stepCount')} llmRounds={entry.get('llmRounds')} errorMessage={excerpt(entry.get('errorMessage'), 200)}"
        elif status == "FAILED":
            failure_category = "其他失败"
            failure_detail = f"errorCode={entry.get('errorCode')} errorMessage={excerpt(entry.get('errorMessage'), 200)}"
        elif status == "CLIENT_TIMEOUT":
            failure_category = "其他失败"
            failure_detail = f"客户端轮询超时 status={entry.get('serverStatus')}"
        elif status == "NOT_RUN":
            failure_category = "未运行"
            failure_detail = entry.get("note") or "批次中止未执行"
        elif status == "CREATE_FAILED":
            failure_category = "其他失败"
            failure_detail = f"创建任务失败 HTTP {entry.get('createHttpStatus')} {excerpt(entry.get('detail'), 200)}"
        elif status == "CONCLUDED":
            if expected_rejected:
                failure_category = "证据被剔"
                failure_detail = "; ".join(f"{x['file']}: {x['reasons']}" for x in expected_rejected)
            elif not expected_in_steps:
                failure_category = "没定位"
                failure_detail = "步骤 evidenceRefs / 工具参数与结果摘要中均未出现期望文件"
            else:
                failure_category = "读了没读懂"
                failure_detail = f"步骤已出现期望文件 {expected_in_steps}，但要点覆盖 {coverage_num}/{coverage_den} 或证据未命中"
        else:
            failure_category = "其他失败"
            failure_detail = f"status={status}"

        comprehensive_pass = bool(converged and evidence_hit and tier == TIER_FULL)

        manual_failure_category = m.get("failureCategory")
        category_mismatch = False
        if manual_failure_category is not None or failure_category is not None:
            category_mismatch = (manual_failure_category or None) != (failure_category or None)
        if category_mismatch:
            issues.append(f"{qid}: 人工 failureCategory={manual_failure_category!r} 与确定性分类 {failure_category!r} 不一致（请核对或修正）")

        ev_summary = report.get("evidenceSummary") if isinstance(report, dict) else None

        per_question.append({
            "id": qid,
            "snapshotId": q.get("snapshotId"),
            "category": q.get("category"),
            "difficulty": q.get("difficulty"),
            "taskId": entry.get("taskId"),
            "status": status,
            "serverStatus": entry.get("serverStatus"),
            "converged": converged,
            "task": {
                "modelName": entry.get("modelName"),
                "maxSteps": entry.get("maxSteps"),
                "stepCount": entry.get("stepCount"),
                "llmRounds": entry.get("llmRounds"),
                "toolCallCount": entry.get("toolCallCount"),
                "duplicateCallCount": entry.get("duplicateCallCount"),
                "durationMs": entry.get("durationMs"),
                "clientElapsedMs": entry.get("clientElapsedMs"),
                "errorCode": entry.get("errorCode"),
                "errorMessage": entry.get("errorMessage"),
                "reportPresent": bool(isinstance(report, dict)),
            },
            "evidence": {
                "expectedFiles": expected_files,
                "validFiles": valid_files,
                "hitFiles": hit_files,
                "evidenceHit": evidence_hit,
                "expectedRejected": expected_rejected,
                "lineRangeOverlapHits": overlap_hits,
                "evidenceSummary": ev_summary,
                "confidence": report.get("confidence") if isinstance(report, dict) else None,
                "confidenceAdjusted": report.get("confidenceAdjusted") if isinstance(report, dict) else None,
                "warnings": report.get("warnings") if isinstance(report, dict) else None,
                "unresolvedEvidenceCount": report.get("unresolvedEvidenceCount") if isinstance(report, dict) else None,
            },
            "semantic": {
                "coverageNumerator": coverage_num,
                "coverageDenominator": coverage_den,
                "coverageRatio": coverage_ratio,
                "tier": tier,
                "points": point_results,
            },
            "location": {
                "expectedFilesSeenInSteps": expected_in_steps,
                "stepsCount": len(steps),
                "evidenceRefsCount": len(steps_evidence_refs),
            },
            "comprehensivePass": comprehensive_pass,
            "failureCategory": failure_category,
            "failureDetail": failure_detail,
            "manualFailureCategory": manual_failure_category,
            "manualFailureNotes": m.get("failureNotes"),
            "categoryMismatch": category_mismatch,
            "files": entry.get("files"),
        })

    # ---------------- 汇总 ----------------
    n = len(questions)
    status_keys = ["CONCLUDED", "BUDGET_EXCEEDED", "FAILED", "CLIENT_TIMEOUT", "CREATE_FAILED", "NOT_RUN", "UNKNOWN"]
    status_counts = {k: 0 for k in status_keys}
    for pq in per_question:
        k = pq["status"] if pq["status"] in status_counts else "UNKNOWN"
        status_counts[k] += 1

    converged = status_counts["CONCLUDED"]
    converged_qs = [pq for pq in per_question if pq["converged"]]

    tier_counts = {TIER_FULL: 0, TIER_PARTIAL: 0, TIER_WRONG: 0, TIER_NO_REPORT: 0}
    for pq in per_question:
        tier_counts[pq["semantic"]["tier"]] += 1

    hit_count = sum(1 for pq in per_question if pq["evidence"]["evidenceHit"])
    hit_concluded = sum(1 for pq in converged_qs if pq["evidence"]["evidenceHit"])
    pass_count = sum(1 for pq in per_question if pq["comprehensivePass"])

    sum_submitted = 0
    sum_valid = 0
    sum_rejected = 0
    ev_rows = []
    for pq in converged_qs:
        es = pq["evidence"]["evidenceSummary"] or {}
        sub = int(es.get("submitted") or 0)
        val = int(es.get("valid") or 0)
        rej = int(es.get("rejected") or 0)
        sum_submitted += sub
        sum_valid += val
        sum_rejected += rej
        ev_rows.append({"id": pq["id"], "submitted": sub, "valid": val, "rejected": rej})

    def avg_metric(rows, key_getter):
        vals = []
        for r in rows:
            v = key_getter(r)
            if isinstance(v, (int, float)):
                vals.append(v)
        if not vals:
            return {"sum": 0, "count": 0, "avg": None}
        return {"sum": sum(vals), "count": len(vals), "avg": round(sum(vals) / len(vals), 1)}

    def task_field(pq, field):
        return (pq.get("task") or {}).get(field)

    executed = [pq for pq in per_question if pq.get("taskId") is not None and pq["status"] not in ("NOT_RUN",)]

    aggregates = {
        "totalQuestions": n,
        "statusCounts": status_counts,
        "convergence": {
            "numerator": converged,
            "denominator": n,
            "rate": round(converged / n, 4) if n else None,
            "formula": "CONCLUDED 题数 / 总题数",
        },
        "semanticTiers": {
            "counts": tier_counts,
            "fullRateAll": {"numerator": tier_counts[TIER_FULL], "denominator": n, "rate": round(tier_counts[TIER_FULL] / n, 4) if n else None, "formula": "FULL 题数 / 总题数"},
            "fullRateConcluded": {"numerator": tier_counts[TIER_FULL], "denominator": converged, "rate": round(tier_counts[TIER_FULL] / converged, 4) if converged else None, "formula": "FULL 题数 / CONCLUDED 题数"},
        },
        "evidenceHit": {
            "all": {"numerator": hit_count, "denominator": n, "rate": round(hit_count / n, 4) if n else None, "formula": "证据命中题数 / 总题数"},
            "concluded": {"numerator": hit_concluded, "denominator": converged, "rate": round(hit_concluded / converged, 4) if converged else None, "formula": "证据命中题数 / CONCLUDED 题数"},
        },
        "evidenceValidity": {
            "numeratorValid": sum_valid,
            "denominatorSubmitted": sum_submitted,
            "rejected": sum_rejected,
            "rate": round(sum_valid / sum_submitted, 4) if sum_submitted else None,
            "formula": "Σ report.evidenceSummary.valid / Σ report.evidenceSummary.submitted（CONCLUDED 报告）",
            "perQuestion": ev_rows,
        },
        "averages": {
            "executedDenominator": len(executed),
            "allExecuted": {
                "stepCount": avg_metric(executed, lambda r: task_field(r, "stepCount")),
                "llmRounds": avg_metric(executed, lambda r: task_field(r, "llmRounds")),
                "toolCallCount": avg_metric(executed, lambda r: task_field(r, "toolCallCount")),
                "durationMs": avg_metric(executed, lambda r: task_field(r, "durationMs")),
                "clientElapsedMs": avg_metric(executed, lambda r: task_field(r, "clientElapsedMs")),
            },
            "concluded": {
                "stepCount": avg_metric(converged_qs, lambda r: task_field(r, "stepCount")),
                "llmRounds": avg_metric(converged_qs, lambda r: task_field(r, "llmRounds")),
                "toolCallCount": avg_metric(converged_qs, lambda r: task_field(r, "toolCallCount")),
                "durationMs": avg_metric(converged_qs, lambda r: task_field(r, "durationMs")),
            },
        },
        "comprehensivePass": {
            "numerator": pass_count,
            "denominator": n,
            "rate": round(pass_count / n, 4) if n else None,
            "formula": "（收敛 ∧ 证据命中 ∧ 全对）题数 / 总题数",
        },
        "failureCategories": {},
    }
    for pq in per_question:
        cat = pq["failureCategory"] or "通过"
        aggregates["failureCategories"][cat] = aggregates["failureCategories"].get(cat, 0) + 1

    summary = {
        "runId": run_id,
        "generatedAt": now_iso(),
        "runStartedAt": results.get("startedAt"),
        "runFinishedAt": results.get("finishedAt"),
        "questionsFile": questions_path,
        "manualFile": manual_path,
        "configCheck": results.get("configCheck"),
        "aborted": results.get("aborted"),
        "abortReason": results.get("abortReason"),
        "validation": {
            "ok": len(issues) == 0,
            "issues": issues,
            "quoteChecks": quote_checks,
            "rules": "人工打勾每条须有 reason；covered=true 必须附 report 原文 quote（problemRestatement / rootCauseHypotheses / evidence.note），否则脚本报错；fixSuggestions 不能单独计为根因覆盖。",
        },
        "perQuestion": per_question,
        "aggregates": aggregates,
    }

    with open(os.path.join(run_dir, "summary.json"), "w", encoding="utf-8") as fp:
        json.dump(summary, fp, ensure_ascii=False, indent=2)
        fp.write("\n")

    # ---------------- 可读汇总 markdown ----------------
    lines = []
    lines.append(f"# 评测汇总（runId: {run_id}）")
    lines.append("")
    lines.append(f"- 生成时间：{summary['generatedAt']}；运行时间：{results.get('startedAt')} → {results.get('finishedAt')}")
    cc = results.get("configCheck") or {}
    act = cc.get("actual") or {}
    lines.append(f"- 配置校验：ok={cc.get('ok')}，modelName={act.get('modelName')}，maxSteps={act.get('maxSteps')}，maxDurationSeconds={act.get('maxDurationSeconds')}")
    lines.append(f"- 批次：aborted={results.get('aborted')}，abortReason={results.get('abortReason')}")
    lines.append("")
    lines.append("## 逐题结果")
    lines.append("")
    lines.append("| 题号 | 快照 | taskId | 任务状态 | 收敛 | 证据命中 | 语义档 | 要点覆盖 | 综合通过 | 失败分类 |")
    lines.append("|---|---|---|---|---|---|---|---|---|---|")
    for pq in per_question:
        sem = pq["semantic"]
        lines.append("| {id} | #{sid} | {tid} | {st} | {conv} | {hit} | {tier} | {num}/{den} | {pass} | {cat} |".format(
            id=pq["id"], sid=pq["snapshotId"], tid=pq["taskId"], st=pq["status"],
            conv="是" if pq["converged"] else "否",
            hit="是" if pq["evidence"]["evidenceHit"] else "否",
            tier=sem["tier"], num=sem["coverageNumerator"], den=sem["coverageDenominator"],
            **{"pass": "是" if pq["comprehensivePass"] else "否"},
            cat=pq["failureCategory"] or "—",
        ))
    lines.append("")
    lines.append("## 汇总指标（含计算过程）")
    lines.append("")
    lines.append("| 指标 | 计算式 | 分子 | 分母 | 数值 |")
    lines.append("|---|---|---|---|---|")
    agg = aggregates
    lines.append(f"| 收敛率 | {agg['convergence']['formula']} | {agg['convergence']['numerator']} | {agg['convergence']['denominator']} | {pct(agg['convergence']['numerator'], agg['convergence']['denominator'])} |")
    st = agg["semanticTiers"]
    lines.append(f"| 全对率（总题数） | {st['fullRateAll']['formula']} | {st['fullRateAll']['numerator']} | {st['fullRateAll']['denominator']} | {pct(st['fullRateAll']['numerator'], st['fullRateAll']['denominator'])} |")
    lines.append(f"| 全对率（CONCLUDED） | {st['fullRateConcluded']['formula']} | {st['fullRateConcluded']['numerator']} | {st['fullRateConcluded']['denominator']} | {pct(st['fullRateConcluded']['numerator'], st['fullRateConcluded']['denominator'])} |")
    ev = agg["evidenceHit"]
    lines.append(f"| 证据命中率（总题数） | {ev['all']['formula']} | {ev['all']['numerator']} | {ev['all']['denominator']} | {pct(ev['all']['numerator'], ev['all']['denominator'])} |")
    lines.append(f"| 证据命中率（CONCLUDED） | {ev['concluded']['formula']} | {ev['concluded']['numerator']} | {ev['concluded']['denominator']} | {pct(ev['concluded']['numerator'], ev['concluded']['denominator'])} |")
    val = agg["evidenceValidity"]
    lines.append(f"| 证据有效率（CONCLUDED） | {val['formula']} | {val['numeratorValid']} | {val['denominatorSubmitted']} | {pct(val['numeratorValid'], val['denominatorSubmitted'])}（被剔除 {val['rejected']}） |")
    cp = agg["comprehensivePass"]
    lines.append(f"| 综合通过率 | {cp['formula']} | {cp['numerator']} | {cp['denominator']} | {pct(cp['numerator'], cp['denominator'])} |")
    lines.append("")
    lines.append("状态分布：" + "、".join(f"{k}={v}" for k, v in agg["statusCounts"].items() if v) )
    lines.append("")
    lines.append("答对分档（总题数分母）：" + "、".join(f"{k}={v}" for k, v in st["counts"].items()))
    lines.append("")
    lines.append("失败分类：" + "、".join(f"{k}={v}" for k, v in agg["failureCategories"].items()))
    lines.append("")
    av = agg["averages"]
    lines.append(f"平均值（执行数 {av['executedDenominator']}；括号内为有值样本数）：")
    for key in ("stepCount", "llmRounds", "toolCallCount", "durationMs", "clientElapsedMs"):
        m = av["allExecuted"][key]
        lines.append(f"- {key}: avg={m['avg']}（sum={m['sum']}, n={m['count']}）")
    lines.append("")
    lines.append("## 证据效率明细（CONCLUDED）")
    lines.append("")
    lines.append("| 题号 | submitted | valid | rejected |")
    lines.append("|---|---|---|---|")
    for r in ev_rows:
        lines.append(f"| {r['id']} | {r['submitted']} | {r['valid']} | {r['rejected']} |")
    lines.append("")
    lines.append("## 人工语义评分校验")
    lines.append("")
    lines.append(f"- 校验结果：{'通过' if not issues else '存在 ' + str(len(issues)) + ' 个问题'}")
    for it in issues:
        lines.append(f"  - {it}")
    checked = [c for c in quote_checks if c.get("quoteFoundInReport") is not None]
    found = [c for c in checked if c.get("quoteFoundInReport")]
    lines.append(f"- 引用校验：{len(found)}/{len(checked)} 条 covered 要点引用可在报告原文中精确匹配")
    lines.append("")

    summary_md = "\n".join(lines)
    with open(os.path.join(run_dir, "summary.md"), "w", encoding="utf-8") as fp:
        fp.write(summary_md + "\n")

    print(summary_md)
    if issues:
        print("\nVALIDATION ISSUES:", file=sys.stderr)
        for it in issues:
            print(" - " + it, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
