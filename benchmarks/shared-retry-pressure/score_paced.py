"""Validate Admission Bench paced replays, consolidate and report medians."""
import csv
import sys
from pathlib import Path
from statistics import median

ARMS = ("baseline", "tuned")
CASES = ("churn", "returning", "flash", "hot-route", "stock")
KEYS = ("missed", "repeatRefusals", "bytes", "lateStarts", "p50Ns", "p99Ns", "p999Ns")


def read(source):
    if source.is_dir():
        for n in range(1, 6):
            for arm in ARMS:
                with (source / f"{arm}-{n}.csv").open() as f:
                    for r in csv.DictReader(f):
                        yield dict(arm=arm, round=str(n), **r)
    else:
        with source.open() as f:
            yield from csv.DictReader(f)


rows = list(read(Path(sys.argv[1])))
expected = {(a, c, n) for a in ARMS for c in CASES for n in range(1, 6)}
for r in rows:
    expected.remove((r["arm"], r["trace"], int(r["round"])))
    if (r["mode"] != "paced" or r["adapter"] != "ratebraid-combined"
            or r["unsafe"] != "0" or int(r["offered"]) != 100_000
            or int(r["bytes"]) <= 0
            or int(r["reference"]) != int(r["matching"]) + int(r["missed"])
            or int(r["granted"]) != int(r["matching"]) + int(r["extra"])):
        raise ValueError(r)
if expected:
    raise ValueError(expected)
if len(sys.argv) > 2:
    with Path(sys.argv[2]).open("x", newline="") as f:
        out = csv.DictWriter(f, fieldnames=list(rows[0]), lineterminator="\n")
        out.writeheader()
        out.writerows(rows)
out = csv.writer(sys.stdout, lineterminator="\n")
out.writerow(["trace", "arm", *KEYS])
for case in CASES:
    group = [r for r in rows if r["trace"] == case]
    if len({tuple(list(r.values())[2:18]) for r in group}) != 1:
        raise ValueError(f"Different workloads for {case}")
    for arm in ARMS:
        g = [r for r in group if r["arm"] == arm]
        out.writerow([case, arm, *(median(int(r[k]) for r in g) for k in KEYS)])
