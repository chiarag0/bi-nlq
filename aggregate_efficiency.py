"""
Aggrega i tempi grezzi prodotti da measure_efficiency.py.

Pipeline:
  1. per ogni domanda, il pool è l'insieme di tutti i candidati misurati
     (query corrette dei modelli + gold, trattata come un candidato qualsiasi)
  2. normalizzazione per round: poiché le misure sono interleaved, il k-esimo
     valore di times_ms di ogni candidato è stato misurato nello stesso
     momento. Per ogni round k si calcola la mediana dei candidati del pool e
     si divide il tempo di ciascun candidato per quella mediana: la deriva del
     sistema (frequenza CPU, carico) si cancella.
         rel_time = mediana sui round di (tempo_k / mediana_pool_k)
     rel_time < 1: più veloce della query tipica del pool; > 1: più lenta.
  3. per ogni (modello, configurazione, domanda): le repliche corrette sono
     aggregate con mediana o media geometrica (--rep-agg)
  4. riepiloghi per bucket di asse (overall, A*, B*, C*), in due scope:
       own    = tutte le domande corrette dal modello in quella configurazione
       common = solo le domande corrette da TUTTI i modelli in quella configurazione
     (i modelli meno accurati sono misurati su domande piu' facili: per
     confrontare modelli usa "common" o i confronti a coppie)
  5. confronti a coppie per configurazione, sulle sole domande corrette da
     entrambi i modelli: vittorie / pareggi / sconfitte su rel_time. Due
     candidati sono in pareggio se rel_time differisce meno di --tie-tol
     (relativa) oppure se i tempi assoluti differiscono meno di --tie-abs-ms.

rel_time dipende dalla composizione del pool: aggiungere un modello o una
configurazione cambia i valori di tutti. Va dichiarato in tesi.

Output: evaluated_benchmark_results/<modello>/evaluated_efficiency.jsonl con
record_type = question | axis_summary | pairwise.
"""
import argparse
import json
import math
from collections import Counter, defaultdict
from itertools import permutations
from pathlib import Path
from statistics import mean, median

FLOAT_ROUND_DECIMALS = 3
MIN_MS = 0.01  # evita divisioni per ~0 su query istantanee


def geomean(xs):
    return math.exp(mean(math.log(x) for x in xs))


REP_AGGS = {"median": median, "geomean": geomean}


def load_jsonl(path: Path):
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                yield json.loads(line)


def r(x):
    return None if x is None else round(x, FLOAT_ROUND_DECIMALS)


def load_candidates(paths) -> dict:
    """queryId -> lista di candidati con la serie dei tempi (uno per round)."""
    per_q = defaultdict(list)
    for path in paths:
        for e in load_jsonl(Path(path)):
            times = e.get("times_ms") or []
            if e.get("error") or not times:
                continue
            per_q[e["queryId"]].append({
                "source": e["source"],
                "model": e.get("model"),
                "condition": e.get("condition"),
                "times": [max(t, MIN_MS) for t in times],
            })
    return per_q


def add_relative_time(cands: list):
    """Calcola time (mediana assoluta) e rel_time (normalizzato per round).
    Restituisce (candidati validi, numero di candidati scartati)."""
    n_rounds = Counter(len(c["times"]) for c in cands).most_common(1)[0][0]
    valid = [c for c in cands if len(c["times"]) == n_rounds]
    pool_median = [median(c["times"][k] for c in valid) for k in range(n_rounds)]
    for c in valid:
        c["time"] = median(c["times"])
        c["rel"] = median(t / ref for t, ref in zip(c["times"], pool_median))
    return valid, len(cands) - len(valid)


def summarize(rows_by_q: dict, qids, benchmark: dict) -> list:
    buckets = defaultdict(list)
    for q in qids:
        rec = benchmark.get(q)
        if rec is None:
            continue
        for tag in ("overall", rec["axis_a"], rec["axis_b"], rec["axis_c"]):
            buckets[tag].append(rows_by_q[q])
    out = []
    for tag in sorted(buckets):
        rows = buckets[tag]
        out.append({
            "axis": tag,
            "n": len(rows),
            "rel_time_gmean": r(geomean([x["rel_time"] for x in rows])),
            "rel_time_median": r(median([x["rel_time"] for x in rows])),
            "time_median_ms": r(median([x["time_ms"] for x in rows])),
        })
    return out


def compare(a: dict, b: dict, tie_tol: float, tie_abs_ms: float) -> str:
    if abs(a["time_ms"] - b["time_ms"]) <= tie_abs_ms:
        return "tie"
    if abs(a["rel_time"] - b["rel_time"]) <= tie_tol * min(a["rel_time"], b["rel_time"]):
        return "tie"
    return "win" if a["rel_time"] < b["rel_time"] else "loss"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--measurements", nargs="+",
                        default=["evaluated_benchmark_results/efficiency_measurements.jsonl"],
                        help="uno o piu' file di misure (il pool e' costruito sull'unione)")
    parser.add_argument("--benchmark", default="benchmark.json")
    parser.add_argument("--evaluated-root", default="evaluated_benchmark_results")
    parser.add_argument("--rep-agg", choices=sorted(REP_AGGS), default="median",
                        help="come aggregare le repliche corrette di una domanda")
    parser.add_argument("--tie-tol", type=float, default=0.10,
                        help="tolleranza relativa su rel_time per il pareggio (default 10%%)")
    parser.add_argument("--tie-abs-ms", type=float, default=1.0,
                        help="tolleranza assoluta in ms per il pareggio")
    args = parser.parse_args()

    with open(args.benchmark, encoding="utf-8") as f:
        benchmark = {rec["id"]: rec for rec in json.load(f)}

    per_q = load_candidates(args.measurements)
    agg = REP_AGGS[args.rep_agg]

    dropped = 0
    for q in list(per_q):
        per_q[q], d = add_relative_time(per_q[q])
        dropped += d
    if dropped:
        print(f"[WARN] {dropped} candidati scartati: numero di round diverso dagli altri della domanda")

    gold = {}
    groups = defaultdict(list)  # (modello, condizione, domanda) -> [(time, rel)]
    for q, cands in per_q.items():
        for c in cands:
            if c["source"] == "gold":
                gold[q] = c
            else:
                groups[(c["model"], c["condition"], q)].append(c)

    # (modello, condizione) -> {queryId: riga}
    table = defaultdict(dict)
    for (model, cond, q), cs in groups.items():
        g = gold.get(q)
        table[(model, cond)][q] = {
            "queryId": q,
            "n_reps": len(cs),
            "time_ms": agg([c["time"] for c in cs]),
            "rel_time": agg([c["rel"] for c in cs]),
            "gold_ms": g["time"] if g else None,
            "gold_rel_time": g["rel"] if g else None,
        }

    models_by_cond = defaultdict(set)
    for (model, cond) in table:
        models_by_cond[cond].add(model)

    # domande corrette da tutti i modelli di una configurazione
    common = {}
    for cond, models in models_by_cond.items():
        sets = [set(table[(m, cond)]) for m in models]
        common[cond] = set.intersection(*sets) if sets else set()

    out_rows = defaultdict(list)  # modello -> righe

    for (model, cond), rows_by_q in sorted(table.items()):
        for q in sorted(rows_by_q):
            row = rows_by_q[q]
            rec = benchmark.get(q, {})
            out_rows[model].append({
                "model": model,
                "record_type": "question",
                "condition": cond,
                "queryId": q,
                "axis_a": rec.get("axis_a"),
                "axis_b": rec.get("axis_b"),
                "axis_c": rec.get("axis_c"),
                "n_reps": row["n_reps"],
                "time_ms": r(row["time_ms"]),
                "rel_time": r(row["rel_time"]),
                "gold_ms": r(row["gold_ms"]),
                "gold_rel_time": r(row["gold_rel_time"]),
                "rep_agg": args.rep_agg,
            })

        for scope, qids in (("own", rows_by_q.keys()), ("common", common[cond] & rows_by_q.keys())):
            for s in summarize(rows_by_q, qids, benchmark):
                out_rows[model].append({
                    "model": model,
                    "record_type": "axis_summary",
                    "condition": cond,
                    "scope": scope,
                    **s,
                    "rep_agg": args.rep_agg,
                })

    # confronti a coppie, per configurazione
    for cond, models in sorted(models_by_cond.items()):
        for a, b in permutations(sorted(models), 2):
            ta, tb = table[(a, cond)], table[(b, cond)]
            shared = set(ta) & set(tb)
            counts = {"win": 0, "tie": 0, "loss": 0}
            for q in shared:
                counts[compare(ta[q], tb[q], args.tie_tol, args.tie_abs_ms)] += 1
            out_rows[a].append({
                "model": a,
                "record_type": "pairwise",
                "condition": cond,
                "opponent": b,
                "n": len(shared),
                "wins": counts["win"],
                "ties": counts["tie"],
                "losses": counts["loss"],
                "tie_tol": args.tie_tol,
                "tie_abs_ms": args.tie_abs_ms,
                "rep_agg": args.rep_agg,
            })

    for model, rows in out_rows.items():
        out_dir = Path(args.evaluated_root) / model
        out_dir.mkdir(parents=True, exist_ok=True)
        out_file = out_dir / "evaluated_efficiency.jsonl"
        with open(out_file, "w", encoding="utf-8") as f:
            for row in rows:
                f.write(json.dumps(row, ensure_ascii=False) + "\n")
        print(f"[OK] {out_file}: {len(rows)} righe")

    missing_gold = sum(1 for q in per_q if q not in gold)
    if missing_gold:
        print(f"[WARN] {missing_gold} domande senza tempo valido per la gold (errore o timeout)")


if __name__ == "__main__":
    main()