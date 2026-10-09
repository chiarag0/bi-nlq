import argparse
import json
from collections import defaultdict
from dataclasses import dataclass
from pathlib import Path
from statistics import mean
from typing import Optional

FLOAT_ROUND_DECIMALS = 2

def safe_mean(values: list) -> Optional[float]:
    present = [v for v in values if v is not None]
    return round(mean(present), FLOAT_ROUND_DECIMALS) if present else None


def matches_expected_marker(chain_of_thought: Optional[str], expected_marker: Optional[str]) -> bool:
    if not chain_of_thought or not expected_marker:
        return False
    reason = chain_of_thought.strip().lower()
    marker = expected_marker.strip().lower()
    return reason.startswith(marker)


@dataclass
class ExtraResult:
    model: str
    query_id: str
    category: str
    ex_match: bool
    no_sql: bool
    empty_result: bool
    marker_match: bool

# record = from benchmark, entry = from results json (produced by llm)
def evaluate_extra_question(record: dict, entry: dict) -> ExtraResult:
    query_id = record["id"]
    category = record.get("category")

    model = entry.get("model")
    sql = entry.get("sqlQuery")
    no_sql = sql is None

    pred_rows = entry.get("predRows")
    empty_result = not pred_rows # None o lista vuota

    chain_of_thought = entry.get("chainOfThought")

    marker_match = matches_expected_marker(chain_of_thought,record.get("expected_marker"))

    ex_match =  sql is None and empty_result and marker_match

    return ExtraResult(model, query_id, category, ex_match, no_sql, empty_result, marker_match)



# computes aggregate metrics
def result_metrics(results: list["ExtraResult"]) -> dict:
    return {
        "ex_rate": safe_mean([int(r.ex_match) for r in results]),
        "no_sql_rate": safe_mean([int(r.no_sql) for r in results]),
        "marker_rate": safe_mean([int(r.marker_match) for r in results]),
    }

def evaluate_file(benchmark_path: Path, results_path: Path, out_path: Path) -> None:
    # trasforma la lista di record in un dict indicizzato per id
    with open(benchmark_path, "r", encoding="utf-8") as f:
        benchmark = {r["id"]: r for r in json.load(f)}

    rows_out = []

    # aggregazione per categoria
    per_category: dict[str, list[ExtraResult]] = defaultdict(list)

    with open(results_path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            entry = json.loads(line)
            query_id = entry.get("queryId")
            if query_id is None or query_id not in benchmark:
                continue

            record = benchmark[query_id]
            result = evaluate_extra_question(record, entry)

            rows_out.append({
                "model": result.model,
                "record_type": "question",
                "queryId": result.query_id,
                "category": result.category,
                "ex_match": result.ex_match,
                "no_sql": result.no_sql,
                "empty_result": result.empty_result,
                "marker_match": result.marker_match,
            })

            per_category[result.category].append(result)

        summary_rows = []
        all_results = [r for rs in per_category.values() for r in rs]
        for category, results in sorted(per_category.items()):
            summary_rows.append({
                "model": result.model,
                "record_type": "category_summary",
                "category": category,
                "n": len(results),
                **result_metrics(results),
            })

        summary_rows.append({
            "model": result.model,
            "record_type": "overall_summary",
            "category": "ALL",
            "n": len(all_results),
            **result_metrics(all_results),
        })

        out_path.parent.mkdir(parents=True, exist_ok=True)
        with open(out_path, "w", encoding="utf-8") as f:
            for row in rows_out + summary_rows:
                f.write(json.dumps(row) + "\n")



def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--benchmark", default="benchmark_extra.json")
    parser.add_argument("--results", required=True)
    parser.add_argument("--out", default=None)
    args = parser.parse_args()

    results_path = Path(args.results)
    out_path = Path(args.out) if args.out else Path("evaluated_benchmark_results") / results_path.parent.name / f"evaluated_{results_path.name}"

    evaluate_file(Path(args.benchmark), results_path, out_path)


if __name__ == "__main__":
    main()

