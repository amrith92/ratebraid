#!/usr/bin/env python3
"""Separate JVMs for same-timestamp concurrent waves (diagnostic timing only)."""
import argparse
import csv
import pathlib
import subprocess

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("classpath")
    p.add_argument("output")
    p.add_argument("--seeds", default="82,83,84")
    p.add_argument("--workers", type=int, default=4)
    p.add_argument("--configs", default="exact-fifo:0,exact-fixed:131072,exact-fixed:524288,ratebraid:16384,ratebraid:65536")
    args = p.parse_args()
    out = pathlib.Path(args.output)
    out.mkdir(parents=True, exist_ok=False)
    with (out / "phases.csv").open("w", newline="") as handle:
        writer = None
        for seed in args.seeds.split(","):
            for config in args.configs.split(","):
                engine, width = config.split(":")
                stem = f"{engine}-{width}-{seed}"
                result = subprocess.run(["java", "-Xms128m", "-Xmx2g", "-XX:+UseSerialGC",
                    "-cp", args.classpath, "io.ratebraid.benchmarks.DynamicCardinalityConcurrent",
                    engine, width, str(args.workers), seed], capture_output=True, text=True, timeout=300)
                (out / f"{stem}.log").write_text(result.stdout + result.stderr)
                if result.returncode:
                    raise RuntimeError(stem)
                rows = list(csv.DictReader(result.stdout.splitlines()))
                assert len(rows) == 9 and all(int(row["unsafe"]) == 0 for row in rows), stem
                if writer is None:
                    writer = csv.DictWriter(handle, list(rows[0]))
                    writer.writeheader()
                writer.writerows(rows)
                handle.flush()
                print(stem, rows[2]["grants"], flush=True)

if __name__ == "__main__":
    main()
