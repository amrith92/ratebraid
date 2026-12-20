"""Check complete 100M trials independently of their performance ranking."""
import csv
from pathlib import Path
import sys

root = Path(sys.argv[1])
if not __debug__:
    raise RuntimeError("Enable assertions")


def read(stem):
    with (root / (stem + ".csv")).open() as f:
        return [{k: (v if k == "mode" else float(v) if "." in v else int(v))
                 for k, v in row.items()} for row in csv.DictReader(f)]


for i in range(1, 4):
    r, = read(f"footprint-{i}")
    assert (r["owners"], r["slots"], r["queue_slots"]) == (4, 105000000, 1024)
    assert r["heap"] + r["direct"] == r["total"]
    assert r["total"] / 1e8 == r["bytes_per_100m_identity"] <= 12.77

for run in ("sweep", "repeat", "match-4-8"):
    rows = read(run)
    matched = run.startswith("match")
    modes = [(m, w) for w in ([8] if matched else [2, 4, 8, 16, 32])
             for m in ("window", "staged")]
    assert [(r["mode"], r["width"]) for r in rows] == [("scalar", 1)] + modes
    for r in rows:
        assert r["unsafe"] == 0 and r["samples"] > 50000
        assert 0 < r["p50_ns"] <= r["p99_ns"] <= r["p999_ns"]
        if matched:
            assert r["admitted"] == r["live"] == 100000000 and r["blocked"] == 3906172
            assert r["samples"] == rows[0]["samples"]
        else:
            assert r["offered"] == r["grants"] and r["refused"] == 0
    if not matched:
        assert sum(r["grants"] for r in rows) == 100000000
        assert sum(r["blocked"] for r in rows) == 3906172
    print(run, "CPU ns and p99 ns")
    for r in rows:
        print(r["mode"], r["width"], round(r.get("cpu_ns_check", r.get("cpu_ns_call")), 1), r["p99_ns"])

depth = read("depth")
assert [r["distinct_stripes"] for r in depth] == list(range(1, 9))
windows = sum(r["windows"] for r in depth)
heads = sum(r["windows"] * r["distinct_stripes"] for r in depth)
assert 103906172 <= 8 * windows < 103906172 + 8 * 40000
print("stripe heads per window", heads / windows, "followers", 103906172 - heads)

for width in (0, 8, "control"):
    rows = read(f"ingress-{width}")
    assert [r["rate"] for r in rows] == [0, 250000, 1000000, 4000000, 250000]
    for i, r in enumerate(rows):
        assert r["stage"] == i and r["unsafe"] == 0
        assert r["allowed"] + r["refused"] == r["dispatched"]
        assert r["dispatched"] + r["backpressure"] == r["fresh"] == 1000000
        assert r["blocked"] + r["probe_drops"] == 15625
        print(width, i, "allowed", r["allowed"], "offer/scheduled p99", r["p99"], r["scheduled99"])
