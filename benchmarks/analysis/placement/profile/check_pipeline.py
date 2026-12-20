"""Validate completed full-size pipeline results, including all work rejected upstream."""
import csv
from pathlib import Path
import sys

base = Path(sys.argv[1])
def rows(name):
    with (base / (name + ".csv")).open() as f:
        return list(csv.DictReader(f))

def values(r, *keys):
    return tuple(int(r[k]) for k in keys)

for i in (1, 2, 3):
    r, = rows(f"footprint-{i}")
    assert values(r, "slots", "owners", "queue_slots") == (105000000, 4, 1024)
    assert int(r["heap"]) + int(r["direct"]) == int(r["total"]) <= 1277000000
    assert int(r["direct"]) >= 1260019584

pairs = ["pair-4","pair-17"]
if (base / "isolated/pair-17.csv").exists():
    pairs.append("isolated/pair-17")
for name in pairs:
    a, b = rows(name)
    assert b["layout"] == "PIPELINED" and a["layout"] != b["layout"]
    for r in (a,b):
        assert values(r,"live_start","offered","admitted") == (100000000,)*3
        assert values(r,"forbidden","unsafe","samples") == (3906172,0,781250)
    print(name, {k:round(100*(float(b[k])/float(a[k])-1),2)
                 for k in ("cpu_ns_call","p50_ns","p99_ns","p999_ns")})

for name in ("words","combined","overlap","colocated","centered","guarded",
             "instrumented","guard-instrumented"):
    r, = rows(name)
    assert values(r,"live_start","offered","admitted","live_end") == (100000000,)*4
    assert values(r,"forbidden","unsafe","samples","reserve_full","moves") == (3906250,0,781250,0,0)
    assert int(r["retained_heap"]) + int(r["direct_bytes"]) == int(r["total_bytes"]) <= 1277000000
    print(name, round(float(r["cpu_ns_call"]),2), *values(r,"p50_ns","p99_ns","p999_ns"))

for name in ("counts","guard-counts"):
    x = {r["metric"]:int(r["count"]) for r in rows(name)}
    assert 0 < x["savedWithLaterMatch"] <= x["savedReads"] <= x["reads"]
    assert x["savedReads"] <= x["fullCacheUpdates"] <= x["pairedStores"]
    assert x["sameLineStores"] <= x["pairedStores"]
    if name == "counts":
        original = x
    else:
        # An unrelated route can set the broad flag. A subsequent hit
        # can also bypass publication. Neither case authorizes a grant.
        assert x["secondaryReads"] == 0
        for field in ("matchedRoutes","fullCacheUpdates","pairedStores","sameLineStores"):
            assert original[field] == x[field]
        assert x["reads"]-x["savedReads"] < original["reads"]-original["savedReads"]
    print(name, "successor loads", x["reads"] + x["fullCacheUpdates"] - x["savedReads"])

res = rows("resident")
assert [r["shape"] for r in res] == ["uniform","90pct","hot4096","one","renew"]
for r in res:
    assert values(r,"requests","unsafe","callbacks") == (4000000,0,4000000 if r["shape"]=="renew" else 0)

stages = rows("ingress")
assert [int(r["rate"]) for r in stages] == [0,250000,1000000,4000000,250000]
for r in stages:
    assert values(r,"fresh","unsafe","refused") == (1000000,0,0)
    assert int(r["allowed"]) == int(r["dispatched"]) == 1000000-int(r["backpressure"])
    assert int(r["blocked"]) + int(r["probe_drops"]) == 15625
print({k:sum(int(r[k]) for r in stages) for k in ("allowed","backpressure","blocked","probe_drops")})
