#!/usr/bin/env python3
"""Measure instance graph sizes separately from timing using a premain agent."""
import argparse
import csv
import pathlib
import subprocess

MODULES = ["java.lang", "java.lang.invoke", "java.lang.ref", "java.util",
           "java.util.concurrent", "java.util.concurrent.atomic", "java.util.concurrent.locks",
           "java.math", "java.time", "java.io", "java.security"]
MAIN = "io.ratebraid.benchmarks.ArchetypeFootprint"


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("classpath")
    ap.add_argument("agent")
    ap.add_argument("output")
    ap.add_argument("--attempts", type=int, default=1000000)
    ap.add_argument("--universe", type=int, default=10000000)
    ap.add_argument("--scenario", default="cardinality-churn")
    ap.add_argument("--seeds", default="42,43,44")
    ap.add_argument("--configs", default="primitive:65536,bucket4j:65536,ratebraid:65536,ratebraid:262144,ratebraid:524288,ratebraid:1048576,bounded:524288,bounded:1048576")
    ap.add_argument("--heap", default="3g")
    args = ap.parse_args()
    out = pathlib.Path(args.output)
    out.mkdir(parents=True, exist_ok=False)
    with (out / "footprint.csv").open("w", newline="") as handle:
        writer = None
        for seed in args.seeds.split(","):
            for config in args.configs.split(","):
                engine, width = config.split(":")
                cmd = ["java", "-Xms128m", f"-Xmx{args.heap}", "-XX:+UseSerialGC",
                       f"-javaagent:{args.agent}"]
                cmd += [f"--add-opens=java.base/{module}=ALL-UNNAMED" for module in MODULES]
                cmd += ["-cp", args.classpath, MAIN, engine, args.scenario, str(args.attempts),
                        str(args.universe), seed, width, "4096"]
                p = subprocess.run(cmd, capture_output=True, text=True, timeout=300)
                stem = f"{engine}-{width}-{seed}"
                (out / (stem + ".txt")).write_text(p.stdout + p.stderr)
                if p.returncode:
                    raise RuntimeError(f"{stem} failed; raw evidence retained")
                row, = csv.DictReader(p.stdout.splitlines())
                if writer is None:
                    writer = csv.DictWriter(handle, list(row))
                    writer.writeheader()
                writer.writerow(row)
                handle.flush()
                print(stem, row["reachableBytes"], row["allowed"], flush=True)


if __name__ == "__main__":
    main()
