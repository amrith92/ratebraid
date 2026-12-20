"""Check paired scalar results, trace coverage, memory and ingress accounting."""
import csv
from pathlib import Path
import sys

root = Path(sys.argv[1])
assert __debug__, "run with assertions enabled"


def read(name):
    with (root / (name + ".csv")).open() as f:
        return list(csv.DictReader(f))


for seed in (4, 17):
    a, b = read(f"match-{seed}")
    assert a["mode"] == "BLOCKED" and b["mode"] == "ROUTED"
    assert a["samples"] == b["samples"] and int(a["samples"]) > 700_000
    for r in (a, b):
        assert int(r["live"]) == int(r["admitted"]) == 100_000_000
        assert int(r["blocked"]) == 3_906_172 and int(r["unsafe"]) == 0
        assert 0 < int(r["p50_ns"]) <= int(r["p99_ns"]) <= int(r["p999_ns"])
        assert float(r["cpu_ns_call"]) > 0 and int(r["allocated_bytes"]) >= 0
    print(seed, "ROUTED / BLOCKED", {k: round(float(b[k]) / float(a[k]), 4)
          for k in ("cpu_ns_call", "p50_ns", "p99_ns", "p999_ns")})

for i in (1, 2, 3):
    r, = read(f"footprint-{i}")
    assert int(r["slots"]) == 105_000_000 and int(r["queue_slots"]) == 1024
    assert int(r["direct"]) >= 1_260_000_000 and int(r["owners"]) == 4
    assert int(r["heap"]) + int(r["direct"]) == int(r["total"]) <= 1_277_000_000
    assert float(r["bytes_per_100m_identity"]) == int(r["total"]) / 1e8

control, routed = read("lines-false"), read("lines-true")
assert len(control) == len(routed) == 6
for epoch, (a, b) in enumerate(zip(control, routed)):
    assert a["mode"] == "BLOCKED" and b["mode"] == "ROUTED"
    assert int(a["epoch"]) == int(b["epoch"]) == epoch
    assert a["grants"] == b["grants"] and int(a["grants"]) > 1_500_000
    assert a["probes"] == b["probes"] and (int(a["probes"]) > 0) == (epoch > 0)
    assert int(a["skip"]) == int(a["retired"]) == 0
    for r in (a, b):
        n = int(r["grants"])
        assert int(r["full"]) == 0 and 0 <= int(r["single_grant"]) <= n
        assert 0 <= int(r["skip"]) <= n and int(r["grant_headers"]) >= n
        limit = 16 if r["mode"] == "BLOCKED" else 96
        scans = int(r["reserve_scans"])
        assert 0 <= int(r["bounded_rows"]) <= int(r["scan_rows"]) <= limit * scans
        print(epoch, r["mode"], "header lines, payload lines, single header, skip",
              [round(int(r[k])/n, 5) for k in ("grant_headers", "grant_payload", "single_grant", "skip")])

for layout in ("BLOCKED", "ROUTED"):
    queue = read("queue-" + layout)
    assert [int(r["rate"]) for r in queue] == [0, 250000, 1000000, 4000000, 250000]
    for r in queue:
        assert int(r["dispatched"]) + int(r["backpressure"]) == int(r["fresh"]) == 1_000_000
        assert int(r["allowed"]) + int(r["refused"]) == int(r["dispatched"])
        assert int(r["blocked"]) + int(r["probe_drops"]) == 15_625 and int(r["unsafe"]) == 0
        assert 0 < int(r["p50"]) <= int(r["p99"]) <= int(r["p999"])
print("All paired, footprint, trace and ingress checks passed.")


# The shortened scan must have identical outcomes and physical routes.
other = root / "full-scan"
if other.is_dir():
    for r in routed:
        assert int(r["scan_rows"]) - int(r["bounded_rows"]) <= int(r["reserve_scans"])
    raw = read("full-scan/lines-true")
    assert len(raw) == len(routed)
    for a, b in zip(raw, routed):
        assert {k: v for k, v in a.items() if k != "scan_rows"} == {
            k: v for k, v in b.items() if k != "scan_rows"}
        assert int(b["scan_rows"]) <= int(a["scan_rows"])
    print("All epochs agree on decisions, placement counts and occupied prefix reads")
