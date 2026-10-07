"""
Misura l'execution time (EXPLAIN ANALYZE, TIMING OFF) delle query SQL generate
dai modelli e corrette (ex_match=true), piu' la gold SQL, per ogni domanda.

Per ogni domanda il pool di candidati contiene:
  - la gold_sql (riferimento, non garantito ottimale)
  - ogni sqlQuery con ex_match=true di ogni (modello, configurazione, rep)
I duplicati non vengono eliminati: ogni candidato è misurato separatamente.

Le misure sono interleaved: a ogni round tutti i candidati della domanda sono
eseguiti una volta, in ordine casuale, cosi' la deriva del carico colpisce
tutti allo stesso modo. I primi --warmup round sono scartati.

Output: una riga JSONL per candidato in
  evaluated_benchmark_results/efficiency_measurements.jsonl
con i tempi grezzi (times_ms). L'aggregazione (mediana/media, ranking,
normalizzazione) si fa in uno script separato.

Il file è riprendibile: le domande già presenti nell'output vengono saltate.

Uso:
  PGPASSWORD=... python measure_efficiency.py
  python measure_efficiency.py --only Q001,Q002 --runs 10
"""
import argparse
import json
import random
import re
from collections import defaultdict
from pathlib import Path

import psycopg

BENCHMARK_RESULTS = "benchmark_results"
EVALUATED_BENCHMARK_RESULTS = "evaluated_benchmark_results"
RESULT_PATTERN = re.compile(r"^benchmark_results_(.+)\.jsonl$")


def load_jsonl(path: Path):
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                yield json.loads(line)


def collect_candidates(results_root: Path, evaluated_root: Path, benchmark: dict) -> dict:
    candidates = defaultdict(list)

    for model_dir in sorted(p for p in results_root.iterdir() if p.is_dir()):
        for res_file in sorted(model_dir.glob("benchmark_results_*.jsonl")):
            condition = RESULT_PATTERN.match(res_file.name).group(1)
            eval_file = evaluated_root / model_dir.name / f"evaluated_{condition}.jsonl"
            if not eval_file.exists():
                print(f"[WARN] manca {eval_file}, salto {res_file}")
                continue

            # se il file e' stato rilanciato in append, vale l'ultima riga per (queryId, rep)
            sql_by_key = {}
            for e in load_jsonl(res_file):
                if e.get("queryId") in benchmark:
                    sql_by_key[(e["queryId"], e.get("rep", 1))] = e.get("sqlQuery")

            ex_by_key = {}
            for e in load_jsonl(eval_file):
                if e.get("record_type") == "rep":
                    ex_by_key[(e["queryId"], e["rep"])] = e.get("ex_match")

            for (qid, rep), ex_match in ex_by_key.items():
                sql = sql_by_key.get((qid, rep))
                if ex_match and sql:
                    candidates[qid].append({
                        "source": "model",
                        "model": model_dir.name,
                        "condition": condition,
                        "rep": rep,
                        "sql": sql,
                    })

    # la gold si aggiunge solo alle domande con almeno una query corretta
    for qid in candidates:
        gold = benchmark[qid].get("gold_sql")
        if gold:
            candidates[qid].append({
                "source": "gold", "model": None, "condition": None, "rep": None, "sql": gold,
            })
    return candidates


def explain_ms(conn, sql: str) -> float:
    query = "EXPLAIN (ANALYZE, TIMING OFF, FORMAT JSON) " + sql.strip().rstrip(";")
    with conn.cursor() as cur:
        cur.execute(query)
        plan = cur.fetchone()[0]
    if isinstance(plan, str):
        plan = json.loads(plan)
    return plan[0]["Execution Time"]


def measure_question(conn, cands: list, warmup: int, runs: int, rng: random.Random):
    times = [[] for _ in cands]
    errors = [None] * len(cands)
    alive = set(range(len(cands)))

    for round_idx in range(warmup + runs):
        # interleaving
        order = list(alive)
        rng.shuffle(order)
        for i in order:
            try:
                t = explain_ms(conn, cands[i]["sql"])
            except Exception as e:
                errors[i] = str(e).strip()
                alive.discard(i)
                continue
            if round_idx >= warmup:
                times[i].append(t)
    return times, errors


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--benchmark", default="benchmark.json")
    parser.add_argument("--results-root", default=BENCHMARK_RESULTS)
    parser.add_argument("--evaluated-root", default=EVALUATED_BENCHMARK_RESULTS)
    parser.add_argument("--out", default=str(Path(EVALUATED_BENCHMARK_RESULTS) / "efficiency_measurements.jsonl"))
    parser.add_argument("--dsn", default="host=localhost port=5432 dbname=sport85-bi user=postgres",
                        help="password via variabile d'ambiente PGPASSWORD")
    parser.add_argument("--warmup", type=int, default=10, help="round iniziali scartati")
    parser.add_argument("--runs", type=int, default=25, help="round misurati per candidato")
    parser.add_argument("--timeout", default="60s", help="statement_timeout")
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--only", default=None, help="queryId separati da virgola")
    args = parser.parse_args()

    with open(args.benchmark, encoding="utf-8") as f:
        benchmark = {r["id"]: r for r in json.load(f)}

    candidates = collect_candidates(Path(args.results_root), Path(args.evaluated_root), benchmark)

    only = {x.strip() for x in args.only.split(",")} if args.only else None
    out_path = Path(args.out)
    out_path.parent.mkdir(parents=True, exist_ok=True)

    done = set()
    if out_path.exists():
        done = {e["queryId"] for e in load_jsonl(out_path)}

    todo = [q for q in sorted(candidates) if q not in done and (only is None or q in only)]
    print(f"{len(todo)} domande da misurare ({len(done)} gia' presenti)")

    conn = psycopg.connect(args.dsn, autocommit=True)
    conn.execute("SET jit = off")
    conn.execute(f"SET statement_timeout = '{args.timeout}'")
    conn.execute("SET default_transaction_read_only = on")

    rng = random.Random(args.seed)

    with open(out_path, "a", encoding="utf-8") as out:
        for n, qid in enumerate(todo, 1):
            cands = candidates[qid]
            print(f"[{n}/{len(todo)}] {qid}: {len(cands)} candidati")
            times, errors = measure_question(conn, cands, args.warmup, args.runs, rng)
            for cand, t, err in zip(cands, times, errors):
                out.write(json.dumps({
                    "queryId": qid,
                    "source": cand["source"],
                    "model": cand["model"],
                    "condition": cand["condition"],
                    "rep": cand["rep"],
                    "sql": cand["sql"],
                    "times_ms": t,
                    "error": err,
                }, ensure_ascii=False) + "\n")
            out.flush()

    conn.close()


if __name__ == "__main__":
    main()