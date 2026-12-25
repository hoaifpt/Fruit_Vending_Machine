#!/usr/bin/env python3
"""Turns a run folder (results.jtl + monitors + gc.log) into summary.md / summary.json and evaluates C1-C8 (issue #47).

  python performance/scripts/analyze_results.py performance/out/runs/<run>
"""
import csv
import json
import math
import pathlib
import re
import statistics
import sys

TX_PURCHASE = "Purchase (system path)"
TX_WEBHOOK = "Webhook -> PAID visible to kiosk"
TX_CANCEL = "Purchase cancelled by customer"
TX_TELEMETRY = "Telemetry -> visible in the API"
TRANSACTIONS = {TX_PURCHASE, TX_WEBHOOK, TX_CANCEL}
P95_LIMIT_MS, ERROR_LIMIT, PURCHASE_P95_MS, WEBHOOK_P95_MS = 500, 0.01, 5000, 3000


def pct(values, p):
    if not values:
        return None
    ordered = sorted(values)
    k = max(0, math.ceil(p / 100 * len(ordered)) - 1)
    return ordered[k]


def load(folder):
    rows = []
    with open(folder / "results.jtl", newline="", encoding="utf-8", errors="replace") as handle:
        for r in csv.DictReader(handle):
            try:
                rows.append({"t": int(r["timeStamp"]), "elapsed": int(r["elapsed"]), "label": r["label"], "code": r["responseCode"],
                             "ok": r["success"] == "true", "thread": r.get("threadName", ""), "msg": r.get("failureMessage", "")})
            except (KeyError, ValueError):
                continue
    return rows


def is_request(label):
    return (label.startswith("GET ") or label.startswith("POST ")) and "(setup)" not in label


def stats(rows):
    if not rows:
        return None
    el = [r["elapsed"] for r in rows]
    span = max(1, (max(r["t"] + r["elapsed"] for r in rows) - min(r["t"] for r in rows)) / 1000)
    errors = sum(1 for r in rows if not r["ok"])
    return {"count": len(rows), "errors": errors, "error_rate": errors / len(rows), "mean": round(statistics.fmean(el)),
            "p50": pct(el, 50), "p90": pct(el, 90), "p95": pct(el, 95), "p99": pct(el, 99), "max": max(el), "throughput": round(len(rows) / span, 2)}


def by_label(rows):
    labels = {}
    for r in rows:
        labels.setdefault(r["label"], []).append(r)
    return {k: stats(v) for k, v in sorted(labels.items())}


def gc_trend(folder):
    """Heap after GC (G1 'Pause' lines): mean of the first vs the last third of the run, without the warm-up."""
    path = folder / "gc.log"
    if not path.exists():
        return None
    points = []
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        m = re.search(r"\[(\d+(?:\.\d+)?)s\].*Pause (?:Young|Full|Remark|Cleanup).*?(\d+)M->(\d+)M\((\d+)M\)", line)
        if m:
            points.append((float(m.group(1)), int(m.group(3)), int(m.group(4))))
    if len(points) < 6:
        return {"samples": len(points), "verdict": "not enough GC events"}
    # The first quarter is warm-up (class loading, caches): the heap always grows there.
    points = [p for p in points if p[0] >= points[-1][0] / 4]
    third = max(1, len(points) // 3)
    first = statistics.fmean(p[1] for p in points[:third])
    last = statistics.fmean(p[1] for p in points[-third:])
    growth = (last - first) / first if first else 0
    return {"samples": len(points), "after_gc_first_mb": round(first), "after_gc_last_mb": round(last), "growth": round(growth, 3),
            "heap_mb": points[-1][2], "verdict": "no continuous growth" if growth <= 0.20 else "heap after GC grows"}


def windows(rows, start_ms, edges_s):
    out = []
    for a, b in zip(edges_s, edges_s[1:]):
        part = [r for r in rows if start_ms + a * 1000 <= r["t"] < start_ms + b * 1000]
        out.append({"from_s": a, "to_s": b, "requests": stats([r for r in part if is_request(r["label"])]),
                    "purchase": stats([r for r in part if r["label"] == TX_PURCHASE])})
    return out


def monitor_summary(folder):
    out = {}
    path = folder / "docker-stats.csv"
    if path.exists():
        per = {}
        for r in csv.DictReader(open(path, encoding="utf-8")):
            try:
                cpu = float(r["cpu"].rstrip("%"))
                mem = r["mem_usage"].split("/")[0].strip()
            except (ValueError, KeyError):
                continue
            entry = per.setdefault(r["container"], {"cpu": [], "mem": []})
            entry["cpu"].append(cpu)
            entry["mem"].append(mem)
        out["containers"] = {k: {"cpu_avg_pct": round(statistics.fmean(v["cpu"]), 1), "cpu_max_pct": round(max(v["cpu"]), 1),
                                 "mem_last": v["mem"][-1]} for k, v in per.items() if v["cpu"]}
    path = folder / "pg-activity.csv"
    if path.exists():
        vals = [r for r in csv.DictReader(open(path, encoding="utf-8")) if r.get("total", "").isdigit()]
        if vals:
            out["postgres"] = {"max_connections_used": max(int(r["total"]) for r in vals), "max_active": max(int(r["active"]) for r in vals),
                               "max_waiting_on_lock": max(int(r["waiting_on_lock"]) for r in vals)}
    hikari = folder / "hikari.log"
    if hikari.exists():
        waits = [int(m.group(1)) for m in re.finditer(r"waiting=(\d+)", hikari.read_text(encoding="utf-8", errors="replace"))]
        actives = [int(m.group(1)) for m in re.finditer(r"active=(\d+)", hikari.read_text(encoding="utf-8", errors="replace"))]
        if actives:
            out["hikari"] = {"max_active": max(actives), "max_waiting": max(waits) if waits else 0, "samples": len(actives)}
    slow = folder / "slow-queries.log"
    if slow.exists():
        out["slow_queries_over_threshold"] = sum(1 for _ in slow.read_text(encoding="utf-8", errors="replace").splitlines() if "duration:" in _)
    return out


def verdict(ok):
    return "PASS" if ok else "FAIL"


def analyze(folder, meta=None, checks=None):
    folder = pathlib.Path(folder)
    meta = meta or json.loads((folder / "run.json").read_text(encoding="utf-8"))
    rows = load(folder)
    scenario = meta["scenario"]
    requests = [r for r in rows if is_request(r["label"])]
    labels = by_label(rows)
    result = {"scenario": scenario, "meta": meta, "labels": labels, "overall_requests": stats(requests),
              "server": monitor_summary(folder), "gc": gc_trend(folder), "criteria": {}, "checks": checks}
    c = result["criteria"]
    request_labels = {k: v for k, v in labels.items() if is_request(k) and v}
    if scenario in ("S2", "S3", "S7", "S8", "S1"):
        worst = max(request_labels.items(), key=lambda kv: kv[1]["p95"]) if request_labels else (None, None)
        if scenario in ("S2", "S3"):
            c["C1"] = {"target": "p95 <= 500 ms per request", "worst": worst[0], "worst_p95": worst[1]["p95"] if worst[1] else None,
                       "verdict": verdict(all(v["p95"] <= P95_LIMIT_MS for v in request_labels.values()))}
            overall = result["overall_requests"]
            c["C2"] = {"target": "error rate < 1 %", "error_rate": overall["error_rate"] if overall else None,
                       "verdict": verdict(overall is not None and overall["error_rate"] < ERROR_LIMIT)}
        if scenario == "S1":
            c["smoke"] = {"target": "0 errors", "errors": sum(1 for r in rows if not r["ok"]), "verdict": verdict(all(r["ok"] for r in rows))}
    if labels.get(TX_PURCHASE) and scenario in ("S3", "S7", "S8"):
        c["C3"] = {"target": "purchase system path p95 <= 5 s", "p95": labels[TX_PURCHASE]["p95"], "verdict": verdict(labels[TX_PURCHASE]["p95"] <= PURCHASE_P95_MS)}
    if labels.get(TX_WEBHOOK) and scenario in ("S3", "S7", "S8"):
        c["C4"] = {"target": "webhook -> PAID visible p95 <= 3 s", "p95": labels[TX_WEBHOOK]["p95"], "verdict": verdict(labels[TX_WEBHOOK]["p95"] <= WEBHOOK_P95_MS)}
    if labels.get(TX_TELEMETRY):
        t = labels[TX_TELEMETRY]
        c["C5"] = {"target": "telemetry visible p95 <= 2 s", "p95": t["p95"], "lost": t["errors"], "verdict": verdict(t["p95"] <= 2000 and not t["errors"])}
    if checks is not None:
        c["C6"] = {"target": "0 overselling / double SUCCESS", "verdict": verdict(all(item["ok"] for item in checks)), "checks": checks}
    done = meta.get("deliveries")
    if done:
        c["C9"] = {"target": "every paid order dispensed", **done, "verdict": verdict(done["completed"] == done["paid"])}
    if rows:
        start = min(r["t"] for r in rows)
        end = max(r["t"] for r in rows)
        params = meta.get("params", {})
        if scenario == "S7":
            ramp, step = int(params.get("rampup", 60)), int(params.get("stepSeconds", 120))
            total = int(params.get("totalSeconds", ramp + 5 * step))
            edges = [0, ramp] + [ramp + k * step for k in range(1, 6) if ramp + k * step <= total]
            result["steps"] = windows(rows, start, edges)
            limit = None
            for n, w in enumerate(result["steps"][1:], 0):
                req = w["requests"]
                if req and (req["p95"] > P95_LIMIT_MS or req["error_rate"] > ERROR_LIMIT):
                    limit = n
                    break
            result["capacity"] = {"first_failing_step": limit, "load_at_step": "base x (1 + 0.25 * step)",
                                  "note": "no step exceeded p95 500 ms / 1 % errors up to 2x target" if limit is None else f"step {limit} exceeded the limits"}
        if scenario == "S8":
            ramp = int(params.get("rampup", 60)) * 1000
            steady = [r for r in rows if r["t"] >= start + ramp]
            if steady:
                s0 = min(r["t"] for r in steady)
                span = end - s0
                w = min(600_000, span // 4)
                first = stats([r for r in steady if r["t"] < s0 + w and is_request(r["label"])])
                last = stats([r for r in steady if r["t"] >= end - w and is_request(r["label"])])
                drift = (last["p95"] - first["p95"]) / first["p95"] if first and last and first["p95"] else None
                c["C7"] = {"target": "p95 drift <= 20 % (first vs last window)", "window_s": w // 1000, "first_p95": first["p95"] if first else None,
                           "last_p95": last["p95"] if last else None, "drift": round(drift, 3) if drift is not None else None,
                           "verdict": verdict(drift is not None and drift <= 0.20)}
            gc = result["gc"]
            c["C8"] = {"target": "no continuous heap growth after GC", "gc": gc,
                       "verdict": verdict(bool(gc) and gc.get("verdict") == "no continuous growth")}
    (folder / "summary.json").write_text(json.dumps(result, indent=2, default=str), encoding="utf-8")
    text = render(result)
    (folder / "summary.md").write_text(text, encoding="utf-8")
    return text


def render(result):
    lines = [f"# {result['scenario']} summary", "", f"Run: {result['meta'].get('started')} -> {result['meta'].get('finished')}  "
             f"profile={result['meta'].get('profile')} params={result['meta'].get('params')}", ""]
    lines += ["| label | count | err % | p50 | p90 | p95 | p99 | max | req/s |", "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |"]
    for label, st in result["labels"].items():
        if st:
            lines.append(f"| {label} | {st['count']} | {st['error_rate'] * 100:.2f} | {st['p50']} | {st['p90']} | {st['p95']} | {st['p99']} | {st['max']} | {st['throughput']} |")
    lines += ["", "## Criteria", ""]
    for key, value in result["criteria"].items():
        detail = {k: v for k, v in value.items() if k not in ("verdict", "checks", "gc")}
        lines.append(f"- **{key} {value['verdict']}** {detail}")
    if result.get("checks"):
        lines += ["", "## Correctness checks", ""] + [f"- {'PASS' if c['ok'] else 'FAIL'} {c['name']}: {c['detail']}" for c in result["checks"]]
    if result.get("steps"):
        lines += ["", "## Stress steps", "", "| window (s) | requests | p95 | err % | purchase p95 |", "| --- | ---: | ---: | ---: | ---: |"]
        for w in result["steps"]:
            r, p = w["requests"], w["purchase"]
            lines.append(f"| {w['from_s']}-{w['to_s']} | {r['count'] if r else 0} | {r['p95'] if r else '-'} | "
                         f"{(r['error_rate'] * 100 if r else 0):.2f} | {p['p95'] if p else '-'} |")
        lines.append("")
        lines.append(f"Capacity: {result['capacity']}")
    lines += ["", "## Server", "", "```json", json.dumps({"server": result["server"], "gc": result["gc"]}, indent=2), "```"]
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    print(analyze(sys.argv[1]))
