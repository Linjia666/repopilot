#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""RepoPilot 第 3 期调查评测运行器（Python 3 标准库，无第三方依赖）。

职责：
  - 读取 docs/evaluation/questions.json，先检查后端可用、目标快照索引 SUCCESS、无活跃调查任务；
  - 按 Q01→Q10 串行 POST /api/investigations，每 3 秒轮询 GET /api/investigations/{id} 到终态；
  - 首题创建后校验 modelName / maxSteps 与期望配置一致（默认为 questions.json 的 runConfig，可被
    --expected-model / --expected-max-steps 覆盖），不符立即中止整批；
  - 单题轮询上限 300 秒，超时记 CLIENT_TIMEOUT 并中止后续题；
  - 不重跑、不补跑、不自动重试创建；整批只执行一遍；
  - 可用 --only Q01 只跑指定题（用于单题模型验证）；--expected-model / --expected-max-steps
    可覆盖首题配置校验的期望值（不传时沿用 questions.json 的 runConfig）；
  - 每题保存 create/detail/report/steps 原始 JSON，汇总写 results.json 与 run.log。

本脚本不读取、不打印、不落盘任何 API key 或数据库口令；只访问本机后端 HTTP 接口。
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import sys
import time
import urllib.error
import urllib.request

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
TERMINAL_STATUSES = ("CONCLUDED", "FAILED", "BUDGET_EXCEEDED")
ACTIVE_STATUSES = ("PENDING", "INVESTIGATING")


def now_iso() -> str:
    return dt.datetime.now().astimezone().isoformat(timespec="seconds")


def make_opener() -> urllib.request.OpenerDirector:
    # 直连本机后端：显式禁用环境代理，避免本机请求被代理接管
    return urllib.request.build_opener(urllib.request.ProxyHandler({}))


def http_request(opener, method: str, url: str, body=None, timeout: int = 30):
    """返回 (http_status 或 None, 原始文本)。网络异常文本不含任何请求头/密钥。"""
    data = None
    headers = {"Accept": "application/json"}
    if body is not None:
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json; charset=utf-8"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with opener.open(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            return resp.status, raw
    except urllib.error.HTTPError as exc:
        try:
            raw = exc.read().decode("utf-8", errors="replace")
        except Exception:
            raw = ""
        return exc.code, raw
    except Exception as exc:  # URLError / timeout / connection refused
        return None, f"{type(exc).__name__}: {exc}"


def parse_json(raw):
    if raw is None:
        return None
    try:
        return json.loads(raw)
    except Exception:
        return None


def write_json(path: str, obj) -> None:
    with open(path, "w", encoding="utf-8") as fp:
        json.dump(obj, fp, ensure_ascii=False, indent=2)
        fp.write("\n")


def save_raw(path: str, raw) -> None:
    with open(path, "w", encoding="utf-8") as fp:
        fp.write(raw if isinstance(raw, str) else "")


class Logger:
    def __init__(self, log_path: str):
        self._fp = open(log_path, "a", encoding="utf-8")

    def info(self, message: str) -> None:
        line = f"[{now_iso()}] {message}"
        print(line, flush=True)
        self._fp.write(line + "\n")
        self._fp.flush()

    def close(self) -> None:
        self._fp.close()


def run_precheck(opener, base: str, questions, logger: Logger):
    """检查后端、快照索引与活跃任务；返回 (ok, checks, reason)。只读，不创建任务。"""
    checks = []

    status, raw = http_request(opener, "GET", base + "/api/repositories")
    body = parse_json(raw)
    api_ok = status == 200 and isinstance(body, dict) and body.get("code") == "OK"
    checks.append({
        "name": "backend_reachable",
        "ok": api_ok,
        "httpStatus": status,
        "detail": "GET /api/repositories" + ("" if api_ok else f" -> {str(raw)[:300]}"),
    })
    if not api_ok:
        return False, checks, "后端不可用或响应非 OK（GET /api/repositories）"

    snapshot_ids = sorted({int(q["snapshotId"]) for q in questions})
    for sid in snapshot_ids:
        st, r = http_request(opener, "GET", f"{base}/api/snapshots/{sid}/index")
        obj = parse_json(r)
        data = obj.get("data") if isinstance(obj, dict) else None
        ready = (
            st == 200 and isinstance(obj, dict) and obj.get("code") == "OK"
            and isinstance(data, dict)
            and data.get("status") == "SUCCESS"
            and data.get("latestSuccessJobId") is not None
        )
        checks.append({
            "name": f"snapshot_{sid}_index_ready",
            "ok": ready,
            "httpStatus": st,
            "detail": (
                f"status={data.get('status')}, latestSuccessJobId={data.get('latestSuccessJobId')}"
                if isinstance(data, dict) else str(r)[:300]
            ),
        })
        if not ready:
            return False, checks, f"快照 {sid} 没有可用的 SUCCESS 索引（GET /api/snapshots/{sid}/index）"

    for sid in snapshot_ids:
        st, r = http_request(opener, "GET", f"{base}/api/investigations?snapshotId={sid}")
        obj = parse_json(r)
        data = obj.get("data") if isinstance(obj, dict) else None
        active = []
        if st == 200 and isinstance(obj, dict) and obj.get("code") == "OK" and isinstance(data, list):
            active = [
                {"id": t.get("id"), "status": t.get("status")}
                for t in data
                if isinstance(t, dict) and t.get("status") in ACTIVE_STATUSES
            ]
        ok = st == 200 and isinstance(obj, dict) and obj.get("code") == "OK" and isinstance(data, list) and not active
        checks.append({
            "name": f"snapshot_{sid}_no_active_investigation",
            "ok": ok,
            "httpStatus": st,
            "detail": f"active={active}" if ok else (f"active={active}" if active else str(r)[:300]),
        })
        if not ok:
            return False, checks, f"快照 {sid} 存在活跃调查任务或任务列表读取失败：{active or str(r)[:200]}"

    return True, checks, None


def fetch_steps(opener, base: str, task_id, logger: Logger):
    """增量拉取全部步骤，返回 (合并后的响应对象, 错误说明或 None)。"""
    all_steps = []
    after = 0
    error = None
    for _ in range(200):
        st, r = http_request(opener, "GET", f"{base}/api/investigations/{task_id}/steps?afterSeq={after}")
        if st != 200:
            error = f"GET steps HTTP {st}: {str(r)[:200]}"
            break
        obj = parse_json(r)
        if not isinstance(obj, dict) or obj.get("code") != "OK":
            error = f"steps 响应非 OK: {str(r)[:200]}"
            break
        batch = obj.get("data") or []
        if not batch:
            break
        new_items = [s for s in batch if isinstance(s, dict) and int(s.get("seq", 0)) > after]
        if not new_items:
            break
        all_steps.extend(new_items)
        after = max(int(s.get("seq", 0)) for s in new_items)
    payload = {"httpStatus": 200 if error is None else None, "code": "OK", "message": "success" if error is None else error, "data": all_steps}
    if error is not None:
        payload["partial"] = True
    return payload, error


def main() -> int:
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass

    parser = argparse.ArgumentParser(description="RepoPilot investigation evaluation runner (single pass, serial)")
    parser.add_argument("--base-url", default="http://localhost:8083")
    parser.add_argument("--questions", default=os.path.join(SCRIPT_DIR, "questions.json"))
    parser.add_argument("--runs-dir", default=os.path.join(SCRIPT_DIR, "runs"))
    parser.add_argument("--run-id", default=None, help="默认按本地时间 YYYYMMDD-HHMMSS 生成；目录已存在时拒绝执行")
    parser.add_argument("--only", default=None, help="只运行指定题号，逗号分隔（例如 Q01 或 Q01,Q05）；默认运行全部题目")
    parser.add_argument("--expected-model", default=None, help="覆盖首题配置校验的期望 modelName（默认取 questions.json.runConfig）")
    parser.add_argument("--expected-max-steps", type=int, default=None, help="覆盖首题配置校验的期望 maxSteps（默认取 questions.json.runConfig）")
    args = parser.parse_args()

    base = args.base_url.rstrip("/")
    with open(args.questions, "r", encoding="utf-8") as fp:
        qdoc = json.load(fp)
    questions = qdoc["questions"]
    if args.only is not None:
        wanted = [x.strip() for x in args.only.split(",") if x.strip()]
        known = {q["id"] for q in questions}
        unknown = [x for x in wanted if x not in known]
        if unknown or not wanted:
            print(f"ERROR: --only 含未知题号或为空：{unknown or wanted}（可选：{sorted(known)}）", file=sys.stderr)
            return 1
        questions = [q for q in questions if q["id"] in wanted]
    run_cfg = qdoc["runConfig"]
    expected_model = args.expected_model if args.expected_model is not None else run_cfg["modelName"]
    expected_steps = int(args.expected_max_steps if args.expected_max_steps is not None else run_cfg["maxSteps"])
    poll_interval = int(run_cfg.get("pollIntervalSeconds", 3))
    timeout_seconds = int(run_cfg.get("questionTimeoutSeconds", 300))

    run_id = args.run_id or dt.datetime.now().strftime("%Y%m%d-%H%M%S")
    run_dir = os.path.abspath(os.path.join(args.runs_dir, run_id))
    os.makedirs(run_dir, exist_ok=False)  # 目录已存在则拒绝，避免覆盖/误重跑
    logger = Logger(os.path.join(run_dir, "run.log"))
    opener = make_opener()

    results = {
        "runId": run_id,
        "startedAt": now_iso(),
        "finishedAt": None,
        "baseUrl": base,
        "questionsFile": os.path.relpath(os.path.abspath(args.questions), os.path.dirname(os.path.dirname(SCRIPT_DIR))),
        "questionFilter": [q["id"] for q in questions] if args.only is not None else None,
        "expectedConfig": {
            "modelName": expected_model,
            "maxSteps": expected_steps,
            "overriddenByCli": args.expected_model is not None or args.expected_max_steps is not None,
        },
        "questionTimeoutSeconds": timeout_seconds,
        "pollIntervalSeconds": poll_interval,
        "precheck": None,
        "configCheck": None,
        "aborted": False,
        "abortReason": None,
        "abortedAtQuestionId": None,
        "completedAll": False,
        "questions": [],
    }

    def persist():
        write_json(os.path.join(run_dir, "results.json"), results)

    logger.info(f"runId={run_id} baseUrl={base} questions={len(questions)} 期望 modelName={expected_model} maxSteps={expected_steps}")

    ok, checks, reason = run_precheck(opener, base, questions, logger)
    results["precheck"] = {"ok": ok, "checks": checks}
    if not ok:
        results["aborted"] = True
        results["abortReason"] = "前置检查失败：" + str(reason)
        results["abortedAtQuestionId"] = None
        results["finishedAt"] = now_iso()
        persist()
        logger.info(f"前置检查失败，未创建任何任务：{reason}")
        logger.close()
        return 1
    logger.info("前置检查通过：" + "; ".join(f"{c['name']}={c['detail']}" for c in checks))
    persist()

    batch_stopped = False
    stop_reason = None

    for idx, q in enumerate(questions):
        qid = q["id"]
        sid = int(q["snapshotId"])
        entry = {"id": qid, "snapshotId": sid, "taskId": None}

        if batch_stopped:
            entry.update({"status": "NOT_RUN", "note": "批次已中止，未创建任务：" + str(stop_reason)})
            results["questions"].append(entry)
            persist()
            logger.info(f"{qid} NOT_RUN（批次已中止）")
            continue

        logger.info(f"{qid} 创建任务 snapshotId={sid} category={q.get('category')} difficulty={q.get('difficulty')}")
        t0 = time.monotonic()
        st, raw = http_request(opener, "POST", base + "/api/investigations",
                               body={"snapshotId": sid, "question": q["question"]})
        create_file = f"{qid.lower()}-create.json"
        save_raw(os.path.join(run_dir, create_file), raw)
        obj = parse_json(raw)
        data = obj.get("data") if isinstance(obj, dict) else None
        task_id = data.get("id") if isinstance(data, dict) else None

        entry["createHttpStatus"] = st
        entry["files"] = {"create": create_file}

        if st != 202 or task_id is None:
            entry.update({
                "status": "CREATE_FAILED",
                "serverStatus": data.get("status") if isinstance(data, dict) else None,
                "errorCode": data.get("errorCode") if isinstance(data, dict) else None,
                "errorMessage": data.get("errorMessage") if isinstance(data, dict) else None,
                "detail": (str(raw)[:500] if raw else "no response"),
                "clientElapsedMs": int((time.monotonic() - t0) * 1000),
            })
            results["questions"].append(entry)
            stop_reason = f"{qid} 创建任务失败（HTTP {st}），中止后续题目"
            batch_stopped = True
            results["aborted"] = True
            results["abortReason"] = stop_reason
            results["abortedAtQuestionId"] = results.get("abortedAtQuestionId") or qid
            persist()
            logger.info(f"{qid} CREATE_FAILED HTTP={st} taskId=None")
            continue

        entry["taskId"] = task_id
        entry["modelName"] = data.get("modelName")
        entry["maxSteps"] = data.get("maxSteps")
        entry["maxDurationSeconds"] = data.get("maxDurationSeconds")
        logger.info(f"{qid} 已创建 taskId={task_id} modelName={data.get('modelName')} maxSteps={data.get('maxSteps')} maxDurationSeconds={data.get('maxDurationSeconds')}")

        if idx == 0:
            actual = {
                "modelName": data.get("modelName"),
                "maxSteps": data.get("maxSteps"),
                "maxDurationSeconds": data.get("maxDurationSeconds"),
                "indexJobId": data.get("indexJobId"),
            }
            cfg_ok = (actual["modelName"] == expected_model and actual["maxSteps"] == expected_steps)
            results["configCheck"] = {
                "checkedOn": qid,
                "expected": {"modelName": expected_model, "maxSteps": expected_steps},
                "actual": actual,
                "ok": cfg_ok,
            }
            logger.info(f"首题配置校验：{'通过' if cfg_ok else '不通过'} actual={actual}")
            if not cfg_ok:
                # 规格：首题配置不符即中止整批——不再轮询已创建的 Q01，也不创建 Q02–Q10。
                stop_reason = (
                    f"首题配置校验失败：期望 modelName={expected_model}, maxSteps={expected_steps}，"
                    f"实际 modelName={actual['modelName']}, maxSteps={actual['maxSteps']}"
                )
                entry.update({
                    "status": "ABORTED_CONFIG_MISMATCH",
                    "serverStatus": data.get("status"),
                    "detail": "首题配置校验失败，未轮询；批次中止",
                })
                results["questions"].append(entry)
                batch_stopped = True
                results["aborted"] = True
                results["abortReason"] = stop_reason
                results["abortedAtQuestionId"] = qid
                persist()
                logger.info(f"{qid} 配置校验不通过，立即中止整批（不轮询，不再创建后续题）")
                continue

        # 轮询到终态（或单题超时）
        detail_url = f"{base}/api/investigations/{task_id}"
        poll_count = 0
        last_raw = None
        last_status = None
        last_data = None
        timed_out = False
        deadline = time.monotonic() + timeout_seconds
        while True:
            dst, draw = http_request(opener, "GET", detail_url)
            poll_count += 1
            if draw is not None:
                last_raw = draw
                last_status = dst
            dobj = parse_json(draw)
            ddata = dobj.get("data") if isinstance(dobj, dict) else None
            if dst == 200 and isinstance(dobj, dict) and dobj.get("code") == "OK" and isinstance(ddata, dict):
                last_data = ddata
                if ddata.get("status") in TERMINAL_STATUSES:
                    break
            if time.monotonic() >= deadline:
                timed_out = True
                break
            time.sleep(poll_interval)

        detail_file = f"{qid.lower()}-detail-raw.json"
        save_raw(os.path.join(run_dir, detail_file), last_raw if last_raw is not None else "")
        entry["files"]["detail"] = detail_file

        server_status = last_data.get("status") if isinstance(last_data, dict) else None
        status_record = "CLIENT_TIMEOUT" if (timed_out and server_status not in TERMINAL_STATUSES) else (server_status or "UNKNOWN")

        report = last_data.get("report") if isinstance(last_data, dict) else None
        report_file = f"{qid.lower()}-report.json"
        write_json(os.path.join(run_dir, report_file), report if isinstance(report, dict) else None)
        entry["files"]["report"] = report_file

        steps_payload, steps_error = fetch_steps(opener, base, task_id, logger)
        steps_file = f"{qid.lower()}-steps.json"
        write_json(os.path.join(run_dir, steps_file), steps_payload)
        entry["files"]["steps"] = steps_file

        ev_summary = report.get("evidenceSummary") if isinstance(report, dict) else None
        rejected = []
        if isinstance(report, dict) and isinstance(report.get("rejectedEvidence"), list):
            for item in report["rejectedEvidence"]:
                if isinstance(item, dict):
                    rejected.append({
                        "file": item.get("file"),
                        "startLine": item.get("startLine"),
                        "endLine": item.get("endLine"),
                        "reasons": item.get("reasons"),
                    })

        entry.update({
            "status": status_record,
            "serverStatus": server_status,
            "httpDetailStatus": last_status,
            "modelName": (last_data or {}).get("modelName", entry.get("modelName")),
            "maxSteps": (last_data or {}).get("maxSteps", entry.get("maxSteps")),
            "maxDurationSeconds": (last_data or {}).get("maxDurationSeconds", entry.get("maxDurationSeconds")),
            "indexJobId": (last_data or {}).get("indexJobId", data.get("indexJobId")),
            "stepCount": (last_data or {}).get("stepCount"),
            "llmRounds": (last_data or {}).get("llmRounds"),
            "toolCallCount": (last_data or {}).get("toolCallCount"),
            "duplicateCallCount": (last_data or {}).get("duplicateCallCount"),
            "durationMs": (last_data or {}).get("durationMs"),
            "errorCode": (last_data or {}).get("errorCode"),
            "errorMessage": (last_data or {}).get("errorMessage"),
            "reportPresent": isinstance(report, dict),
            "evidenceSummary": ev_summary,
            "warnings": report.get("warnings") if isinstance(report, dict) else None,
            "rejectedEvidence": rejected,
            "confidence": report.get("confidence") if isinstance(report, dict) else None,
            "confidenceAdjusted": report.get("confidenceAdjusted") if isinstance(report, dict) else None,
            "unresolvedEvidenceCount": report.get("unresolvedEvidenceCount") if isinstance(report, dict) else None,
            "clientElapsedMs": int((time.monotonic() - t0) * 1000),
            "pollCount": poll_count,
            "stepsFetchError": steps_error,
        })
        results["questions"].append(entry)
        persist()

        logger.info(
            f"{qid} 结束 taskId={task_id} status={status_record} serverStatus={server_status} "
            f"steps={entry.get('stepCount')} rounds={entry.get('llmRounds')} tools={entry.get('toolCallCount')} "
            f"duplicate={entry.get('duplicateCallCount')} durationMs={entry.get('durationMs')} "
            f"errorCode={entry.get('errorCode')} evidenceSummary={ev_summary} "
            f"clientElapsedMs={entry.get('clientElapsedMs')} polls={poll_count}"
        )

        if timed_out and stop_reason is None:
            stop_reason = f"{qid} 轮询超过单题上限 {timeout_seconds} 秒，记录 CLIENT_TIMEOUT 并中止后续题目"

        if stop_reason is not None:
            batch_stopped = True
            results["aborted"] = True
            results["abortReason"] = stop_reason
            results["abortedAtQuestionId"] = results.get("abortedAtQuestionId") or qid

    results["completedAll"] = not results["aborted"]
    results["finishedAt"] = now_iso()
    persist()

    counts = {}
    for entry in results["questions"]:
        key = entry.get("status") or "UNKNOWN"
        counts[key] = counts.get(key, 0) + 1
    logger.info(f"批次完成：aborted={results['aborted']} counts={json.dumps(counts, ensure_ascii=False)} runDir={run_dir}")
    logger.close()
    return 0 if not results["aborted"] else 2


if __name__ == "__main__":
    sys.exit(main())
