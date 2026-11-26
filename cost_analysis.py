"""
Calcola il costo (USD) di ogni query del benchmark a partire dai token
registrati nei jsonl e dai prezzi di mercato in model_prices.json.

    costo = promptTokens * input_per_1m / 1e6 + completionTokens * output_per_1m / 1e6

Input : benchmark_results/<modello>/benchmark_results_<condizione>.jsonl
        (opzionale) evaluated_benchmark_results/<modello>/evaluated_<condizione>.jsonl
        per calcolare anche il costo per risposta corretta (ex_match)
Output: evaluated_benchmark_results/<modello>/evaluated_cost.jsonl
        con record_type = rep | summary, piu' una tabella riassuntiva a video.

Uso:
  python cost_analysis.py
  python cost_analysis.py --prices model_prices.json --only anthropic-claude-sonnet-5.5

Note:
- <modello> e' il nome della cartella (chiave in model_prices.json).
- Se un file e' stato rilanciato in append, vale l'ultima riga per (queryId, rep).
- Non distingue token in cache / reasoning: usa solo promptTokens e completionTokens.
- I modelli con prezzo null vengono saltati con un avviso.
"""
import argparse
import json
import re
from collections import defaultdict
from pathlib import Path
from statistics import mean

BENCHMARK_RESULTS = "benchmark_results"
EVALUATED_BENCHMARK_RESULTS = "evaluated_benchmark_results"
FILENAME_PATTERN = re.compile(r"^benchmark_results_(.+)\.jsonl$")
ROUND = 6


def load_jsonl(path: Path):
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                yield json.loads(line)
            except json.JSONDecodeError:
                continue  # riga ancora in scrittura


def load_prices(path: Path) -> dict:
    with open(path, encoding="utf-8") as f:
        raw = json.load(f)
    prices = {}
    for model, p in raw.items():
        if model.startswith("_"):
            continue
        pin, pout = p.get("input_per_1m"), p.get("output_per_1m")
        if pin is None or pout is None:
            print(f"[WARN] prezzo mancante per '{model}', salto")
            continue
        prices[model] = (float(pin), float(pout))
    return prices


def query_cost(prompt_tokens, completion_tokens, price_in, price_out):
    return ((prompt_tokens or 0) * price_in + (completion_tokens or 0) * price_out) / 1_000_000


def load_ex_match(model_dir: str, condition: str, evaluated_root: Path) -> dict:
    f = evaluated_root / model_dir / f"evaluated_{condition}.jsonl"
    if not f.exists():
        return {}
    return {(e["queryId"], e["rep"]): e.get("ex_match")
            for e in load_jsonl(f) if e.get("record_type") == "rep"}


def process(model_dir, condition, path, price_in, price_out, evaluated_root, only_ids):
    latest = {}
    for e in load_jsonl(path):
        qid = e.get("queryId")
        if qid is None or (only_ids and qid not in only_ids):
            continue
        latest[(qid, e.get("rep", 0))] = e

    ex = load_ex_match(model_dir, condition, evaluated_root)
    rows = []
    for (qid, rep), e in sorted(latest.items()):
        cost = query_cost(e.get("promptTokens"), e.get("completionTokens"), price_in, price_out)
        rows.append({
            "model": model_dir,
            "record_type": "rep",
            "queryId": qid,
            "condition": condition,
            "rep": rep,
            "promptTokens": e.get("promptTokens"),
            "completionTokens": e.get("completionTokens"),
            "cost_usd": round(cost, ROUND),
            "ex_match": ex.get((qid, rep)),
        })
    return rows


def summarize(model_dir, condition, rows):
    costs = [r["cost_usd"] for r in rows]
    total = sum(costs)
    correct = [r for r in rows if r["ex_match"]]
    has_ex = any(r["ex_match"] is not None for r in rows)
    return {
        "model": model_dir,
        "record_type": "summary",
        "condition": condition,
        "n": len(rows),
        "total_cost_usd": round(total, ROUND),
        "mean_cost_per_query_usd": round(mean(costs), ROUND) if costs else None,
        "cost_per_1000_queries_usd": round(mean(costs) * 1000, 4) if costs else None,
        "n_correct": len(correct) if has_ex else None,
        # costo totale speso diviso le risposte corrette (include il costo delle sbagliate)
        "cost_per_correct_usd": round(total / len(correct), ROUND) if has_ex and correct else None,
    }


def fmt(x, nd=4):
    return "-" if x is None else f"{x:.{nd}f}"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--prices", default="model_prices.json")
    ap.add_argument("--results-root", default=BENCHMARK_RESULTS)
    ap.add_argument("--evaluated-root", default=EVALUATED_BENCHMARK_RESULTS)
    ap.add_argument("--only", default=None, help="nomi cartella modello separati da virgola")
    ap.add_argument("--only-ids", default=None, help="queryId separati da virgola")
    args = ap.parse_args()

    prices = load_prices(Path(args.prices))
    only_models = {x.strip() for x in args.only.split(",")} if args.only else None
    only_ids = {x.strip() for x in args.only_ids.split(",")} if args.only_ids else None
    results_root, evaluated_root = Path(args.results_root), Path(args.evaluated_root)

    out_rows = defaultdict(list)
    summaries = []

    for model_dir in sorted(p for p in results_root.iterdir() if p.is_dir()):
        name = model_dir.name
        if only_models and name not in only_models:
            continue
        if name not in prices:
            print(f"[WARN] '{name}' non ha un prezzo valido in {args.prices}, salto")
            continue
        price_in, price_out = prices[name]

        for f in sorted(model_dir.glob("benchmark_results_*.jsonl")):
            condition = FILENAME_PATTERN.match(f.name).group(1)
            rows = process(name, condition, f, price_in, price_out, evaluated_root, only_ids)
            if not rows:
                continue
            summary = summarize(name, condition, rows)
            out_rows[name].extend(rows + [summary])
            summaries.append(summary)

    for model, rows in out_rows.items():
        out_dir = evaluated_root / model
        out_dir.mkdir(parents=True, exist_ok=True)
        out_file = out_dir / "evaluated_cost.jsonl"
        with open(out_file, "w", encoding="utf-8") as f:
            for r in rows:
                f.write(json.dumps(r, ensure_ascii=False) + "\n")
        print(f"[OK] {out_file}: {len(rows)} righe")

    if summaries:
        print(f"\n{'modello':<38}{'cond':<6}{'n':>6}{'tot $':>10}{'$/query':>11}{'$/1000':>10}{'$/corretta':>12}")
        for s in sorted(summaries, key=lambda s: (s["model"], s["condition"])):
            print(f"{s['model']:<38}{s['condition']:<6}{s['n']:>6}"
                  f"{fmt(s['total_cost_usd'], 3):>10}{fmt(s['mean_cost_per_query_usd'], 5):>11}"
                  f"{fmt(s['cost_per_1000_queries_usd'], 2):>10}{fmt(s['cost_per_correct_usd'], 5):>12}")


if __name__ == "__main__":
    main()
 