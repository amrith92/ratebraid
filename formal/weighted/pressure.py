"""Summarize one RATEBRAID_PRESSURE log per argument. Standard library only."""
import csv
import re
import sys
from collections import defaultdict
from pathlib import Path
from statistics import median

PROFILES = "balanced skew reverse swing jitter burst trap shock".split()
MODES = "postgres static pull8 pullQuiet pull8Delay pullQuietDelay".split()


def read(src):
    records = defaultdict(dict)
    budget = None
    for line in src.read_text().splitlines():
        match = re.search(r"(PRESSURE|PIPE|MISS|SKIP)_CSV,(\w+(?:,\w+)*)", line)
        if not match:
            continue
        kind, values = match.groups()
        if kind == "PRESSURE":
            assert budget is None and values in ("half", "full")
            budget = 200 if values == "half" else 400
            continue
        fields = values.split(",")
        if kind != "PIPE":
            assert fields.pop(0) == "8"
        trial, profile, mode, *numbers = fields
        assert profile in PROFILES and mode in MODES and trial in "12345"
        row = records[profile, mode, int(trial)]
        assert kind not in row
        row[kind] = list(map(int, numbers))
    assert budget and len(records) == 240
    return budget, records


def summarize(src):
    cap, data = read(src)
    groups = defaultdict(list)
    with src.with_suffix(".csv").open("w") as f:
        out = csv.writer(f)
        out.writerow(("profile mode trial left right tokens work paise elapsed_ns reserve_p99_ns "
                      "success_p99_ns all_p99_ns calls funded skipped denied_calls").split())
        for key in sorted(data):
            profile, mode, trial = key
            row = data[key]
            a, b, x, y, z, elapsed, reserve, success, end, ticks, longest, moves = row["PIPE"]
            n = a + b
            assert 0 < n < cap and x + 8*y == 56*n
            assert x <= cap*32 and y <= cap*3 and z <= cap*7
            assert ticks == longest == moves == 0 and min(reserve, success, end) > 0
            skipped = row["SKIP"][0] if mode.startswith("pullQuiet") else 0
            calls, funded = (400 if mode == "postgres" else 0), 0
            denied = 0
            if mode.startswith("pull"):
                calls, funded = row["MISS"]
                denied = calls - funded
                assert 0 <= funded <= calls and 400-n <= calls+skipped <= 400
                assert 0 <= skipped <= 400-n
            out.writerow([*key, *row["PIPE"][:9], calls, funded, skipped, denied])
            sample = [n, x*100/(32*cap), y*100/(3*cap), z*100/(7*cap), calls/4,
                      funded, denied, skipped, reserve/1e6, success/1e6, end/1e6]
            groups[profile, mode].append(sample)
            groups["all", mode].append(sample)
    lines = [f"# Pressure replay at {cap}/400 capacity", "",
             "Depth eight. Each profile has five trials of 400 attempts. Counts and percentages "
             "are means per trial. Latencies are medians of trial p99s in ms. Coordination "
             "counts attempts contacting a peer or PostgreSQL. Funded and refused count peer replies only.",
             "", "| Profile | Mode | OK | Token % | Work % | Bill % | Coord % | Funded | Refused | Skipped | Reserve p99 | Success p99 | All p99 |",
             "|---|---|" + "---:|"*11]
    for profile in ["all", *PROFILES]:
        for mode in MODES:
            samples = groups[profile, mode]
            assert len(samples) == (40 if profile == "all" else 5)
            stats = [sum(c)/len(c) if i < 8 else median(c) for i, c in enumerate(zip(*samples))]
            lines.append(f"| {profile} | {mode} | " + " | ".join(f"{v:.2f}" for v in stats) + " |")
    lines += ["", "## Paired differences against current hybrid", "",
              "Negative counts mean fewer completions. Each trial uses the same input trace. "
              "Thread schedules can differ. Timings exclude time between windows.", "",
              "| Profile | Mode | Completion differences | Reserve p99 range (ms) | All p99 range (ms) |",
              "|---|---|---|---|---|"]
    for profile in PROFILES:
        for mode in ("pullQuiet", "pullQuietDelay"):
            samples = groups[profile, mode]
            base = groups[profile, mode.replace("Quiet", "8")]
            delta = [u[0]-v[0] for u, v in zip(samples, base)]
            ranges = ["%.2f–%.2f" % (min(r[i] for r in samples), max(r[i] for r in samples)) for i in (8, 10)]
            lines.append(f"| {profile} | {mode} | {delta} | {ranges[0]} | {ranges[1]} |")
    src.with_suffix(".md").write_text("\n".join(lines) + "\n")


for arg in sys.argv[1:]:
    summarize(Path(arg))
