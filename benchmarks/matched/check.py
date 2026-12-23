"""Validate a stored matrix and summarize paired rows. Run after bash run.sh prepare."""
import csv
from itertools import product
from pathlib import Path
from statistics import median
import os
import sys

HERE = Path(__file__).resolve().parent
RESULTS = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else HERE / "results"
AB = HERE / "out" / "ab"
ENGINES = ("exact", "dense", "bucket", "shared")
SYNTH = ("churn", "returning", "flash", "hot-route", "stock")
TWITTER = tuple("cluster" + c + suffix for c in ("006", "001", "002", "003") for suffix in ("", "-tight"))
ROUNDS = range(1, 6)


def read(path):
    with path.open(newline="") as f:
        return list(csv.DictReader(f))


def require(condition, detail):
    if not condition:
        raise ValueError(detail)


def unique(rows, keys, expected):
    index = {tuple(r[k] for k in keys): r for r in rows}
    require(len(index) == len(rows) and set(index) == set(expected), ("incomplete matrix", keys))
    return index


def med(rows, field):
    return median(int(r[field]) for r in rows)


def two(n):
    shapes = ("hot", "uniform", "rotation")
    engines = ("exact", "bucket4j", "ratebraid")
    seeds = tuple(map(str, range(42, 47)))
    rows = read(RESULTS / f"two-{n}.csv")
    idx = unique(rows, ("shape", "seed", "engine"), product(shapes, seeds, engines))
    for r in rows:
        require(int(r["keys"]) == int(r["attempts"]) == n and int(r["forbidden"]) == 0, r)
    for shape, seed in product(shapes, seeds):
        group = [idx[shape, seed, e] for e in engines]
        require(len({r["inputHash"] for r in group}) == 1, group)
        require(len({(r["decisionHash"], r["allowed"], r["legitimateAllowed"]) for r in group[:2]}) == 1, group)
    print("offers, shape, engine, median legitimate, median legal denials, median p99 ns, hashes agreeing")
    for shape, e in product(shapes, engines):
        g = [idx[shape, seed, e] for seed in seeds]
        print(n, shape, e, med(g, "legitimateAllowed"), med(g, "legalDenied"), med(g, "p99Ns"),
              sum(r["decisionHash"] == idx[shape, r["seed"], "exact"]["decisionHash"] for r in g))


def verify(rows, paced=False):
    cases = SYNTH if paced else ("million",) + SYNTH + TWITTER
    keys = ("trace", "round", "adapter") if paced else ("case", "round", "engine")
    engines = ENGINES[:3] + ("ratebraid-shared",) if paced else ENGINES
    idx = unique(rows, keys, product(cases, map(str, ROUNDS), engines))
    golden = {r["trace"] + ("-tight" if r["profile"] == "tight" else ""): r
              for r in read(AB / "golden.csv") if r["offered"] == "1000000"}
    print("case, engine, reference, missed median/min/max, extra, repeat, bytes, p99 ns, p999 ns, late starts")
    for case in cases:
        ref = idx[case, "1", "exact"]
        count = 2_000_000 if case == "million" else 100_000 if case in SYNTH else 1_000_000
        if case in TWITTER:
            require(all(ref[k] == golden[case][k] for k in ("reference", "decisionSHA256")), case)
        for i in ROUNDS:
            group = [idx[case, str(i), e] for e in engines]
            if not paced:
                require(sorted(int(r["position"]) for r in group) == [1, 2, 3, 4], case)
            for r in group:
                require(int(r["unsafe"]) == 0 and int(r["bytes"]) > 0 and
                        int(r["offered" if paced else "offers"]) == count, r)
                require(r["reference"] == ref["reference"] and
                        int(r["matching"]) + int(r["extra"]) == int(r["granted"]) and
                        int(r["matching"]) + int(r["missed"]) == int(r["reference"]), r)
                if r[keys[2]] in ENGINES[:3]:
                    require(r["missed"] == r["extra"] == "0", r)
                if not paced:
                    require((r["decisionSHA256"] == ref["decisionSHA256"]) ==
                            (r["missed"] == r["extra"] == "0"), r)
                    if case == "million":
                        require(int(r["firstGrants"]) + int(r["firstMissed"]) == 1_000_000 and
                                int(r["firstMissed"]) + int(r["returnMissed"]) == int(r["missed"])
                                and int(r["reference"]) == count, r)
        for e in engines:
            g = [idx[case, str(i), e] for i in ROUNDS]
            misses = [int(r["missed"]) for r in g]
            print(case, e, ref["reference"], median(misses), min(misses), max(misses),
                  *(med(g, k) for k in ("extra", "repeatRefusals", "bytes", "p99Ns", "p999Ns")),
                  med(g, "lateStarts") if paced else "-")


def main():
    os.chdir(AB)
    sys.path.insert(0, str(AB))
    import audit
    audit.histories(RESULTS / "histories.csv", ENGINES[:3] + ("ratebraid-shared",))
    two(100000)
    two(1000000)
    verify(read(RESULTS / "three.csv"))
    verify(read(RESULTS / "paced.csv"), True)


if __name__ == "__main__":
    main()
