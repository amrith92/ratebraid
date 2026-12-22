"""Run with assertions enabled, from any working directory."""
import csv
from pathlib import Path

if not __debug__:
    raise SystemExit("enable assertions")
with Path(__file__).with_name("results.csv").open() as stream:
    rows = list(csv.DictReader(stream))
assert len(rows) == 130
index = {}
for row in rows:
    key = tuple(row[k] for k in ("study", "trace", "adapter", "arm", "seed", "slots"))
    assert key not in index
    index[key] = row
    assert row["offered"] == "1000000" and row["unsafe"] == "0"
    assert int(row["granted"]) == int(row["matching"]) + int(row["extra"])
    assert int(row["reference"]) == int(row["matching"]) + int(row["missed"])
    assert 0 <= int(row["repeatRefusals"]) <= int(row["eligibleDenied"])
    if row["mode"] == "paced":
        assert 0 < int(row["p50Ns"]) <= int(row["p99Ns"]) <= int(row["p999Ns"]) <= int(row["maxNs"])
    else:
        assert row["p99Ns"] == "NA"
    if row["arm"] == "ref":
        assert row["missed"] == row["extra"] == row["eligibleDenied"] == "0"
for row in rows:
    profile = row["study"] if row["study"] in ("primary", "tight", "mixed") else "primary"
    ref = index[profile, row["trace"], "exact", "ref", "", ""]
    for field in ("tenants", "accounts", "lastNs", "serviceRate", "serviceBurst",
                  "tenantRate", "tenantBurst", "reference", "laterSecondReturns"):
        assert row[field] == ref[field]
    if (profile, row["trace"]) != ("primary", "cluster006"):
        assert row["missed"] == row["extra"] == row["eligibleDenied"] == "0"
    if row["study"] == "size" and row["slots"] == "16384":
        original = index["primary", row["trace"], "ratebraid", row["arm"], row["seed"], "16384"]
        assert all(row[k] == original[k] for k in row if k not in ("study", "spills"))
for slots in ("16384", "32768", "65536"):
    group = [r for r in rows if r["study"] == "size" and r["slots"] == slots]
    assert len(group) == 6
    print(slots, "positions")
    for k in ("bytes", "spills", "eligibleDenied", "missed"):
        values = [int(r[k]) for r in group]
        print(k, min(values), max(values))
