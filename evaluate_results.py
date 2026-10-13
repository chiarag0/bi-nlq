import argparse
import json
import re
from collections import Counter, defaultdict
from dataclasses import dataclass
from datetime import date, datetime
from decimal import Decimal
from pathlib import Path
from statistics import mean
from typing import Any, Optional

FLOAT_ROUND_DECIMALS = 2

EVALUATED_BENCHMARK_RESULTS = "evaluated_benchmark_results"
BENCHMARK_RESULTS = "benchmark_results"

FILENAME_PATTERN = re.compile(r"^benchmark_results_(.+)\.jsonl$")

# metriche per cui calcoliamo una media per domanda (sulle repliche) e poi
# una media per bucket di asse (sulle domande)
METRIC_FIELDS = [
    "ex_avg",
    "ex_at_k",
    "valid_rate",
    "tool_precision",
    "tool_recall",
    "prompt_tokens",
    "completion_tokens",
    "total_tokens",
    "latency_ms",
    "tool_call_count",
    "self_correction_attempts",
]


# media ignorando i None, oppure None se non ci sono valori
def safe_mean(values: list) -> Optional[float]:
    present = [v for v in values if v is not None]
    return round(mean(present), FLOAT_ROUND_DECIMALS) if present else None


def normalize_cell(v: Any) -> Any:
    if v is None:
        return None
    if isinstance(v, bool):
        return v
    if isinstance(v, int):
        return v
    if isinstance(v, (float, Decimal)):
        return round(float(v), FLOAT_ROUND_DECIMALS)
    if isinstance(v, (datetime, date)):
        return v.isoformat()
    if isinstance(v, dict):
        return tuple(sorted((k, normalize_cell(val)) for k, val in v.items()))
    if isinstance(v, list):
        return tuple(normalize_cell(val) for val in v)
    if isinstance(v, str):
        try:
            return round(float(v), FLOAT_ROUND_DECIMALS)
        except ValueError:
            return v.strip()
    return str(v)


def tolerance_columns(tolerance: Optional[dict]) -> set:
    if not tolerance:
        return set()
    return set(tolerance.get("columns", []))


def numeric_within_tolerance(gold_val: Any, pred_val: Any, tolerance: dict) -> bool:
    try:
        g = float(gold_val)
        p = float(pred_val)
    except (TypeError, ValueError):
        return False
    tol_type = tolerance.get("type", "absolute")
    tol_value = tolerance.get("value")
    if tol_value is None:
        return False
    diff = abs(p - g)
    if tol_type == "absolute":
        return diff <= tol_value
    if tol_type == "relative":
        if g == 0:
            return diff <= tol_value
        return diff / abs(g) <= tol_value
    return False


def row_matches(gold_row: dict, pred_row: dict, column_groups: Optional[list],
                tolerance: Optional[dict], exact_mode: bool) -> bool:
    """
    Confronta una riga gold con una riga predetta, per valore, ignorando i
    nomi di colonna tranne per capire quali valori sono soggetti a tolleranza
    numerica.

    - column_groups: lista di liste di nomi colonna gold; se presente, basta
      che uno dei gruppi sia soddisfatto (le colonne in tolerance vengono
      escluse dai gruppi e verificate separatamente).
    - tolerance: le colonne elencate in columns vengono confrontate
      numericamente entro la soglia indicata, non per uguaglianza.
    - exact_mode: True (match_type "exact") non ammette valori predetti extra
      non riconducibili a nessuna colonna gold; False (match_type
      "subset_ok") li tollera.
    """
    tol_cols = tolerance_columns(tolerance)
    tol_gold = {k: v for k, v in gold_row.items() if k in tol_cols}

    if column_groups:
        candidate_groups = []
        for group in column_groups:
            g_group = [c for c in group if c not in tol_cols]
            try:
                candidate_groups.append([normalize_cell(gold_row[c]) for c in g_group])
            except KeyError:
                continue  # nome colonna non presente nella gold row: gruppo mal scritto, si ignora
        if not candidate_groups:
            return False
    else:
        rest_gold = {k: v for k, v in gold_row.items() if k not in tol_cols}
        candidate_groups = [[normalize_cell(v) for v in rest_gold.values()]]

    pred_counter = Counter(normalize_cell(v) for v in pred_row.values())

    matched_leftover = None
    for group_values in candidate_groups:
        trial = pred_counter.copy()
        ok = True
        for v in group_values:
            if trial[v] > 0:
                trial[v] -= 1
            else:
                ok = False
                break
        if ok:
            matched_leftover = trial
            break
    if matched_leftover is None:
        return False

    remaining = []
    for val, cnt in matched_leftover.items():
        remaining.extend([val] * cnt)

    for gold_val in tol_gold.values():
        found_idx = None
        for i, val in enumerate(remaining):
            if numeric_within_tolerance(gold_val, val, tolerance):
                found_idx = i
                break
        if found_idx is None:
            return False
        remaining.pop(found_idx)

    if exact_mode and remaining:
        return False

    return True


def result_matches(gold_rows, pred_rows, column_groups: Optional[list], tolerance: Optional[dict],
                   order_sensitive: bool, exact_mode: bool) -> bool:
    if gold_rows is None or pred_rows is None:
        return False
    if len(gold_rows) != len(pred_rows):
        return False

    if order_sensitive:
        return all(row_matches(g, p, column_groups, tolerance, exact_mode)
                   for g, p in zip(gold_rows, pred_rows))

    used = [False] * len(pred_rows)
    for g in gold_rows:
        matched = False
        for i, p in enumerate(pred_rows):
            if not used[i] and row_matches(g, p, column_groups, tolerance, exact_mode):
                used[i] = True
                matched = True
                break
        if not matched:
            return False
    return True



@dataclass
class EvaluationResult:
    query_id: str
    rep: int
    valid_sql: bool
    ex_match: bool
    reason: str
    tool_precision: Optional[float] = None
    tool_recall: Optional[float] = None
    prompt_tokens: Optional[float] = None
    completion_tokens: Optional[float] = None
    total_tokens: Optional[float] = None
    latency_ms: Optional[float] = None
    tool_call_count: Optional[float] = None
    self_correction_attempts: Optional[float] = None


def evaluate_question(record: dict, rep: int, gold_rows, gold_error, pred_rows, pred_error) -> EvaluationResult:
    qid = record["id"]

    if pred_error is not None:
        return EvaluationResult(qid, rep, valid_sql=False, ex_match=False, reason=f"SQL error: {pred_error}")

    # None esplicito (JSON null) o campo assente -> default subset_ok
    match_type = record.get("match_type") or "subset_ok"
    order_sensitive = record.get("order_sensitive", False)
    tolerance = record.get("tolerance")
    column_groups = record.get("column_groups")

    # tutti i match_type richiedono che la gold query sia stata eseguita con successo
    if gold_error is not None:
        return EvaluationResult(qid, rep, valid_sql=True, ex_match=False,
                                reason=f"Gold query itself failed (fix benchmark): {gold_error}")

    if match_type == "exact":
        ok = result_matches(gold_rows, pred_rows, column_groups, tolerance, order_sensitive, exact_mode=True)
    elif match_type == "subset_ok":
        ok = result_matches(gold_rows, pred_rows, column_groups, tolerance, order_sensitive, exact_mode=False)
    else:
        return EvaluationResult(qid, rep, True, False, reason=f"Unknown match_type: {match_type}")

    return EvaluationResult(qid, rep, valid_sql=True, ex_match=ok, reason="ok" if ok else "mismatch")


def evaluate_tool_usage(record: dict, called_tools: list[str], semantic_level: Optional[str], mcp_enabled: bool) -> tuple[Optional[float], Optional[float]]:
    # rilevante solo per domande C1/C2 con relevant_tools annotati
    axis_c = record.get("axis_c")
    relevant_tools = set(record.get("relevant_tools") or [])

    if not mcp_enabled:
        return None, None

    # C0: tools mai rilevanti
    # C1: tools rilevanti solo con DDL (E5)
    # C2: tools rilevanti con DDL e full (E5 ed E6)
    called = set(called_tools or [])
    tools_needed = axis_c == "C2" or (axis_c == "C1" and semantic_level == "ddl")
    if not tools_needed:
        return (0.0 if called else 1.0), None
    if not relevant_tools:
        return None, None

    tp = len(relevant_tools & called)
    precision = tp / len(called) if called else 0.0
    recall = tp / len(relevant_tools)
    return precision, recall


# Media sulle repliche disponibili per una singola domanda (avg@k)
def query_metrics(results: list[EvaluationResult]) -> dict:
    return {
        "ex_avg": safe_mean([int(r.ex_match) for r in results]),
        "ex_at_k": int(any(r.ex_match for r in results)),
        "valid_rate": safe_mean([int(r.valid_sql) for r in results]),
        "tool_precision": safe_mean([r.tool_precision for r in results]),
        "tool_recall": safe_mean([r.tool_recall for r in results]),
        "prompt_tokens": safe_mean([r.prompt_tokens for r in results]),
        "completion_tokens": safe_mean([r.completion_tokens for r in results]),
        "total_tokens": safe_mean([r.total_tokens for r in results]),
        "latency_ms": safe_mean([r.latency_ms for r in results]),
        "tool_call_count": safe_mean([r.tool_call_count for r in results]),
        "self_correction_attempts": safe_mean([r.self_correction_attempts for r in results]),
    }


def evaluate_one_file(benchmark: dict, gold_results: dict, eval_log: Path,
                      condition: str, model_dir_name: str) -> None:
    out_lines = []
    per_query_results: dict[str, list[EvaluationResult]] = defaultdict(list)
    n_lines = 0
    n_matched = 0
    model_label = None

    with open(eval_log, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            n_lines += 1
            entry = json.loads(line)

            if model_label is None:
                model_label = entry.get("model", model_dir_name)

            qid = entry.get("queryId")
            if qid is None or qid not in benchmark:
                continue  # riga non appartenente al benchmark (o header mancante)
            n_matched += 1

            record = benchmark[qid]
            rep = entry.get("rep", 1)
            gold_entry = gold_results.get(qid, {"rows": None, "error": "Not in gold results"})

            pred_error_from_log = entry.get("error")
            pred_rows = entry.get("predRows")
            pred_error = pred_error_from_log if pred_rows is None else None

            result = evaluate_question(record, rep, gold_entry["rows"], gold_entry["error"], pred_rows, pred_error)
            tp, tr = evaluate_tool_usage(
                record,
                entry.get("calledTools", []),
                entry.get("semanticLevel"),
                entry.get("mcpEnabled", False),
            )
            result.tool_precision, result.tool_recall = tp, tr
            result.prompt_tokens = entry.get("promptTokens")
            result.completion_tokens = entry.get("completionTokens")
            result.total_tokens = entry.get("totalTokens")
            result.latency_ms = entry.get("latencyMs")
            result.tool_call_count = entry.get("toolCallCount")
            result.self_correction_attempts = entry.get("selfCorrectionAttempts")
            per_query_results[qid].append(result)

            out_lines.append({
                "model": model_label,
                "record_type": "rep",
                "queryId": qid,
                "condition": condition,
                "rep": rep,
                "axis_a": record["axis_a"],
                "axis_b": record["axis_b"],
                "axis_c": record["axis_c"],
                "valid_sql": result.valid_sql,
                "ex_match": result.ex_match,
                "reason": result.reason,
                "tool_precision": result.tool_precision,
                "tool_recall": result.tool_recall,
                "promptTokens": result.prompt_tokens,
                "completionTokens": result.completion_tokens,
                "totalTokens": result.total_tokens,
                "latencyMs": result.latency_ms,
                "toolCallCount": result.tool_call_count,
                "selfCorrectionAttempts": result.self_correction_attempts,
            })

    if n_matched == 0:
        print(f"[SKIP] {eval_log}: nessuna riga valida trovata")
        return

    # primo livello di aggregazione: per domanda (avg@k sulle repliche)
    aggregated_rows = []
    query_agg: dict[str, dict] = {}

    for qid, results in per_query_results.items():
        record = benchmark[qid]
        metrics = query_metrics(results)
        query_agg[qid] = metrics

        aggregated_rows.append({
            "model": model_label,
            "record_type": "aggregate",
            "queryId": qid,
            "condition": condition,
            "n_reps": len(results),
            "axis_a": record["axis_a"],
            "axis_b": record["axis_b"],
            "axis_c": record["axis_c"],
            **metrics,
        })

    # secondo livello di aggregazione: per bucket di asse (media sulle domande del bucket)
    per_axis_values: dict[str, dict[str, list]] = defaultdict(lambda: defaultdict(list))
    per_axis_n: dict[str, int] = defaultdict(int)

    for qid, metrics in query_agg.items():
        record = benchmark[qid]
        bucket_tags = [
            "overall",
            f"{record['axis_a']}",
            f"{record['axis_b']}",
            f"{record['axis_c']}",
        ]
        for tag in bucket_tags:
            per_axis_n[tag] += 1
            for field in METRIC_FIELDS:
                val = metrics[field]
                if val is not None:
                    per_axis_values[tag][field].append(val)

    axis_summary_rows = []
    for tag in sorted(per_axis_n):
        summary = {
            "model": model_label,
            "record_type": "axis_summary",
            "condition": condition,
            "axis": tag,
            "n": per_axis_n[tag],
        }
        for field in METRIC_FIELDS:
            values = per_axis_values[tag][field]
            summary[field] = round(mean(values), FLOAT_ROUND_DECIMALS) if values else None
        axis_summary_rows.append(summary)

    out_dir = Path(EVALUATED_BENCHMARK_RESULTS) / model_dir_name
    out_dir.mkdir(parents=True, exist_ok=True)
    out_file = out_dir / f"evaluated_{condition}.jsonl"

    with open(out_file, "w", encoding="utf-8") as f:
        for row in out_lines + aggregated_rows + axis_summary_rows:
            f.write(json.dumps(row, ensure_ascii=False) + "\n")



def discover_eval_logs(results_root: Path) -> list[tuple[str, str, Path]]:
    found = []
    if not results_root.is_dir():
        return found
    for model_dir in sorted(results_root.iterdir()):
        if not model_dir.is_dir():
            continue
        for f in sorted(model_dir.glob("benchmark_results_*.jsonl")):
            m = FILENAME_PATTERN.match(f.name)
            if m:
                found.append((model_dir.name, m.group(1), f))
    return found


def load_jsonl_by_id(path: str) -> dict:
    out = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            entry = json.loads(line)
            out[entry["queryId"]] = entry
    return out

def cmd_evaluate(args):
    # trasforma la lista di record in un dict indicizzato per id
    benchmark = {r["id"]: r for r in json.load(open(args.benchmark, encoding="utf-8"))}
    gold_results = load_jsonl_by_id(args.gold_results)

    if args.only:
        only_path = Path(args.only)
        m = FILENAME_PATTERN.match(only_path.name)
        if not m:
            raise ValueError(f"Nome file inatteso: {only_path.name} (atteso benchmark_results_<condition>.jsonl)")
        condition = m.group(1)
        model_dir_name = only_path.parent.name
        evaluate_one_file(benchmark, gold_results, only_path, condition, model_dir_name)
        return

    logs = discover_eval_logs(Path(BENCHMARK_RESULTS))
    if not logs:
        print(f"Nessun file trovato in {BENCHMARK_RESULTS}/<model>/benchmark_results_*.jsonl")
        return

    for model_dir_name, condition, path in logs:
        evaluate_one_file(benchmark, gold_results, path, condition, model_dir_name)





# prepara cli
def main():
    parser = argparse.ArgumentParser()

    parser.add_argument("--benchmark", default="benchmark.json")
    parser.add_argument("--gold-results", default="gold_results.jsonl")
    parser.add_argument("--only", default=None,
                        help="scora solo questo file invece di scansionare tutto benchmark_results/")

    args = parser.parse_args()
    cmd_evaluate(args)


if __name__ == "__main__":
    main()