"""Apply a team's predeclared offline thresholds to aggregate pilot results."""
import argparse
import csv
import math
from pathlib import Path


VARIANTS = ("shared", "retry", "optimized")


def assess(rows, control, rounds, variant="shared"):
    if variant not in VARIANTS:
        raise ValueError("Unknown candidate")
    if rounds < 5:
        raise ValueError("Use at least five rounds for assessment")
    by_key = {(int(r["round"]), r["engine"]): r for r in rows}
    expected = {(i, e) for i in range(1, rounds + 1) for e in ("exact", "dense", "bucket", variant)}
    if set(by_key) != expected or len(rows) != len(expected):
        raise ValueError("Incomplete or duplicated pilot rounds")
    common = ("offers", "tenants", "accounts", "reference", "knownGood", "goodReference")
    if len({tuple(r[c] for c in common) for r in rows}) != 1:
        raise ValueError("Workload or reference changed")
    if len({r["tagSlots"] for r in rows if r["engine"] == variant}) != 1:
        raise ValueError("Placement size changed")
    for r in rows:
        ref, grant, match, miss, extra, unsafe, size = (
            int(r[k]) for k in ("reference", "granted", "matching", "missed", "extra", "unsafe", "bytes"))
        if (r["case"] != "local" or unsafe or size <= 0 or ref <= 0 or
                match + miss != ref or match + extra != grant or min(match, miss, extra) < 0 or
                (r["engine"] != variant and (miss or extra))):
            raise ValueError("Invalid pilot, safety failure, empty reference or control disagreement")
        if not 0 < ref <= int(r["offers"]) or int(r["p99Ns"]) < 0 or int(r["repeatRefusals"]) < 0:
            raise ValueError("Invalid counter or timing")
        if r["knownGood"]:
            good, approved, eligible, lost = (int(r[k]) for k in
                ("knownGood", "goodGranted", "goodReference", "goodMissed"))
            if not (0 <= lost <= min(miss, eligible) and eligible <= min(good, ref)
                    and eligible - lost <= approved <= min(good, grant, eligible - lost + extra)
                    and good <= int(r["offers"])):
                raise ValueError("Inconsistent labelled counters")
        elif any(r[k] for k in ("goodGranted", "goodReference", "goodMissed")):
            raise ValueError("Incomplete labels")
    candidate = [by_key[i, variant] for i in range(1, rounds+1)]
    def ppm(n, d):
        return max(1_000_000 * int(r[n]) / int(r[d]) for r in candidate)
    return {
        "missed reference approvals (ppm)": ppm("missed", "reference"),
        "missed labelled approvals (ppm)": ppm("goodMissed", "goodReference")
            if int(candidate[0]["goodReference"] or 0) > 0 else None,
        "repeat refusals (count)": max(int(r["repeatRefusals"]) for r in candidate),
        "all-call p99 (us)": max(int(r["p99Ns"]) for r in candidate) / 1000,
        "heap saving (%)": min(100 * (int(by_key[i, control]["bytes"]) - int(r["bytes"])) /
                               int(by_key[i, control]["bytes"]) for i, r in enumerate(candidate, 1))
    }


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("file", type=Path)
    p.add_argument("--variant", choices=VARIANTS, default="shared")
    p.add_argument("--control", required=True, choices=["bucket", "exact", "dense"])
    p.add_argument("--rounds", type=int, required=True)
    p.add_argument("--max-missed-ppm", type=float, required=True)
    p.add_argument("--max-good-missed-ppm", type=float, required=True)
    p.add_argument("--max-repeats", type=int, required=True)
    p.add_argument("--max-p99-us", type=float, required=True)
    p.add_argument("--min-saving-pct", type=float, required=True)
    a = p.parse_args()
    limits = [a.max_missed_ppm, a.max_good_missed_ppm, a.max_repeats, a.max_p99_us, a.min_saving_pct]
    if (any(not math.isfinite(x) or x < 0 for x in limits) or
            max(limits[:2]) > 1_000_000 or a.min_saving_pct > 100):
        p.error("Invalid thresholds")
    try:
        with a.file.open(newline="") as f:
            scores = assess(list(csv.DictReader(f)), a.control, a.rounds, a.variant)
    except (KeyError, ValueError, TypeError, csv.Error) as exc:
        p.error(str(exc))
    print("Candidate", a.variant, "control", a.control)
    passed = True
    for (name, value), limit in zip(scores.items(), limits):
        minimum = name == "heap saving (%)"
        ok = value is not None and (value >= limit if minimum else value <= limit)
        observed = "no labelled reference approvals" if value is None else f"{value:.6g}"
        print("OK" if ok else "REVIEW", name, observed, ">=" if minimum else "<=", limit)
        passed &= ok
    print("Eligible for shadow evaluation" if passed else "Hold for review")
    return 0 if passed else 1


if __name__ == "__main__":
    raise SystemExit(main())
