"""Check the published dedicated rows and regenerate the metric tables."""
import csv
import json
from pathlib import Path
from statistics import median as med

root = Path(__file__).resolve().parent
engines = "shared shared-16 shared-4 isolated packed wide matched compact bucket4j exact".split()
shapes = "balanced skew overlap nominal-balanced nominal-skew".split()
seeds = list(range(82, 87))
jobs = json.loads((root / "order.json").read_text())
data = {}
controls = {}
for mode in ("time", "graph"):
    with (root / (mode + ".csv")).open() as f:
        rows = list(csv.DictReader(f))
    order = [(e, s, i, p) for m, e, s, i in jobs if m == mode for p in range(3)]
    expected = {(e, s, i, p) for e in engines for s in shapes
                for i in (seeds if mode == "time" else [82]) for p in range(3)}
    assert len(order) == len(expected) == len(rows) and set(order) == expected
    for r, key in zip(rows, order):
        assert (r["engine"], r["shape"], int(r["seed"]), int(r["phase"])) == key
        trace = key[1:]
        oracle = r["oracle"], r["protectedOracle"]
        assert controls.setdefault(trace, oracle) == oracle
        assert int(r["unsafe"]) == 0
        assert int(r["liveSharedSlots"]) <= int(r["mappedSlots"])
        assert int(r["offers"]) == (24000 if r["shape"].startswith("nominal-") else 120000)
    data[mode] = rows


def table_row(engine, shape, phase):
    def select(mode):
        return [{k: int(v) for k, v in r.items() if k not in ("engine", "shape")}
                for r in data[mode] if r["shape"] == shape and r["engine"] == engine
                and (phase is None or r["phase"] == str(phase))]

    timing, graph = select("time"), select("graph")
    forks = [[r for r in timing if r["seed"] == i] for i in seeds]

    def ratios(key, divisor):
        return [100 * sum(r[key] for r in fork) / sum(r[divisor] for r in fork)
                for fork in forks]

    def measure(col, divisor):
        return med(med(r[col] for r in fork) / divisor for fork in forks)

    grant = ratios("grants", "oracle")
    protected = med(ratios("protectedGrants", "protectedOracle"))
    fill = "–"
    if all(r["mappedSlots"] for r in timing):
        fill = f"{med(ratios('liveSharedSlots', 'mappedSlots')):.2f}"
    size = med(r["reachableBytes"] / 2**20 for r in graph)
    debts = med(r["liveDebts"] * 2**20 / r["reachableBytes"] for r in graph)
    return (f"| {engine} | {med(grant):.2f} | {min(grant):.2f}–{max(grant):.2f} | "
            f"{protected:.2f} | {fill} | {size:.3f} | {debts:,.0f} | "
            f"{measure('p99ns', 1000):.2f} | {measure('p999ns', 1000):.2f} | "
            f"{measure('maintenanceNs', 1e6):.2f} |")


sections = [(s, None) for s in shapes] + [("overlap", p) for p in range(3)]
out = []
for shape, phase in sections:
    out += ["## " + shape + (f" phase {phase + 1}" if phase is not None else ""), "",
            "| Engine | Grant % | Range % | Protected % | Live / mapped % | Graph MiB | "
            "Debts/MiB | p99 µs | p99.9 µs | Sweep ms |",
            "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|"]
    out.extend(table_row(e, shape, phase) for e in engines)
    out.append("")
print("\n".join(out).rstrip())
