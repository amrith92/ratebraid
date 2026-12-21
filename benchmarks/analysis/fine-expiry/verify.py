"""Audit a full dedicated matrix and show per-seed aggregate ranges."""
import argparse
import csv
import itertools
import json
import statistics
from pathlib import Path

ENGINES = ("rotating", "rotating-64", "fine-16", "fine")
SHAPES = ("frontier", "frontier-heavy", "overlap", "sustained", "drained")
CEILING = 4_650_104
SEEDS = range(401, 406)


def check(condition, detail):
    if not condition:
        raise ValueError(detail)


def load(root, mode, order, oracle):
    with (root / (mode + ".csv")).open(newline="") as source:
        rows = list(csv.DictReader(source))
    keys = [(r["engine"], r["shape"], int(r["seed"]), int(r["phase"])) for r in rows]
    expected = [(e, s, n, p) for m, e, s, n in order if m == mode for p in range(3)]
    check(keys == expected, "missing or reordered " + mode + " rows")
    for key, r in zip(keys, rows):
        engine, shape, seed, phase = key
        check(int(r["offers"]) == (150000 if shape == "frontier-heavy" else 120000), key)
        check(int(r["unsafe"]) == 0, ("unsafe admission", key))
        check(0 < int(r["oracleHits"]) <= min(int(r["grants"]), int(r["oracle"])), key)
        check(0 < int(r["protectedHits"]) <= min(int(r["protectedOracle"]), int(r["protectedGrants"])), key)
        counts = (int(r["oracle"]), int(r["protectedOracle"]))
        check(oracle.setdefault((shape, seed, phase), counts) == counts, ("different reference", key))
        if mode == "graph":
            check(int(r["reachableBytes"]) > 0, key)
            if engine == "fine":
                check(int(r["reachableBytes"]) <= CEILING, ("exceeded memory ceiling", key))
        else:
            for field in ("p", "grantP", "denyP"):
                check(0 < int(r[field + "99ns"]) <= int(r[field + "999ns"]), (field, key))
        if engine == "fine" and shape == "frontier" and phase == 2:
            check(100 * int(r["oracleHits"]) > 95 * int(r["oracle"]), ("below recovery target", key))
    return rows


def audit(root):
    order = json.loads((root / "order.json").read_text())
    jobs = list(itertools.product(["time"], ENGINES, SHAPES, SEEDS))
    jobs.extend(itertools.product(["graph"], ENGINES, SHAPES, [SEEDS[0]]))
    check(sorted(map(tuple, order)) == sorted(jobs), "unexpected job matrix")
    oracle = {}
    times = load(root, "time", order, oracle)
    graphs = load(root, "graph", order, oracle)
    print(f"{len(jobs)} JVMs, {sum(int(r['offers']) for r in times + graphs):,} measured attempts")
    print("Phase 3 medians in microseconds. Recovery gives min/median/max in percent.")
    for shape in SHAPES:
        for engine in ENGINES:
            runs = [r for r in times if (r["shape"], r["engine"], r["phase"]) == (shape, engine, "2")]
            values = [100 * int(r["oracleHits"]) / int(r["oracle"]) for r in runs]
            stats = "/".join(f"{f(values):.3f}" for f in (min, statistics.median, max))
            tails = []
            for prefix in ("p", "grantP", "denyP"):
                for percentile in ("99ns", "999ns"):
                    tails.append(statistics.median(int(r[prefix + percentile]) for r in runs) / 1000)
            print(f"{shape:15} {engine:12} {stats}   all/grant/deny p99 and p99.9", *tails)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", nargs="?", type=Path, default=Path(__file__).resolve().parent)
    audit(parser.parse_args().folder)
