"""Extract the single-key smoke run from JMH 1.37 JSON files."""
import csv
import json
import math
import sys
from itertools import product
from pathlib import Path

folder = Path(sys.argv[1])
writer = csv.writer(sys.stdout, lineterminator="\n")
writer.writerow(["threads", "mode", "engine", "allow", "score", "unit", "p99Ns", "p999Ns", "bytesPerOp"])
for t, mode in product((1, 4), ("sample", "thrpt")):
    expected = set(product(("ratebraid", "exact", "bucket4j", "resilience4j"), ("true", "false")))
    for r in json.loads((folder / f"{mode}-{t}.json").read_text()):
        engine, allow = r["params"]["engine"], r["params"]["allow"]
        expected.remove((engine, allow))
        primary = r["primaryMetric"]
        percentiles = primary["scorePercentiles"] if mode == "sample" else {}
        allocated = r["secondaryMetrics"]["gc.alloc.rate.norm"]["score"]
        if (r["threads"] != t or r["mode"] != mode or r["forks"] != 1 or
                r["measurementIterations"] != 3 or r["warmupIterations"] != 2 or
                not math.isfinite(primary["score"]) or not math.isfinite(allocated)):
            raise ValueError("Incomplete or unexpected JMH configuration")
        writer.writerow([t, mode, engine, allow, primary["score"], primary["scoreUnit"],
                         percentiles.get("99.0", ""), percentiles.get("99.9", ""), allocated])
    if expected:
        raise ValueError(f"Missing cases {expected}")
