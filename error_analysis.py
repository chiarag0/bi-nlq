"""
Analisi degli errori di bi-nlq (script separato e sperimentale).

Non modifica nulla del codice ufficiale: importa solo funzioni di
evaluate_results.py (row_matches, normalize_cell, evaluate_question, ...) e
legge i file gia' prodotti: benchmark.json, gold_results.jsonl,
benchmark_results/<modello>/benchmark_results_<cond>.jsonl.
ex_match resta quello di evaluate_results: qui non si ridefinisce la correttezza.

1) CATEGORIE DI ESITO (per ogni replica)
   macro        outcome             significato
   correct      correct             risultato uguale alla gold
   wrong_answer wrong_result        SQL valido ma risultato diverso
   sql_error    sql_error           SQL non eseguibile (anche dopo self-correction)
   no_answer    refused             il modello ha rifiutato ("non consentita")
                insufficient        "informazioni insufficienti"
                no_sql_format       nessun blocco SQL / formato non rispettato
                exception           eccezione nel runner
                blocked_unsafe      bloccata da QueryService ("Unsafe SQL detected")
   gold_error   gold_error          gold assente o non eseguibile: esclusa dalle statistiche

2) SOLO PER wrong_answer (la gravita' dell'errore)
   - row_precision / row_recall / row_delta / dup_rows / spurious_rows
     (ordine ignorato; dup = duplicato di una riga gold gia' abbinata, cioe' fan-out)
   - grp_*  : GROUP BY a due livelli, solo se la gold ha >= 2 righe e almeno una
              colonna "valore" oltre alla chiave. Prima si abbinano le righe per
              chiave (per valore, a prescindere dal nome colonna), poi:
                grp_key_precision / grp_key_recall : copertura dei gruppi
                grp_missing / grp_extra / grp_dup  : gruppi mancanti / extra / duplicati
                grp_cell_accuracy                  : frazione di celle-valore corrette
                                                     nei gruppi in comune
                grp_fully_correct_share            : frazione di gruppi in comune
                                                     con tutte le celle corrette
              Se la gold ha column_groups si prende il gruppo piu' favorevole al modello.
              La chiave e' dedotta: il piu' corto prefisso delle colonne gold (in ordine
              di SELECT) con valori unici, senza decimali. Sovrascrivibile con --overrides.
   - value_* : errore sul valore, solo se gold e pred sono entrambe 1x1 numeriche
               (nessun allineamento di colonne necessario)

3) TABELLE (solo wrong_answer: negli sql_error non c'e' un risultato da valutare)
   table_recall: frazione delle tabelle richieste dalla domanda che la query usa
   (tables_missing elenca quelle mancanti). La precision non e' calcolata: un join
   in piu' non e' di per se' un errore. Le tabelle richieste sono estratte dalla gold_sql (FROM/JOIN);
   sovrascrivibili con --overrides. Limiti: i join con la virgola (FROM a, b) non
   sono riconosciuti; la gold puo' fare join non indispensabili (es. per il nome),
   quindi guardare tables_missing e correggere con --overrides dove serve.

Output: error_analysis_results/<modello>/error_analysis_<cond>.jsonl
        (record_type = rep | summary)

Uso:
  python error_analysis.py
  python error_analysis.py --only benchmark_results/<modello>/benchmark_results_E1.jsonl

--overrides (opzionale), json:
  {"Q056": {"keys": ["division"], "tables": ["shift", "division"]}}
  keys   = colonne GOLD che identificano il gruppo (altrimenti dedotte)
  tables = tabelle richieste dalla domanda (altrimenti dedotte dalla gold_sql)
"""
import argparse
import json
import re
from collections import Counter, defaultdict
from pathlib import Path
from statistics import mean, median
from typing import Any, Optional

import evaluate_results as ev

OUT_ROOT = "error_analysis_results"
EPS = 1e-9
DEFAULT_TABLES = "employee,justification,shift,activity,clocking,breakdown,division,balance,demand,kpi"

OUTCOME_TO_MACRO = {
    "correct": "correct",
    "wrong_result": "wrong_answer",
    "sql_error": "sql_error",
    "refused": "no_answer",
    "insufficient": "no_answer",
    "no_sql_format": "no_answer",
    "exception": "no_answer",
    "blocked_unsafe": "no_answer",
    "gold_error": "gold_error",
}


def r(x: Optional[float], nd: int = 4) -> Optional[float]:
    return None if x is None else round(x, nd)


# ---------------------------------------------------------------- categorie

def classify(entry: dict, res) -> str:
    """Stessa logica di live_dashboard.classify, piu' blocked_unsafe."""
    if res.ex_match:
        return "correct"
    err = entry.get("error") or ""
    if entry.get("sqlQuery") is None and entry.get("predRows") is None:
        if "Unsafe SQL detected" in err:
            return "blocked_unsafe"
        if "not permitted" in err:
            return "refused"
        # attenzione: "information" contiene "format", quindi si controlla il messaggio esatto
        if "format not followed" in err:
            return "no_sql_format"
        if "insufficient information" in err:
            return "insufficient"
        if err.startswith("Benchmark exception"):
            return "exception"
        return "no_sql_format"
    if not res.valid_sql:
        return "sql_error"
    return "wrong_result"


# ---------------------------------------------------------------- righe

def precision_recall(tp: int, n_pred: int, n_gold: int) -> tuple[float, float]:
    # convenzioni: gold vuota -> recall 1; pred vuota con gold non vuota -> precision 0
    recall = 1.0 if n_gold == 0 else tp / n_gold
    if n_pred == 0:
        precision = 1.0 if n_gold == 0 else 0.0
    else:
        precision = tp / n_pred
    return precision, recall


def match_rows(gold_rows: list, pred_rows: list, rec: dict) -> tuple[int, int, int]:
    """Abbinamento greedy gold->pred con la stessa logica di evaluate_results.
    Restituisce (tp, righe duplicate, righe spurie)."""
    cg = rec.get("column_groups")
    tol = rec.get("tolerance")
    exact = (rec.get("match_type") or "subset_ok") == "exact"

    used = [False] * len(pred_rows)
    tp = 0
    for g in gold_rows:
        for i, p in enumerate(pred_rows):
            if not used[i] and ev.row_matches(g, p, cg, tol, exact):
                used[i] = True
                tp += 1
                break

    dup = spur = 0
    for i, p in enumerate(pred_rows):
        if used[i]:
            continue
        if any(ev.row_matches(g, p, cg, tol, exact) for g in gold_rows):
            dup += 1
        else:
            spur += 1
    return tp, dup, spur


# ---------------------------------------------------------------- valore 1x1

def as_number(v: Any) -> Optional[float]:
    if v is None or isinstance(v, bool):
        return None
    try:
        return float(v)
    except (TypeError, ValueError):
        return None


def value_error(gold_rows: list, pred_rows: list) -> Optional[dict]:
    if len(gold_rows) != 1 or len(pred_rows) != 1:
        return None
    if len(gold_rows[0]) != 1 or len(pred_rows[0]) != 1:
        return None
    g = as_number(next(iter(gold_rows[0].values())))
    p = as_number(next(iter(pred_rows[0].values())))
    if g is None or p is None:
        return None
    diff = abs(p - g)
    denom_b = max(abs(p), abs(g))
    return {
        "value_abs_err": diff,
        "value_rel_err": diff / max(abs(g), EPS),
        "value_bounded_err": 0.0 if denom_b == 0 else diff / denom_b,  # in [0, 1]
        "value_signed_rel_err": (p - g) / max(abs(g), EPS),  # < 0: pred sotto la gold
    }


# ---------------------------------------------------------------- GROUP BY a due livelli

def _eligible_key(col: str, rows: list) -> bool:
    """Una colonna puo' far parte della chiave solo se non ha decimali."""
    for g in rows:
        v = g.get(col)
        if v is None or isinstance(v, (bool, int, str)):
            continue
        if isinstance(v, float) and v.is_integer():
            continue
        return False
    return True


def infer_keys(cols: list, gold_rows: list) -> Optional[list]:
    """Il piu' corto prefisso delle colonne (ordine di SELECT) con valori unici.
    Se servono tutte le colonne non c'e' nessuna colonna valore: None."""
    for k in range(1, len(cols)):
        if not _eligible_key(cols[k - 1], gold_rows):
            return None
        sub = cols[:k]
        vals = [tuple(ev.normalize_cell(g[c]) for c in sub) for g in gold_rows]
        if len(set(vals)) == len(vals):
            return sub
    return None


def group_metrics(gold_rows: list, pred_rows: list, cols: list,
                  key_override: Optional[list], rec: dict) -> Optional[dict]:
    cols = [c for c in cols if c in gold_rows[0]]
    if len(cols) < 2:
        return None
    if key_override:
        keys = [c for c in key_override if c in cols]
        if not keys or len(keys) >= len(cols):
            return None
    else:
        keys = infer_keys(cols, gold_rows)
        if not keys:
            return None
    measures = [c for c in cols if c not in keys]
    tol = rec.get("tolerance")
    tol_cols = ev.tolerance_columns(tol)

    pred_counters = [Counter(ev.normalize_cell(v) for v in p.values()) for p in pred_rows]
    index = defaultdict(list)  # valore -> indici delle righe pred che lo contengono
    for i, pc in enumerate(pred_counters):
        for v in pc:
            index[v].append(i)

    def covers(pc: Counter, need: Counter) -> bool:
        return all(pc[v] >= n for v, n in need.items())

    used = [False] * len(pred_rows)
    pairs, needs = [], []
    for g in gold_rows:
        need = Counter(ev.normalize_cell(g[c]) for c in keys)
        needs.append(need)
        first = next(iter(need))
        for i in index.get(first, ()):
            if not used[i] and covers(pred_counters[i], need):
                used[i] = True
                pairs.append((g, i, need))
                break

    matched = len(pairs)
    dup = extra = 0
    for i, pc in enumerate(pred_counters):
        if used[i]:
            continue
        if any(covers(pc, need) for need in needs):
            dup += 1
        else:
            extra += 1

    # celle-valore dei gruppi in comune, per valore e senza nomi di colonna
    ordered = [c for c in measures if c not in tol_cols] + [c for c in measures if c in tol_cols]
    cells_total = cells_ok = fully = 0
    for g, i, need in pairs:
        rem = pred_counters[i].copy()
        for v, n in need.items():
            rem[v] -= n
        row_ok = True
        for c in ordered:
            cells_total += 1
            if c in tol_cols:
                hit = next((v for v, cn in rem.items()
                            if cn > 0 and ev.numeric_within_tolerance(g[c], v, tol)), None)
                if hit is not None:
                    rem[hit] -= 1
                    cells_ok += 1
                else:
                    row_ok = False
            else:
                val = ev.normalize_cell(g[c])
                if rem[val] > 0:
                    rem[val] -= 1
                    cells_ok += 1
                else:
                    row_ok = False
        fully += row_ok

    prec, rc = precision_recall(matched, len(pred_rows), len(gold_rows))
    f1 = 0.0 if prec + rc == 0 else 2 * prec * rc / (prec + rc)
    cell_acc = cells_ok / cells_total if cells_total else None
    return {
        "_score": (f1, cell_acc or 0.0),
        "grp_key_columns": keys,
        "grp_key_precision": r(prec),
        "grp_key_recall": r(rc),
        "grp_missing": len(gold_rows) - matched,
        "grp_extra": extra,
        "grp_dup": dup,
        "grp_cell_accuracy": r(cell_acc),
        "grp_fully_correct_share": r(fully / matched) if matched else None,
    }


def best_group_metrics(gold_rows: list, pred_rows: list, rec: dict,
                       key_override: Optional[list]) -> Optional[dict]:
    if len(gold_rows) < 2:
        return None
    groups = rec.get("column_groups") or [list(gold_rows[0].keys())]
    best = None
    for cols in groups:
        m = group_metrics(gold_rows, pred_rows, cols, key_override, rec)
        if m is not None and (best is None or m["_score"] > best["_score"]):
            best = m
    if best is not None:
        best.pop("_score")
    return best


# ---------------------------------------------------------------- tabelle

_COMMENT = re.compile(r"--[^\n]*|/\*.*?\*/", re.S)
_STRING = re.compile(r"'(?:[^']|'')*'")
_FROM_JOIN = re.compile(r'\b(?:FROM|JOIN)\s+((?:"?[A-Za-z_]\w*"?\.)?"?[A-Za-z_]\w*"?)', re.I)


def sql_tables(sql: str, known: set) -> set:
    s = _STRING.sub("''", _COMMENT.sub(" ", sql))
    found = set()
    for m in _FROM_JOIN.finditer(s):
        name = m.group(1).replace('"', "").split(".")[-1].lower()
        if name in known:
            found.add(name)
    return found


def table_recall(gold_t: set, pred_t: set) -> float:
    return 1.0 if not gold_t else len(gold_t & pred_t) / len(gold_t)


# ---------------------------------------------------------------- per file

def analyse_file(path: Path, benchmark: dict, gold: dict, overrides: dict,
                 known: set, max_rows: int) -> list:
    model_dir = path.parent.name
    condition = ev.FILENAME_PATTERN.match(path.name).group(1)

    # se il file e' stato rilanciato in append vale l'ultima riga per (queryId, rep)
    latest = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            e = json.loads(line)
            if e.get("queryId") in benchmark:
                latest[(e["queryId"], e.get("rep", 0))] = e

    rows_out = []
    for (qid, rep), e in sorted(latest.items()):
        rec = benchmark[qid]
        ov = overrides.get(qid, {})
        pred_rows = e.get("predRows")
        sql = e.get("sqlQuery")
        row = {
            "model": e.get("model", model_dir),
            "record_type": "rep",
            "queryId": qid,
            "condition": condition,
            "rep": rep,
            "axis_a": rec["axis_a"], "axis_b": rec["axis_b"], "axis_c": rec["axis_c"],
        }

        g = gold.get(qid)
        if g is None or g.get("error") is not None or g.get("rows") is None:
            row.update(outcome="gold_error", macro="gold_error", ex_match=False)
            rows_out.append(row)
            continue
        gold_rows = g["rows"]

        pred_error = e.get("error") if pred_rows is None else None
        res = ev.evaluate_question(rec, rep, gold_rows, None, pred_rows, pred_error)
        outcome = classify(e, res)
        row.update(outcome=outcome, macro=OUTCOME_TO_MACRO[outcome], ex_match=res.ex_match)
        if not res.ex_match and e.get("error"):
            row["error"] = str(e["error"])[:200]

        # tabelle: solo per le risposte sbagliate (SQL valido, risultato diverso)
        if sql and outcome == "wrong_result":
            gold_t = set(ov["tables"]) if "tables" in ov else sql_tables(rec.get("gold_sql") or "", known)
            pred_t = sql_tables(sql, known)
            row.update(gold_tables=sorted(gold_t), pred_tables=sorted(pred_t),
                       table_recall=r(table_recall(gold_t, pred_t)),
                       tables_missing=sorted(gold_t - pred_t))

        # gravita': solo per le risposte sbagliate
        if outcome == "wrong_result":
            row.update(n_gold=len(gold_rows), n_pred=len(pred_rows),
                       row_delta=len(pred_rows) - len(gold_rows))
            if max(len(gold_rows), len(pred_rows)) > max_rows:
                row["skipped"] = f"piu' di {max_rows} righe"
            else:
                tp, dup, spur = match_rows(gold_rows, pred_rows, rec)
                prec, rc = precision_recall(tp, len(pred_rows), len(gold_rows))
                row.update(row_precision=r(prec), row_recall=r(rc), dup_rows=dup, spurious_rows=spur)

                grp = best_group_metrics(gold_rows, pred_rows, rec, ov.get("keys"))
                if grp:
                    row.update(grp)

                ve = value_error(gold_rows, pred_rows)
                if ve:
                    row.update({k: r(v, 6) for k, v in ve.items()})

        rows_out.append(row)
    return rows_out


def summarize(rows: list, model: str, condition: str) -> dict:
    valid = [x for x in rows if x["macro"] != "gold_error"]
    n = len(valid)
    outcomes = Counter(x["outcome"] for x in valid)
    macros = Counter(x["macro"] for x in valid)
    wrong = [x for x in valid if "row_precision" in x]

    def med(items, field):
        vals = [x[field] for x in items if x.get(field) is not None]
        return r(median(vals)) if vals else None

    def avg(items, field):
        vals = [x[field] for x in items if x.get(field) is not None]
        return r(mean(vals)) if vals else None

    def share(count, tot):
        return r(count / tot) if tot else None

    nw = len(wrong)
    grp = [x for x in wrong if "grp_key_recall" in x]
    tab_wrong = [x for x in valid if "table_recall" in x]

    return {
        "model": model,
        "record_type": "summary",
        "condition": condition,
        "n_reps": n,
        "n_gold_error": len(rows) - n,
        "share_correct": share(macros["correct"], n),
        "share_wrong_answer": share(macros["wrong_answer"], n),
        "share_sql_error": share(macros["sql_error"], n),
        "share_no_answer": share(macros["no_answer"], n),
        "outcomes": dict(outcomes),
        # gravità sulle risposte sbagliate
        "n_wrong_analysed": nw,
        "median_row_precision": med(wrong, "row_precision"),
        "median_row_recall": med(wrong, "row_recall"),
        "median_row_delta": med(wrong, "row_delta"),
        "share_more_rows": share(sum(x["row_delta"] > 0 for x in wrong), nw),
        "share_fewer_rows": share(sum(x["row_delta"] < 0 for x in wrong), nw),
        "share_same_count": share(sum(x["row_delta"] == 0 for x in wrong), nw),
        "share_with_duplicates": share(sum(x["dup_rows"] > 0 for x in wrong), nw),
        "n_group_queries": len(grp),
        "median_grp_key_precision": med(grp, "grp_key_precision"),
        "median_grp_key_recall": med(grp, "grp_key_recall"),
        "median_grp_cell_accuracy": med(grp, "grp_cell_accuracy"),
        "n_value_errors": sum(x.get("value_rel_err") is not None for x in wrong),
        "median_value_rel_err": med(wrong, "value_rel_err"),
        "median_value_bounded_err": med(wrong, "value_bounded_err"),
        "median_value_signed_rel_err": med(wrong, "value_signed_rel_err"),
        # tabelle
        "mean_table_recall_wrong_answer": avg(tab_wrong, "table_recall"),
        "share_wrong_with_missing_table": share(sum(bool(x["tables_missing"]) for x in tab_wrong), len(tab_wrong)),
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--benchmark", default="benchmark.json")
    ap.add_argument("--gold-results", default="gold_results.jsonl")
    ap.add_argument("--results-root", default=ev.BENCHMARK_RESULTS)
    ap.add_argument("--only", default=None, help="analizza solo questo file benchmark_results_<cond>.jsonl")
    ap.add_argument("--overrides", default=None, help="json queryId -> {keys, tables} (opzionale)")
    ap.add_argument("--tables", default=DEFAULT_TABLES, help="tabelle del database, separate da virgola")
    ap.add_argument("--max-rows", type=int, default=2000,
                    help="oltre questa soglia (gold o pred) la gravita' non e' calcolata: il matching e' quadratico")
    args = ap.parse_args()

    with open(args.benchmark, encoding="utf-8") as f:
        benchmark = {x["id"]: x for x in json.load(f)}
    gold = ev.load_jsonl_by_id(args.gold_results)
    overrides = {}
    if args.overrides:
        with open(args.overrides, encoding="utf-8") as f:
            overrides = json.load(f)
    known = {t.strip().lower() for t in args.tables.split(",") if t.strip()}

    if args.only:
        p = Path(args.only)
        logs = [(p.parent.name, ev.FILENAME_PATTERN.match(p.name).group(1), p)]
    else:
        logs = ev.discover_eval_logs(Path(args.results_root))

    for model_dir, condition, path in logs:
        rows = analyse_file(path, benchmark, gold, overrides, known, args.max_rows)
        if not rows:
            print(f"[SKIP] {path}: nessuna replica analizzabile")
            continue
        summary = summarize(rows, rows[0]["model"], condition)
        out_dir = Path(OUT_ROOT) / model_dir
        out_dir.mkdir(parents=True, exist_ok=True)
        out_file = out_dir / f"error_analysis_{condition}.jsonl"
        with open(out_file, "w", encoding="utf-8") as f:
            for row in rows + [summary]:
                f.write(json.dumps(row, ensure_ascii=False) + "\n")
        print(f"[OK] {out_file}: {summary['n_reps']} repliche | "
              f"corrette {summary['share_correct']} · sbagliate {summary['share_wrong_answer']} · "
              f"errore SQL {summary['share_sql_error']} · senza risposta {summary['share_no_answer']}")


if __name__ == "__main__":
    main()