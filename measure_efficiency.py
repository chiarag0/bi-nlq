"""
Misura l'execution time (EXPLAIN ANALYZE, TIMING OFF) delle query SQL generate
dai modelli e corrette (ex_match=true), più la gold SQL, per ogni domanda.

Per ogni domanda il pool di candidati contiene:
  - la gold_sql (riferimento, non garantito ottimale)
  - ogni sqlQuery con ex_match=true di ogni (modello, configurazione, rep)

I duplicati SQL non vengono eliminati: ogni candidato è misurato separatamente.

Le misure sono interleaved: a ogni round tutti i candidati della domanda sono
eseguiti una volta, in ordine casuale, così la deriva del carico colpisce
tutti allo stesso modo. I primi --warmup round sono scartati.

OUTPUT:
  evaluated_benchmark_results/efficiency_measurements.jsonl

Una riga JSONL per candidato, contenente i tempi grezzi (times_ms).

PERSISTENZA:
  - Append: non sovrascrive i risultati precedenti.
  - Flush dopo ogni candidato scritto.
  - Salta i candidati già presenti nel file.
  - Permette di riprendere un benchmark interrotto.

NOTA:
  I risultati di una domanda vengono salvati quando tutti i suoi candidati
  hanno terminato le misurazioni. Un'interruzione durante una domanda comporta
  la perdita delle sole misurazioni parziali di quella domanda.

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
    """Legge un file JSONL."""
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                yield json.loads(line)


def candidate_key(record: dict) -> tuple:
    """
    Identifica univocamente un candidato.

    La chiave distingue anche repliche dello stesso modello e configurazione.
    """
    return (
        record.get("queryId"),
        record.get("source"),
        record.get("model"),
        record.get("condition"),
        record.get("rep"),
    )


def load_completed_candidates(out_path: Path) -> set:
    """
    Legge i candidati già presenti nel file dei risultati.

    Le righe già salvate vengono utilizzate per evitare misurazioni duplicate
    quando si riprende un benchmark interrotto.
    """
    completed = set()

    if not out_path.exists():
        return completed

    with open(out_path, encoding="utf-8") as f:
        for line_number, line in enumerate(f, 1):
            line = line.strip()

            if not line:
                continue

            try:
                record = json.loads(line)
                completed.add(candidate_key(record))

            except json.JSONDecodeError:
                print(
                    f"[WARN] Riga JSON non valida in {out_path}, "
                    f"linea {line_number}. Ignorata."
                )

    return completed


def collect_candidates(
        results_root: Path,
        evaluated_root: Path,
        benchmark: dict
) -> dict:

    candidates = defaultdict(list)

    for model_dir in sorted(p for p in results_root.iterdir() if p.is_dir()):

        for res_file in sorted(model_dir.glob("benchmark_results_*.jsonl")):

            condition = RESULT_PATTERN.match(res_file.name).group(1)

            eval_file = (
                    evaluated_root
                    / model_dir.name
                    / f"evaluated_{condition}.jsonl"
            )

            if not eval_file.exists():
                print(f"[WARN] manca {eval_file}, salto {res_file}")
                continue

            # Se il file è stato rilanciato in append,
            # vale l'ultima riga per (queryId, rep).
            sql_by_key = {}

            for e in load_jsonl(res_file):
                if e.get("queryId") in benchmark:
                    sql_by_key[
                        (e["queryId"], e.get("rep", 1))
                    ] = e.get("sqlQuery")

            ex_by_key = {}

            for e in load_jsonl(eval_file):
                if e.get("record_type") == "rep":
                    ex_by_key[
                        (e["queryId"], e["rep"])
                    ] = e.get("ex_match")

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

    # La gold si aggiunge solo alle domande con almeno una query corretta.
    for qid in candidates:

        gold = benchmark[qid].get("gold_sql")

        if gold:
            candidates[qid].append({
                "source": "gold",
                "model": None,
                "condition": None,
                "rep": None,
                "sql": gold,
            })

    return candidates


def explain_ms(conn, sql: str) -> float:

    query = (
            "EXPLAIN (ANALYZE, TIMING OFF, FORMAT JSON) "
            + sql.strip().rstrip(";")
    )

    with conn.cursor() as cur:
        cur.execute(query)
        plan = cur.fetchone()[0]

    if isinstance(plan, str):
        plan = json.loads(plan)

    return plan[0]["Execution Time"]


def measure_question(
        conn,
        cands: list,
        warmup: int,
        runs: int,
        rng: random.Random
):
    """
    Misura tutti i candidati di una domanda con esecuzioni interleaved.

    I candidati che generano errori vengono esclusi dai round successivi.
    """

    times = [[] for _ in cands]
    errors = [None] * len(cands)

    alive = set(range(len(cands)))

    for round_idx in range(warmup + runs):

        # Interleaving: ordine casuale a ogni round.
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

    parser.add_argument(
        "--benchmark",
        default="benchmark.json"
    )

    parser.add_argument(
        "--results-root",
        default=BENCHMARK_RESULTS
    )

    parser.add_argument(
        "--evaluated-root",
        default=EVALUATED_BENCHMARK_RESULTS
    )

    parser.add_argument(
        "--out",
        default=str(
            Path(EVALUATED_BENCHMARK_RESULTS)
            / "efficiency_measurements.jsonl"
        )
    )

    parser.add_argument(
        "--dsn",
        default="host=localhost port=5432 dbname=sport85-bi user=postgres",
        help="password via variabile d'ambiente PGPASSWORD"
    )

    parser.add_argument(
        "--warmup",
        type=int,
        default=10,
        help="round iniziali scartati"
    )

    parser.add_argument(
        "--runs",
        type=int,
        default=25,
        help="round misurati per candidato"
    )

    parser.add_argument(
        "--timeout",
        default="60s",
        help="statement_timeout"
    )

    parser.add_argument(
        "--seed",
        type=int,
        default=42
    )

    parser.add_argument(
        "--only",
        default=None,
        help="queryId separati da virgola"
    )

    args = parser.parse_args()

    # --------------------------------------------------------
    # Caricamento benchmark
    # --------------------------------------------------------

    with open(args.benchmark, encoding="utf-8") as f:
        benchmark = {
            r["id"]: r
            for r in json.load(f)
        }

    # --------------------------------------------------------
    # Raccolta candidati
    # --------------------------------------------------------

    candidates = collect_candidates(
        Path(args.results_root),
        Path(args.evaluated_root),
        benchmark
    )

    # --------------------------------------------------------
    # Filtro domande
    # --------------------------------------------------------

    only = (
        {x.strip() for x in args.only.split(",")}
        if args.only
        else None
    )

    todo = [
        q
        for q in sorted(candidates)
        if only is None or q in only
    ]

    # --------------------------------------------------------
    # File output e ripresa
    # --------------------------------------------------------

    out_path = Path(args.out)
    out_path.parent.mkdir(parents=True, exist_ok=True)

    completed = load_completed_candidates(out_path)

    print(f"Domande da considerare: {len(todo)}")
    print(f"Candidati già misurati: {len(completed)}")

    # --------------------------------------------------------
    # Connessione database
    # --------------------------------------------------------

    conn = psycopg.connect(
        args.dsn,
        autocommit=True
    )

    conn.execute("SET jit = off")
    conn.execute(
        f"SET statement_timeout = '{args.timeout}'"
    )
    conn.execute(
        "SET default_transaction_read_only = on"
    )

    rng = random.Random(args.seed)

    # --------------------------------------------------------
    # Misurazione
    # --------------------------------------------------------

    try:

        with open(out_path, "a", encoding="utf-8") as out:

            for n, qid in enumerate(todo, 1):

                # Esclude i candidati già misurati.
                pending = [
                    cand
                    for cand in candidates[qid]
                    if candidate_key({
                        "queryId": qid,
                        **cand
                    }) not in completed
                ]

                if not pending:
                    print(
                        f"[{n}/{len(todo)}] {qid}: "
                        "tutti i candidati già misurati, salto"
                    )
                    continue

                print(
                    f"[{n}/{len(todo)}] {qid}: "
                    f"{len(pending)} candidati da misurare"
                )

                # Misurazione interleaved.
                times, errors = measure_question(
                    conn,
                    pending,
                    args.warmup,
                    args.runs,
                    rng
                )

                # ------------------------------------------------
                # Salvataggio progressivo per candidato
                # ------------------------------------------------

                for cand, t, err in zip(pending, times, errors):

                    record = {
                        "queryId": qid,
                        "source": cand["source"],
                        "model": cand["model"],
                        "condition": cand["condition"],
                        "rep": cand["rep"],
                        "sql": cand["sql"],
                        "times_ms": t,
                        "error": err,
                    }

                    out.write(
                        json.dumps(
                            record,
                            ensure_ascii=False
                        ) + "\n"
                    )

                    out.flush()
                    completed.add(candidate_key(record))


    finally:
        conn.close()

    print(f"\nRisultati salvati in: {out_path}")
    print(f"Candidati complessivamente presenti: {len(completed)}")


if __name__ == "__main__":
    main()