"""Validate each recorded trial. Report speed separately from correctness."""
import csv
from pathlib import Path
import sys

root = Path(sys.argv[1])
assert __debug__, "do not disable assertions"


def rows(path):
    with path.open() as f:
        return list(csv.DictReader(f))


runs = sorted(root.glob("match-*.csv"))
assert runs
for path in runs:
    a, b = rows(path)
    assert a["mode"] == "WORDS" and b["mode"] == "BLOCKED"
    assert a["samples"] == b["samples"]
    for r in (a, b):
        assert int(r["live"]) == int(r["admitted"]) == 100_000_000
        assert int(r["blocked"]) == 3_906_172 and int(r["unsafe"]) == 0
        assert int(r["samples"]) > 700_000
        assert 0 < int(r["p50_ns"]) <= int(r["p99_ns"]) <= int(r["p999_ns"])
        assert float(r["cpu_ns_call"]) > 0
        assert int(r["allocated_bytes"]) >= 0
    print(path.name, "BLOCKED / WORDS", {
        k: round(float(b[k]) / float(a[k]), 4)
        for k in ("cpu_ns_call", "p50_ns", "p99_ns", "p999_ns")
    }, "allocated bytes", a["allocated_bytes"], b["allocated_bytes"])

for index in range(1, 4):
    r, = rows(root / f"footprint-{index}.csv")
    assert int(r["slots"]) == 105_000_000 and int(r["queue_slots"]) == 1024
    assert int(r["direct"]) >= 1_260_000_000 and int(r["owners"]) == 4
    assert int(r["heap"]) + int(r["direct"]) == int(r["total"]) <= 1_277_000_000
    assert float(r["bytes_per_100m_identity"]) == int(r["total"]) / 1e8

w, = rows(root / "windows.csv")
assert int(w["comparisons"]) == int(w["grants"]) + int(w["denials"]) > 8_000_000
assert min(int(w[k]) for k in ("reserve_writes", "reserve_full", "denials")) > 0
assert 1_000_000 <= int(w["grants_after_gap"]) <= int(w["grants"])

trace = rows(root / "lines.csv")
assert len(trace) == 20
for shape in ["grant", "denial"]:
    table = {r["layout"]: r for r in trace if r["shape"] == shape}
    assert set(table) == {"blocked", "oldOffsets"} | {f"words{i*8}" for i in range(8)}
    b = table["blocked"]
    n, headers = int(b["calls"]), int(b["header_lines"])
    assert n > 0 and headers >= n
    for layout, r in table.items():
        assert int(r["calls"]) == n and int(r["header_lines"]) == headers
        assert int(r["payload_lines"]) >= int(r["single_payload"]) >= 0
        print(shape, layout, "lines per call", round((headers + int(r["payload_lines"])) / n, 5))
    if shape == "grant":
        assert int(b["paired"]) + int(b["split"]) == int(b["stores"]) <= n
        assert 0 < int(b["combined"]) <= int(b["fifo"]) <= int(b["stores"])
        assert 0 < int(b["split"]) and int(b["combined"]) <= int(b["paired"])
print("Verified recorded counts, paired samples and footprint budget")
