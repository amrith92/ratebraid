"""Validate counts, report medians across forks and paired comparisons."""
import csv
import json
import math
from pathlib import Path
from statistics import mean, median, stdev
import sys

from run import CASES, ENGINES, OVERLOAD


def require(ok, path):
    if not ok:
        raise ValueError(path)


def read(path, mode, shape, engine):
    with path.open() as f:
        rows = list(csv.DictReader(f))
    require(len(rows) == 1, path)
    r = {k: int(v) for k, v in rows[0].items()}
    seconds = r["elapsed"] / 1e9
    calls, grants, good, useful = (r[k] for k in ("calls", "grants", "goodCalls", "goodGrants"))
    require(seconds >= 2 and 0 < good <= calls and 0 <= useful <= min(good, grants)
            and 0 <= grants - useful <= calls - good, path)
    require(r["p50"] <= r["p99"] <= r["p999"] and r["goodP50"] <= r["goodP99"] <= r["goodP999"], path)
    require(0 <= r["over500"] <= r["over100"] <= calls and 0 <= r["good500"] <= r["good100"] <= good, path)
    if shape in ("adversarial", "rotating"):
        require(0 <= calls - 8 * good <= 56, path)
    else:
        require(calls == good, path)
    rate = 1000 if mode == "scarce" else 80000
    if mode == "funded":
        require(good == useful, path)
    else:
        require(grants <= 800 + rate * r["elapsed"] // 10**9, path)
    result = dict(attemptsPerSec=calls/seconds, grantsPerSec=grants/seconds, usefulPerSec=useful/seconds,
                  p50ns=r["p50"], p99us=r["p99"]/1000, p999us=r["p999"]/1000,
                  usefulCallsP99us=r["goodP99"]/1000, usefulCallsP999us=r["goodP999"]/1000,
                  at100usPct=r["over100"]*100/calls, at500usPct=r["over500"]*100/calls,
                  usefulAt100usPct=r["good100"]*100/good, usefulAt500usPct=r["good500"]*100/good,
                  goodSuccessPct=useful*100/good)
    if "grant99" in r:
        require(0 <= r["grant99"] <= r["grant999"] and 0 <= r["cached"] <= calls-grants, path)
        if engine == "async":
            require(r["visits"] > 0 and r["slow"] == 0, path)
        else:
            require(0 <= r["visits"] <= (calls-r["cached"])*22, path)
        result.update(grantP99us=r["grant99"]/1000, grantP999us=r["grant999"]/1000,
                      visitsPerSec=r["visits"]/seconds, visitsPerGrant=r["visits"]/grants,
                      cachedPct=r["cached"]*100/calls)
    if mode != "funded":
        budget = 800 + rate * r["elapsed"] // 10**9
        result.update(capacityPct=grants*100/budget, usefulCapacityPct=useful*100/budget)
    if engine == "shared":
        require(r["slow"] == -1, path)
    else:
        require(0 <= r["slow"] <= grants and grants > 0, path)
        result["reclaimGrantPct"] = r["slow"]*100/grants
    return result


def report(directory):
    blocks = json.loads((directory/"metadata.json").read_text())["blocks"]
    require(blocks >= 1, directory)
    raw, rows, pairs = [], [], []
    overload = (directory/"scarce-balanced-0-certified.csv").exists()
    engines = ("pair", "certified") if overload else ENGINES
    cases = OVERLOAD if overload else CASES
    if "async" in json.loads((directory/"metadata.json").read_text()).get("engines", []):
        cases = OVERLOAD[:-1]
        engines = ("shared", "certified", "async")
    for mode, shape in cases:
        samples = {}
        for engine in engines:
            trials = [read(directory/f"{mode}-{shape}-{b}-{engine}.csv", mode, shape, engine)
                      for b in range(blocks)]
            samples[engine] = {k: [t[k] for t in trials] for k in trials[0]}
            raw.extend(dict(mode=mode, shape=shape, engine=engine, block=b, **trial)
                       for b, trial in enumerate(trials))
            rows.append(dict(mode=mode, shape=shape, engine=engine,
                             **{k: median(v) for k, v in samples[engine].items()}))
        for reference in engines[:-1]:
            for k, control in samples[reference].items():
                new = samples[engines[-1]][k]
                row = dict(mode=mode, shape=shape, reference=reference, metric=k,
                           lower=sum(y < x for x, y in zip(control, new)),
                           higher=sum(y > x for x, y in zip(control, new)))
                if min(new + control) > 0 and blocks == 6:
                    log = [math.log(y/x) for x, y in zip(control, new)]
                    m, d = mean(log), 2.570582 * stdev(log) / math.sqrt(blocks)
                    row.update(ratio=math.exp(m), low95=math.exp(m-d), high95=math.exp(m+d))
                pairs.append(row)
    for name, data in [("summary", rows), ("blocks", raw), ("comparisons", pairs)]:
        with (directory / (name+".csv")).open("w", newline="") as f:
            writer = csv.DictWriter(f, list(dict.fromkeys(k for row in data for k in row)))
            writer.writeheader()
            writer.writerows(data)


if __name__ == "__main__":
    report(Path(sys.argv[1]))
