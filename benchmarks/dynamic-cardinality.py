#!/usr/bin/env python3
"""Run isolated replay forks; timing and footprint are deliberately separate."""
import argparse
import csv
import pathlib
import subprocess

MAIN = "io.ratebraid.benchmarks.DynamicCardinality"
MODULES = ["java.lang", "java.lang.invoke", "java.lang.ref", "java.util",
           "java.util.concurrent", "java.util.concurrent.atomic", "java.util.concurrent.locks",
           "java.math", "java.time", "java.io", "java.security"]
CONFIGS = "exact-grow:0,exact-shrink:0,exact-fifo:0,exact-fixed:131072,exact-fixed:524288,exact-fifo-fixed:131072,ratebraid:16384,ratebraid:65536,bucket4j:0"

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("classpath")
    p.add_argument("output")
    p.add_argument("--agent")
    p.add_argument("--mode", choices=["timing", "footprint"], default="timing")
    p.add_argument("--seeds", default="82,83,84")
    p.add_argument("--recoveries", default="4,64")
    p.add_argument("--configs", default=CONFIGS)
    args = p.parse_args()
    if args.mode == "footprint" and not args.agent:
        p.error("--agent required in footprint mode")
    out = pathlib.Path(args.output)
    out.mkdir(parents=True, exist_ok=False)
    with (out / "phases.csv").open("w", newline="") as handle:
        writer = None
        for recovery in args.recoveries.split(","):
            for seed in args.seeds.split(","):
                for choice in args.configs.split(","):
                    engine, width = choice.split(":")
                    cmd = ["java", "-Xms128m", "-Xmx2g", "-XX:+UseSerialGC"]
                    if args.mode == "footprint":
                        cmd += [f"-javaagent:{args.agent}"] + [f"--add-opens=java.base/{m}=ALL-UNNAMED" for m in MODULES]
                    cmd += ["-cp", args.classpath, MAIN, args.mode, engine, width, "4096", seed, recovery]
                    result = subprocess.run(cmd, capture_output=True, text=True, timeout=300)
                    stem = f"{engine}-{width}-{seed}-{recovery}"
                    (out / f"{stem}.log").write_text(result.stdout + result.stderr)
                    if result.returncode:
                        raise RuntimeError(f"{stem} failed; raw log retained")
                    rows = list(csv.DictReader(result.stdout.splitlines()))
                    assert len(rows) == 9 and all(int(row["unsafe"]) == 0 for row in rows), stem
                    if engine in {"exact-grow", "exact-shrink", "exact-fifo", "bucket4j"}:
                        assert all(int(r["legalDenials"]) == 0 and r["grants"] == r["idealGrants"]
                                   and r["goodGrants"] == r["idealGood"] for r in rows), stem
                    if writer is None:
                        writer = csv.DictWriter(handle, list(rows[0]))
                        writer.writeheader()
                    writer.writerows(rows)
                    handle.flush()
                    print(stem, rows[2]["grants"], rows[2]["idealGrants"], flush=True)

if __name__ == "__main__":
    main()
