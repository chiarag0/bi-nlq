"""
Dashboard live del benchmark bi-nlq.

Va messo nella stessa cartella di evaluate_results.py, benchmark.json,
gold_results.jsonl e live_dashboard.html (la root del progetto, dove stanno
anche benchmark_results/ e il test Maven).

    python live_dashboard.py            # poi apri http://localhost:8765
    python live_dashboard.py --port 9000 --reps 3

Legge benchmark_results/<modello>/benchmark_results_<condizione>.jsonl mentre
il test li scrive in append, e scora ogni riga con le stesse funzioni di
evaluate_results.py (stessa execution accuracy dello scoring finale).
Solo libreria standard.
"""
import argparse
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

import evaluate_results as ev

ROOT = Path(__file__).parent
RESULTS_DIR = Path("benchmark_results")
_cache = {}  # path -> (mtime, size, payload)


def load_json(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def load_gold(path):
    out = {}
    p = Path(path)
    if not p.exists():
        return out
    with open(p, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                e = json.loads(line)
                out[e["queryId"]] = e
    return out


def classify(entry, result):
    """Categoria dell'esito di una singola riga."""
    if result.ex_match:
        return "correct"
    err = entry.get("error") or ""
    if entry.get("sqlQuery") is None and entry.get("predRows") is None:
        if "not permitted" in err:
            return "refused"
        if "insufficient information" in err and "format" not in err:
            return "insufficient"
        if err.startswith("Benchmark exception"):
            return "exception"
        return "no_sql"
    if not result.valid_sql:
        return "sql_error"
    return "wrong_result"


def build_state(path: Path, reps_expected: int):
    benchmark = {r["id"]: r for r in load_json("benchmark.json")}
    gold = load_gold("gold_results.jsonl")

    latest = {}  # (qid, rep) -> entry, vale l'ultima riga
    order = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                e = json.loads(line)
            except json.JSONDecodeError:
                continue  # riga ancora in scrittura
            qid = e.get("queryId")
            if qid not in benchmark:
                continue
            key = (qid, e.get("rep", 0))
            if key not in latest:
                order.append(key)
            latest[key] = e

    rows = []
    for key in order:
        e = latest[key]
        qid, rep = key
        rec = benchmark[qid]
        g = gold.get(qid, {"rows": None, "error": "Not in gold results"})
        pred_rows = e.get("predRows")
        pred_error = e.get("error") if pred_rows is None else None
        res = ev.evaluate_question(rec, rep, g["rows"], g["error"], pred_rows, pred_error)
        tp, tr = ev.evaluate_tool_usage(rec, e.get("calledTools", []),
                                        e.get("semanticLevel"), e.get("mcpEnabled", False))
        rows.append({
            "queryId": qid, "rep": rep,
            "axis_a": rec["axis_a"], "axis_b": rec["axis_b"], "axis_c": rec["axis_c"],
            "question": e.get("nlQuery"),
            "sql": e.get("sqlQuery"),
            "gold_sql": rec.get("gold_sql"),
            "error": e.get("error"),
            "reason": res.reason,
            "ex": res.ex_match,
            "valid": res.valid_sql,
            "outcome": classify(e, res),
            "latency_ms": e.get("latencyMs"),
            "tokens": e.get("totalTokens"),
            "prompt_tokens": e.get("promptTokens"),
            "completion_tokens": e.get("completionTokens"),
            "tool_calls": e.get("toolCallCount"),
            "called_tools": e.get("calledTools") or [],
            "tool_precision": tp, "tool_recall": tr,
            "self_corrections": e.get("selfCorrectionAttempts"),
            "n_pred_rows": len(pred_rows) if pred_rows is not None else None,
        })

    first = latest[order[0]] if order else {}
    return {
        "file": str(path),
        "model": first.get("model"),
        "condition": first.get("condition"),
        "semanticLevel": first.get("semanticLevel"),
        "mcpEnabled": first.get("mcpEnabled"),
        "reps_expected": reps_expected,
        "benchmark": [{"id": r["id"], "a": r["axis_a"], "b": r["axis_b"], "c": r["axis_c"]}
                      for r in benchmark.values()],
        "rows": rows,
    }


def list_runs():
    runs = []
    if RESULTS_DIR.is_dir():
        for f in RESULTS_DIR.glob("*/benchmark_results_*.jsonl"):
            runs.append({"path": f.as_posix(), "model": f.parent.name,
                         "condition": ev.FILENAME_PATTERN.match(f.name).group(1),
                         "mtime": f.stat().st_mtime})
    runs.sort(key=lambda r: -r["mtime"])
    return runs


class Handler(BaseHTTPRequestHandler):
    reps = 3

    def log_message(self, *a):
        pass

    def send(self, code, body, ctype):
        data = body if isinstance(body, bytes) else body.encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        url = urlparse(self.path)
        q = parse_qs(url.query)
        try:
            if url.path in ("/", "/index.html"):
                self.send(200, (ROOT / "live_dashboard.html").read_bytes(), "text/html; charset=utf-8")
            elif url.path == "/api/runs":
                self.send(200, json.dumps(list_runs()), "application/json")
            elif url.path == "/api/state":
                path = Path(q["path"][0])
                # sicurezza: solo file dentro benchmark_results/
                if RESULTS_DIR.resolve() not in path.resolve().parents:
                    return self.send(403, '{"error":"path non consentito"}', "application/json")
                reps = int(q.get("reps", [self.reps])[0])
                st = path.stat()
                sig = (st.st_mtime, st.st_size, reps)
                cached = _cache.get(str(path))
                if not cached or cached[0] != sig:
                    cached = (sig, json.dumps(build_state(path, reps), ensure_ascii=False))
                    _cache[str(path)] = cached
                self.send(200, cached[1], "application/json")
            else:
                self.send(404, "not found", "text/plain")
        except Exception as ex:  # noqa: BLE001
            self.send(500, json.dumps({"error": str(ex)}), "application/json")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--reps", type=int, default=3, help="repliche attese per domanda (benchmark.reps-count)")
    args = ap.parse_args()
    Handler.reps = args.reps
    print(f"Dashboard su http://localhost:{args.port}  (Ctrl+C per fermare)")
    ThreadingHTTPServer(("127.0.0.1", args.port), Handler).serve_forever()


if __name__ == "__main__":
    main()
