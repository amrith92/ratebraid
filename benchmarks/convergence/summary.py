"""Audit the eight-arm comparison and emit per-phase medians."""
import csv
from itertools import product
from statistics import median
import sys

arms = "mirror mirror-wide isolated sparse packed packed-fit mirror-escrow packed-escrow".split()
phases = ["balanced", "skew", "overlap"]
with open(sys.argv[1], newline="") as f:
    rows = list(csv.DictReader(f))
indexed = {(r["arm"], r["phase"], int(r["seed"])): r for r in rows}
assert len(rows) == len(indexed) and set(indexed) == set(product(arms, phases, range(711, 720)))
for (arm, phase, seed), r in indexed.items():
    assert int(r["offers"]) == 32000 and int(r["oracle"]) == 30400
    assert 0 < int(r["grants"]) <= 30400 and 0 <= int(r["protectedGrants"]) <= int(r["protectedOracle"])
    assert 0 <= int(r["legalDenied"]) <= 32000 - int(r["grants"])
    assert (int(r["reachableBytes"]) > 0) == (seed == 719)
    assert (int(r["p999Ns"]) >= int(r["p99Ns"]) > 0) == (seed < 719)
    assert 0 <= int(r["live"]) <= int(r["mapped"]) <= (32768 if arm == "packed-fit" else 45056)
    assert r["protectedOracle"] == indexed["mirror", phase, seed]["protectedOracle"]

print("arm,phase,MiB,grantPct,protectedPct,p99Ns,p999Ns,grantP99Ns,maintenanceNs,live,mapped")
for arm, phase in product(arms, phases):
    group = [indexed[arm, phase, seed] for seed in range(711, 719)]
    def middle(key):
        return median(int(r[key]) for r in group)
    size = int(indexed[arm, phase, 719]["reachableBytes"]) / 1048576
    protected = median(100 * int(r["protectedGrants"]) / int(r["protectedOracle"]) for r in group)
    print(arm, phase, round(size, 3), round(100 * middle("grants") / 30400, 2),
          round(protected, 2), *(middle(k) for k in
          ["p99Ns", "p999Ns", "grantP99Ns", "maintenanceNs", "live", "mapped"]), sep=",")
