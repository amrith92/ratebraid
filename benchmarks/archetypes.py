#!/usr/bin/env python3
"""Run fresh JVMs, keep all samples, and check matched exact decisions."""
import argparse
import csv
import itertools
import json
import os
import pathlib
import platform
import subprocess

SCENARIOS = {
    "abuse-clean": 4000, "abuse-flood": 20000, "abuse-no-signal": 20000,
    "abuse-shared": 20000, "abuse-signal-leak": 20000,
    "tenant-balanced": 20000, "tenant-hot": 20000,
    "region-skew": 10000, "region-shift": 10000,
    "cardinality-reuse": 20000, "cardinality-churn": 20000, "cardinality-late-legit": 20000,
    "dependency-balanced": 20000, "dependency-batch": 20000,
}
MAIN = "io.ratebraid.benchmarks.ArchetypeReplay"


def run(args):
    out = pathlib.Path(args.output)
    out.mkdir(parents=True, exist_ok=False)
    results = []
    provenance = {
        "command": vars(args), "host": platform.platform(),
        "processors": os.cpu_count(),
        "java": subprocess.run(["java", "-version"], capture_output=True, text=True).stderr,
    }
    (out / "provenance.json").write_text(json.dumps(provenance, indent=2))
    scenarios = args.scenarios.split(",") if args.scenarios else list(SCENARIOS)
    seeds = [int(s) for s in args.seeds.split(",")]
    with (out / "replay.csv").open("w", newline="") as handle:
        writer = None
        for scenario, seed in itertools.product(scenarios, seeds):
            count = args.attempts or args.seconds * SCENARIOS[scenario]
            configs = [("primitive", 65536), ("bucket4j", 65536)]
            configs += [("ratebraid", int(w)) for w in args.widths.split(",") if w]
            configs += [("bounded", int(w)) for w in args.fixed_slots.split(",") if w]
            if scenario.startswith("region"):
                configs += [("pooled", 65536)]
            # Rotate order across seeds; never run competing JVMs concurrently.
            shift = seed % len(configs)
            configs = configs[shift:] + configs[:shift]
            pair = {}
            for engine, width in configs:
                cmd = ["java", "-Xms128m", f"-Xmx{args.heap}", "-XX:+UseSerialGC", "-cp",
                       args.classpath, MAIN, engine, scenario, str(count), str(args.universe),
                       str(seed), str(width), str(args.hot)]
                proc = subprocess.run(cmd, capture_output=True, text=True, timeout=args.timeout)
                stem = f"{scenario}-{seed}-{engine}-{width}"
                (out / (stem + ".txt")).write_text(proc.stdout + proc.stderr)
                if proc.returncode:
                    raise RuntimeError(f"{stem} failed; retained raw output")
                row, = csv.DictReader(proc.stdout.splitlines())
                if writer is None:
                    writer = csv.DictWriter(handle, fieldnames=list(row))
                    writer.writeheader()
                writer.writerow(row)
                handle.flush()
                pair[(engine, width)] = row
                results.append(row)
                print(stem, "good", row["good"], "/", row["oracleGood"],
                      "legal denied", row["legalDenied"], flush=True)
            assert len({r["inputHash"] for r in pair.values()}) == 1, "input mismatch"
            a, b = pair[("primitive", 65536)], pair[("bucket4j", 65536)]
            assert a["decisionHash"] == b["decisionHash"], "exact decision mismatch"
            for (engine, _), row in pair.items():
                if engine != "pooled":
                    assert row["oracleGood"] == a["oracleGood"] and row["oracleAllowed"] == a["oracleAllowed"]
                assert int(row["unsafe"]) == int(row["globalUnsafe"]) == 0
    print(f"{len(results)} fresh JVM cases completed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("classpath", help="JMH fat JAR or compiled classes plus dependencies")
    parser.add_argument("output")
    parser.add_argument("--scenarios", default="")
    parser.add_argument("--seconds", type=int, default=5)
    parser.add_argument("--attempts", type=int, default=0, help="override event count")
    parser.add_argument("--universe", type=int, default=1000000)
    parser.add_argument("--seeds", default="42,43,44")
    parser.add_argument("--widths", default="65536")
    parser.add_argument("--hot", type=int, default=4096)
    parser.add_argument("--fixed-slots", default="", help="comma-separated fixed exact slots per keyed policy")
    parser.add_argument("--heap", default="1g")
    parser.add_argument("--timeout", type=int, default=180)
    run(parser.parse_args())
