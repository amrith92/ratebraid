"""Check completeness and report the measurements without assuming an improvement."""
import csv
from pathlib import Path
import sys

root = Path(sys.argv[1])
if not __debug__:
    raise RuntimeError("Enable assertions")


def rows(stem):
    with (root / (stem + ".csv")).open() as f:
        return [{k: (v if k == "mode" else float(v) if "." in v else int(v))
                 for k, v in row.items()} for row in csv.DictReader(f)]


for i in range(1, 4):
    r, = rows(f"footprint-{i}")
    assert (r["owners"], r["slots"], r["queue_slots"]) == (4, 105000000, 1024)
    assert r["heap"] + r["direct"] == r["total"]
    assert r["total"] / 1e8 == r["bytes_per_100m_identity"] <= 12.77

for seed in (4, 17):
    a, b = rows(f"match-{seed}")
    assert (a["mode"], a["width"], b["mode"], b["width"]) == ("scalar", 1, "three", 3)
    assert a["samples"] == b["samples"] > 700000
    for r in (a, b):
        assert r["admitted"] == r["live"] == 100000000 and r["blocked"] == 3906172
        assert r["unsafe"] == 0 and r["allocated_bytes"] >= 0
        assert 0 < r["p50_ns"] <= r["p99_ns"] <= r["p999_ns"]
    depth = rows(f"depth-{seed}")
    assert [r["distinct_stripes"] for r in depth] == [1, 2, 3]
    assert 103906172 <= 3*sum(r["windows"] for r in depth) <= 103906172 + 2*40000
    print(seed, "distinct full triples as fraction of calls", 3*depth[-1]["windows"]/103906172)
    for field in ("cpu_ns_call", "p99_ns", "p999_ns", "allocated_bytes"):
        print(seed, field, a[field], b[field], "ratio", b[field]/a[field] if a[field] else "n/a")

cycle = rows("cycle-17")
assert [(r["mode"], r["width"]) for r in cycle] == [("scalar", 1), ("staged", 3), ("three", 3)]
assert sum(r["grants"] for r in cycle) == 100000000
assert sum(r["blocked"] for r in cycle) == 3906172
for r in cycle:
    assert r["offered"] == r["grants"] and r["refused"] == r["unsafe"] == 0
    assert r["samples"] > 200000 and 0 < r["p50_ns"] <= r["p99_ns"] <= r["p999_ns"]
    print("cycle", r["mode"], r["cpu_ns_check"], r["p99_ns"])

for mode in ("scalar", "three"):
    queue = rows(f"queue-{mode}")
    assert [r["rate"] for r in queue] == [0, 250000, 1000000, 4000000, 250000]
    for i, r in enumerate(queue):
        assert r["stage"] == i and r["unsafe"] == 0
        assert r["allowed"] + r["refused"] == r["dispatched"]
        assert r["dispatched"] + r["backpressure"] == r["fresh"] == 1000000
        assert r["blocked"] + r["probe_drops"] == 15625
        print(mode, i, "allowed", r["allowed"], "offer/scheduled p99", r["p99"], r["scheduled99"])
