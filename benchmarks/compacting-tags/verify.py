"""Check complete driver output, including occupancy, recovery and guard probes."""
import csv
import re
import sys
from pathlib import Path

if not __debug__:
    raise SystemExit("assertions required")
COLUMNS = ("mode n seed cap phase bytes offers p50 p99 p999 max slow grants gp50 gp99 gp999 "
           "gmax gslow refusals late duplicate early previous renewed wall pending extra live").split()
LIMITS = {1000000: (9991768, 9888872), 10000000: (99991768, 99881064),
          100000000: (962243032, 962125416)}


def collect(root, sizes):
    for n in sizes:
        for individual, stem in enumerate(("scale", "individual")):
            cap = LIMITS[n][individual]
            log = (root / f"{stem}-{n}.log").read_text()
            assert int(re.search(r"initial=(\d+)", log)[1]) <= cap
            with (root / f"{stem}-{n}.csv").open() as f:
                rows = list(csv.reader(f))
            assert len(rows) == 3
            for phase, fields in enumerate(rows):
                assert len(fields) == 26 + 2 * individual
                r = dict(zip(COLUMNS, [fields[0]] + list(map(int, fields[1:]))))
                assert r["mode"] == ("individual" if individual else "compact")
                assert r["seed"] == (333 if individual else 331)
                assert r["phase"] == phase and r["n"] == n == r["offers"]
                assert 0 < r["bytes"] <= r["cap"] == cap and r["wall"] > 0
                assert r["grants"] + r["refusals"] == n and 0 <= r["refusals"] < n
                assert 0 <= r["late"] <= n // 10 and 0 <= r["renewed"] <= r["previous"] <= n
                assert r["renewed"] <= r["grants"]
                for prefix in ("", "g"):
                    values = [r[prefix + k] for k in ("p50", "p99", "p999", "max")]
                    assert min(values) >= 0 and values == sorted(values)
                assert 0 < r["duplicate"] <= n // 64
                if phase == 0:
                    assert r["early"] == r["pending"] == 0
                    initial = r["grants"]
                else:
                    assert 0 < r["early"] <= n // 64
                if phase == 1:
                    assert r["previous"] == (n if individual else initial)
                else:
                    assert r["previous"] == r["renewed"] == 0
                if individual:
                    assert r["live"] == n and r["refusals"] <= r["extra"] <= n // 100
                    assert r["duplicate"] == n // 64 and (n - 1) * 500 < 64_000_000_000
                    if phase:
                        assert r["early"] == r["pending"] == n // 64
                else:
                    assert (n // 8000 - 1) * 4000000 < 64_000_000_000
                    r["extra"], r["live"] = 0, r["grants"]
                    if phase == 2:
                        assert r["pending"] > 0
                        live, extra, size = map(int, re.search(r"simultaneous=(\d+) extras=(\d+) size=(\d+)", log).groups())
                        assert live == n and r["refusals"] <= extra <= n // 100 and size <= cap
                        r["extra"], r["live"] = extra, live
                yield r


if __name__ == "__main__":
    root = Path(sys.argv[1])
    sizes = list(map(int, sys.argv[2:])) or list(LIMITS)
    rows = list(collect(root, sizes))
    with (root / "summary.csv").open("w") as f:
        writer = csv.DictWriter(f, fieldnames=COLUMNS)
        writer.writeheader()
        writer.writerows(rows)
    probes = sum(r[k] for r in rows for k in ("duplicate", "early", "pending"))
    print("verified", len(rows), "waves and", probes, "forbidden probes")
