"""Run fresh JVMs in randomized blocks. Keep each group of paired results on the same VM."""
import csv
import random
import runpy
import subprocess
import sys
from pathlib import Path

cp, agent, workload, output = sys.argv[1:]
out = Path(output)
out.mkdir(parents=True, exist_ok=True)
opens = ["--add-opens=java.base/" + name + "=ALL-UNNAMED"
         for name in runpy.run_path("benchmarks/shared-pool-matrix.py")["MODULES"]]
prefix = ["java", "-Xms512m", "-Xmx2g", "-XX:+UseSerialGC"]
graph = [f"-javaagent:{agent}", *opens]
if workload == "boundary":
    for probe, args, options in [("core.OffGrid", [], []),
                                 ("core.CompactAudit", ["indexed"], []),
                                 ("benchmarks.Boundary", ["5", "indexed"], graph),
                                 ("benchmarks.Renew", ["5", "indexed"], [])]:
        with (out / (probe.split(".")[-1] + ".csv")).open("w") as f:
            subprocess.run([*prefix, *options, "-cp", cp, "io.ratebraid." + probe, *args],
                           check=True, stdout=f, timeout=420)
    sys.exit(0)

engines = ["renewal", "direct"]
if workload != "churn":
    engines += ["split", "indexed", "bypass", "blocks"]
rng = random.Random(46117)
with (out / "measure.csv").open("w") as f:
    writer = None
    order = 0
    for mode, seeds in [("time", range(731, 738)), ("graph", [731])]:
        for seed in seeds:
            rng.shuffle(engines)
            for engine in engines:
                cmd = [*prefix, *(graph if mode == "graph" else []),
                       "-cp", cp, "io.ratebraid.benchmarks.SharedPoolReplay",
                       engine, workload, str(seed), mode]
                proc = subprocess.run(cmd, check=True, stdout=subprocess.PIPE, text=True, timeout=240)
                rows = list(csv.DictReader(proc.stdout.splitlines()))
                assert len(rows) == (12 if workload == "churn" else 3)
                for i, row in enumerate(rows):
                    assert row["engine"] == engine and row["shape"] == workload
                    assert int(row["phase"]) == i and int(row["unsafe"]) == 0
                    record = dict(order=order, mode=mode, **row)
                    if writer is None:
                        writer = csv.DictWriter(f, fieldnames=list(record))
                        writer.writeheader()
                    writer.writerow(record)
                f.flush()
                print(order, mode, engine, seed, rows[2]["oracleHits"], rows[2]["p999ns"], flush=True)
                order += 1
