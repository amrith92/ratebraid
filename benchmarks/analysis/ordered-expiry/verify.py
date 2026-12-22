"""Audit a complete, shuffled ordered-expiry replay. Python 3.10+."""
import csv
from itertools import product
from pathlib import Path
import json
import random
from statistics import median
import sys

ENGINES = ["rotating", "prior-fine", "fine", "equal-grouped", "grouped"]
SHAPES = ["frontier", "frontier-heavy", "overlap", "sustained", "drained"]
SEEDS = range(401, 406)
METRICS = ["p99ns", "p999ns", "grantP99ns", "grantP999ns", "denyP99ns", "denyP999ns"]
BUDGET = 4_638_720


def check(ok, msg):
    if not ok:
        raise ValueError(msg)


def audit(folder):
    jobs = list(product(["time"], ENGINES, SHAPES, SEEDS))
    jobs += list(product(["graph"], ENGINES, SHAPES, [401]))
    random.Random(20261221).shuffle(jobs)
    check(json.loads((folder / "order.json").read_text()) == list(map(list, jobs)), "order")
    references = {}
    final = {}
    graphs = {e: set() for e in ENGINES}
    total = 0
    for mode in ["time", "graph"]:
        expected = [(e, s, n, p) for m, e, s, n in jobs if m == mode for p in range(3)]
        with (folder / (mode + ".csv")).open(newline="") as f:
            for key, row in zip(expected, csv.DictReader(f), strict=True):
                e, s, n, p = key
                check((row.pop("engine"), row.pop("shape")) == (e, s), key)
                r = {k: int(v) for k, v in row.items()}
                check((r["seed"], r["phase"]) == (n, p), key)
                check(r["offers"] == (150000 if s == "frontier-heavy" else 120000), key)
                total += r["offers"]
                check(r["unsafe"] == 0, ("unsafe", key))
                check(0 < r["oracleHits"] <= min(r["oracle"], r["grants"]) <= r["offers"], key)
                check(0 < r["protectedHits"] <= min(r["protectedOracle"], r["protectedGrants"]), key)
                ref = r["oracle"], r["protectedOracle"]
                check(references.setdefault((s, n, p), ref) == ref, ("oracle", key))
                if mode == "graph":
                    graphs[e].add(r["reachableBytes"])
                    check(r["reachableBytes"] > 0, key)
                    if e in ENGINES[2:]:
                        check(r["reachableBytes"] <= BUDGET, ("budget", key))
                else:
                    for pfx in ["p", "grantP", "denyP"]:
                        check(0 < r[pfx + "99ns"] <= r[pfx + "999ns"], ("tail", key))
                    if p == 2:
                        final[e, s, n] = r
                if p == 2 and s == "frontier" and e in ENGINES[2:]:
                    check(r["oracleHits"] * 100 > 95 * r["oracle"], ("recovery", key))
    check(max(graphs["grouped"]) <= min(graphs["prior-fine"]), "paired memory")
    print(total, "measured attempts. Reachable bytes", graphs)
    print("Third-phase recovery min/median/max %, all/grant/deny p99 and p99.9 us, sweep ms")
    for s, e in product(SHAPES, ENGINES):
        rows = [final[e, s, n] for n in SEEDS]
        ratios = [100 * r["oracleHits"] / r["oracle"] for r in rows]
        print(s, e, "/".join(f"{fn(ratios):.3f}" for fn in (min, median, max)),
              *[median(r[m] for r in rows) / 1000 for m in METRICS],
              round(median(r["maintenanceNs"] for r in rows) / 1e6, 3))
    for s in SHAPES:
        for metric in METRICS[:2]:
            a = [final["grouped", s, n][metric] for n in SEEDS]
            b = [final["prior-fine", s, n][metric] for n in SEEDS]
            print(s, metric, "grouped/prior per seed", [round(x / y, 3) for x, y in zip(a, b)])


if __name__ == "__main__":
    audit(Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parent)
