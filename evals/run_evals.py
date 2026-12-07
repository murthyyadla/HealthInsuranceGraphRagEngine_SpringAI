#!/usr/bin/env python3
"""Evals for the coverage chat API: real model, labeled questions, automatic grading.

Runs every case in dataset.json against a running API (POST /api/v1/chat), several times each,
and grades each answer on:
  route   - routing_path_taken is the expected GRAPH / HANDBOOK path ("ANY" skips this check)
  facts   - every expected fact appears (any of its variants; "re:" variants are regexes)
  forbid  - none of the forbidden strings appears
A run passes when all three hold. Results go to results/<timestamp>.json and .md.

Usage:
  EVAL_TOKEN=<member JWT> python3 evals/run_evals.py [--runs 3] [--workers 4] [--only id,...]
  python3 evals/run_evals.py --self-test       # check the graders, no API calls

These cost OpenAI calls and vary from run to run, so they are separate from ./gradlew test.
Standard library only.
"""
import argparse
import concurrent.futures as futures
import datetime as dt
import json
import os
import re
import statistics
import sys
import time
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
REQUEST_TIMEOUT_S = 180
ROUTES = {"Graph Ontology Path (Neo4j)": "GRAPH", "Vector Fallback Path (ChromaDB)": "HANDBOOK"}


# --- grading -------------------------------------------------------------------------------

def normalize(text):
    """Lowercase, straighten quotes/dashes, collapse whitespace."""
    text = (text or "").lower()
    text = text.replace("’", "'").replace("‘", "'")
    text = re.sub("[‐-―−]", "-", text)
    return re.sub(r"\s+", " ", text)


def variant_found(answer, variant):
    if variant.startswith("re:"):
        return re.search(variant[3:], answer, re.IGNORECASE) is not None
    return normalize(variant) in normalize(answer)


def grade(case, route_label, answer):
    expected_route = case.get("route", "ANY")
    route = ROUTES.get(route_label, route_label or "NONE")
    route_ok = expected_route == "ANY" or route == expected_route
    missing = [f[0] for f in case.get("facts", []) if not any(variant_found(answer, v) for v in f)]
    forbidden = [f for f in case.get("forbid", []) if variant_found(answer, f)]
    return {
        "route": route,
        "route_ok": route_ok,
        "facts_ok": not missing,
        "missing_facts": missing,
        "forbidden_found": forbidden,
        "passed": route_ok and not missing and not forbidden,
    }


# --- running -------------------------------------------------------------------------------

def ask(base_url, token, question):
    body = json.dumps({"user_query": question}).encode()
    req = urllib.request.Request(
        base_url.rstrip("/") + "/api/v1/chat",
        data=body,
        headers={"Content-Type": "application/json", "Authorization": "Bearer " + token},
    )
    started = time.monotonic()
    try:
        with urllib.request.urlopen(req, timeout=REQUEST_TIMEOUT_S) as resp:
            data = json.load(resp)
            status = resp.status
    except urllib.error.HTTPError as e:
        data, status = {"detail": e.read().decode(errors="replace")[:300]}, e.code
    except Exception as e:  # timeouts, refused connections
        data, status = {"detail": f"{type(e).__name__}: {e}"}, 0
    return status, data, time.monotonic() - started


def run_case(base_url, token, case, run_no):
    status, data, seconds = ask(base_url, token, case["question"])
    answer = data.get("final_response") or ""
    result = grade(case, data.get("routing_path_taken"), answer) if status == 200 else {
        "route": "ERROR", "route_ok": False, "facts_ok": False, "missing_facts": [],
        "forbidden_found": [], "passed": False}
    return {"id": case["id"], "run": run_no, "status": status, "seconds": round(seconds, 2),
            "answer": answer or data.get("detail", ""), "terms": data.get("extracted_entities"), **result}


def percentile(values, p):
    if not values:
        return 0.0
    ordered = sorted(values)
    k = max(0, min(len(ordered) - 1, round(p / 100 * (len(ordered) - 1))))
    return ordered[k]


def summarize(cases, results):
    by_case = {c["id"]: [r for r in results if r["id"] == c["id"]] for c in cases}
    n = len(results)
    times = [r["seconds"] for r in results if r["status"] == 200]
    totals = {
        "runs": n,
        "pass_rate": sum(r["passed"] for r in results) / n,
        "route_accuracy": sum(r["route_ok"] for r in results) / n,
        "fact_accuracy": sum(r["facts_ok"] and not r["forbidden_found"] for r in results) / n,
        "cases_always_passing": sum(all(r["passed"] for r in rs) for rs in by_case.values()),
        "cases": len(cases),
        "errors": sum(r["status"] != 200 for r in results),
        "latency_p50_s": round(statistics.median(times), 1) if times else None,
        "latency_p95_s": round(percentile(times, 95), 1) if times else None,
    }
    return totals, by_case


def markdown(meta, totals, cases, by_case):
    pct = lambda x: f"{100 * x:.0f}%"
    lines = [
        f"# Eval run {meta['started']}",
        "",
        f"API {meta['base_url']} · {meta['runs_per_case']} runs per case · {totals['cases']} cases · {totals['runs']} answers",
        "",
        "| Metric | Value |", "|---|---|",
        f"| **Pass rate** (route + facts + nothing forbidden) | **{pct(totals['pass_rate'])}** |",
        f"| Route accuracy | {pct(totals['route_accuracy'])} |",
        f"| Fact accuracy | {pct(totals['fact_accuracy'])} |",
        f"| Cases passing every run | {totals['cases_always_passing']} / {totals['cases']} |",
        f"| Errors | {totals['errors']} |",
        f"| Latency p50 / p95 | {totals['latency_p50_s']} s / {totals['latency_p95_s']} s |",
        "",
        "| Case | Expected route | Passed | Routes seen | Problems (first failing run) |",
        "|---|---|---|---|---|",
    ]
    for c in cases:
        rs = by_case[c["id"]]
        passed = sum(r["passed"] for r in rs)
        routes = ", ".join(sorted({r["route"] for r in rs}))
        fail = next((r for r in rs if not r["passed"]), None)
        problem = ""
        if fail:
            bits = []
            if not fail["route_ok"]:
                bits.append(f"route {fail['route']}")
            if fail["missing_facts"]:
                bits.append("missing " + ", ".join(f"`{m}`" for m in fail["missing_facts"]))
            if fail["forbidden_found"]:
                bits.append("forbidden " + ", ".join(f"`{m}`" for m in fail["forbidden_found"]))
            if fail["status"] != 200:
                bits.append(f"HTTP {fail['status']}")
            snippet = fail["answer"][:140].replace("|", "/").replace("\n", " ")
            problem = "; ".join(bits) + f" — “{snippet}…”"
        mark = "✅" if passed == len(rs) else ("⚠️" if passed else "❌")
        lines.append(f"| `{c['id']}` | {c.get('route', 'ANY')} | {mark} {passed}/{len(rs)} | {routes} | {problem} |")
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--base-url", default=os.environ.get("EVAL_BASE_URL", "http://localhost:8000"))
    parser.add_argument("--token-file", help="file holding the member JWT (default: $EVAL_TOKEN)")
    parser.add_argument("--runs", type=int, default=3, help="runs per case (default 3)")
    parser.add_argument("--workers", type=int, default=4, help="parallel requests (default 4)")
    parser.add_argument("--only", help="comma-separated case ids")
    parser.add_argument("--min-pass-rate", type=float, help="exit 1 when the pass rate is lower (0-1)")
    parser.add_argument("--self-test", action="store_true", help="check the graders and exit")
    args = parser.parse_args()

    if args.self_test:
        return self_test()

    token = open(args.token_file).read().strip() if args.token_file else os.environ.get("EVAL_TOKEN", "").strip()
    if not token:
        sys.exit("Set EVAL_TOKEN or pass --token-file with a member JWT the API accepts.")
    dataset = json.load(open(os.path.join(HERE, "dataset.json")))
    cases = dataset["cases"]
    if args.only:
        wanted = set(args.only.split(","))
        cases = [c for c in cases if c["id"] in wanted]

    started = dt.datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    jobs = [(c, n) for c in cases for n in range(1, args.runs + 1)]
    print(f"Running {len(cases)} cases x {args.runs} runs = {len(jobs)} questions against {args.base_url} ...", flush=True)
    with futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
        results = list(pool.map(lambda job: run_case(args.base_url, token, *job), jobs))

    totals, by_case = summarize(cases, results)
    meta = {"started": started, "base_url": args.base_url, "runs_per_case": args.runs}
    report = markdown(meta, totals, cases, by_case)
    stamp = dt.datetime.now().strftime("%Y%m%d-%H%M%S")
    out = os.path.join(HERE, "results", stamp)
    os.makedirs(os.path.dirname(out), exist_ok=True)
    json.dump({"meta": meta, "totals": totals, "results": results}, open(out + ".json", "w"), indent=1)
    open(out + ".md", "w").write(report)
    print(report)
    print(f"Saved {out}.json and {out}.md")
    if args.min_pass_rate is not None and totals["pass_rate"] < args.min_pass_rate:
        sys.exit(1)


def self_test():
    case = {"route": "HANDBOOK", "facts": [["no charge", "$0"], ["re:\\$3(?![\\d.,])"]], "forbid": ["$250"]}
    ok = grade(case, "Vector Fallback Path (ChromaDB)", "Preventive care: No charge. Generic: $3 copay.")
    assert ok["passed"], ok
    assert not grade(case, "Graph Ontology Path (Neo4j)", "no charge, $3")["route_ok"]
    assert grade(case, "Vector Fallback Path (ChromaDB)", "no charge, $30 copay")["missing_facts"] == ["re:\\$3(?![\\d.,])"]
    assert grade(case, "Vector Fallback Path (ChromaDB)", "No charge, $3, but $250 copay")["forbidden_found"] == ["$250"]
    assert grade({"route": "ANY", "facts": [["it’s"]]}, "x", "IT'S covered")["passed"]
    print("self-test passed")


if __name__ == "__main__":
    main()
