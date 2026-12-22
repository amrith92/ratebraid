#!/usr/bin/env python3
"""Randomized fresh-JVM shared-page versus fixed and practical exact controls."""
import argparse
import csv
import itertools
import json
import pathlib
import random
import statistics
import subprocess

MODULES = ["java.lang", "java.lang.invoke", "java.lang.ref", "java.util",
           "java.util.concurrent", "java.util.concurrent.atomic", "java.util.concurrent.locks",
           "java.math", "java.time", "java.io", "java.security"]
ENGINES = ["shared", "shared-half", "isolated", "bucket4j", "exact"]
SHAPES = ["skew", "balanced"]


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("classpath")
    p.add_argument("agent")
    p.add_argument("output")
    p.add_argument("--seeds", default="82,83,84,85,86")
    p.add_argument("--prior-jar", help="Pinned #42 JAR for the prior-fine engine")
    p.add_argument("--cpu", type=int)
    p.add_argument("--engines", default=",".join(ENGINES))
    p.add_argument("--shapes", default=",".join(SHAPES))
    args = p.parse_args()
    out = pathlib.Path(args.output)
    out.mkdir(parents=True, exist_ok=True)
    seed = [int(s) for s in args.seeds.split(",")]
    engines = args.engines.split(",")
    shapes = args.shapes.split(",")
    if "prior-fine" in engines and not args.prior_jar:
        p.error("prior-fine requires --prior-jar")
    jobs = [("time", e, s, i) for e, s, i in itertools.product(engines, shapes, seed)]
    jobs += [("graph", e, s, seed[0]) for e, s in itertools.product(engines, shapes)]
    random.Random(20261221).shuffle(jobs)
    (out / "order.json").write_text(json.dumps(jobs, indent=2) + "\n")
    rows = {"time": [], "graph": []}
    for mode, engine, shape, i in jobs:
        cmd = ([] if args.cpu is None else ["taskset", "-c", str(args.cpu)])
        cmd += ["java", "-Xms512m", "-Xmx2g", "-XX:+UseSerialGC"]
        if mode == "graph":
            cmd += [f"-javaagent:{args.agent}"]
            cmd += [f"--add-opens=java.base/{module}=ALL-UNNAMED" for module in MODULES]
        prior = engine == "prior-fine"
        cmd += ["-cp", args.prior_jar if prior else args.classpath, "io.ratebraid.benchmarks.SharedPoolReplay",
                "fine" if prior else engine, shape, str(i), mode]
        proc = subprocess.run(cmd, capture_output=True, text=True, timeout=240)
        stem = f"{mode}-{engine}-{shape}-{i}"
        (out / (stem + ".log")).write_text(proc.stdout + "\n" + proc.stderr)
        if proc.returncode != 0:
            raise RuntimeError(f"{stem} failed; see logs")
        rs = list(csv.DictReader(proc.stdout.splitlines()))
        assert len(rs) == 3 and all(int(r["unsafe"]) == 0 for r in rs)
        if prior:
            for r in rs:
                if r["engine"] != "fine":
                    raise RuntimeError("unexpected baseline")
                r["engine"] = engine
        rows[mode].extend(rs)
        with (out / f"{mode}.csv").open("w") as f:
            w = csv.DictWriter(f, fieldnames=list(rs[0]))
            w.writeheader()
            w.writerows(rows[mode])
        print(stem, [r["grants"] for r in rs], flush=True)

    report = ["# Shared exact page arena: segmented storage comparison",
              "", "Fresh warmed timing forks and separate reachable-graph runs. Virtual time. Admission timings exclude maintenance and HTTP.",
              "", "| Mode | JVM forks | Offers | Unsafe |", "|---|---:|---:|---:|"]
    for mode, data in rows.items():
        report.append(f"| {mode} | {len(data)//3} | {sum(int(r['offers']) for r in data):,} | {sum(int(r['unsafe']) for r in data)} |")
    for shape in shapes:
        report += ["", f"## {shape}", "",
                   "| Phase | Engine | Grant/oracle % | Protected/oracle % | Graph MiB | Live keyed obligations/MiB | p99 / p99.9 µs | Released pages | Free pages | Live / mapped % | Maintenance ms |",
                   "|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|"]
        for phase in range(3):
            for e in engines:
                t = [r for r in rows["time"] if r["shape"] == shape and r["engine"] == e and int(r["phase"]) == phase]
                g = [r for r in rows["graph"] if r["shape"] == shape and r["engine"] == e and int(r["phase"]) == phase]
                m = lambda k: statistics.median(int(r[k]) for r in t)
                ratio = lambda n,d: statistics.median(100*int(r[n])/int(r[d]) for r in t)
                mem = statistics.median(int(r["reachableBytes"])/2**20 for r in g)
                density = statistics.median(int(r["liveDebts"])/(int(r["reachableBytes"])/2**20) for r in g)
                fill = f"{ratio('liveSharedSlots', 'mappedSlots'):.2f}" if all(int(r['mappedSlots']) for r in t) else "–"
                report.append(f"| {phase} | {e} | {ratio('grants','oracle'):.2f} | {ratio('protectedGrants','protectedOracle'):.2f} | {mem:.3f} | {density:,.0f} | {m('p99ns')/1000:.2f} / {m('p999ns')/1000:.2f} | {m('releasedPages'):.0f} | {m('freePages'):.0f} | {fill} | {m('maintenanceNs')/1e6:.2f} |")
    report += ["", "Live keyed obligations/MiB counts outstanding actual-grant debts across independent keyed namespaces in the same graph fork; not exact retained entries or information bits.",
               "Protected is a measurement-only low-volume route cohort, not a guaranteed service class. Unequal grant utility precludes unconditional latency rankings.",
               "Maintenance time is measured separately; it is an explicit, synchronous clock-domain sweep at phase boundaries."]
    (out / "report.md").write_text("\n".join(report)+"\n")


if __name__ == "__main__":
    main()
