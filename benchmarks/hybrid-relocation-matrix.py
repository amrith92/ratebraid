#!/usr/bin/env python3
"""Paired lifecycle candidate comparison on one machine. No cloud actions."""
import argparse
import csv
import itertools
import json
import pathlib
import random
import shutil
import statistics
import subprocess
import time

MAIN = "io.ratebraid.benchmarks.DynamicCardinality"
WAVES = "io.ratebraid.benchmarks.DynamicCardinalityConcurrent"
MODULES = ["java.lang", "java.lang.invoke", "java.lang.ref", "java.util",
           "java.util.concurrent", "java.util.concurrent.atomic", "java.util.concurrent.locks",
           "java.math", "java.time", "java.io", "java.security"]
VARIANTS = ["v1", "v2", "fixed"]
CONDITIONS = [(1, 4), (1, 64), (4, 64)]
PHASES = ["pressure-1", "pressure-2", "drain-late"]


def interval(xs):
    """Exact five-seed paired percentile bootstrap; descriptive only."""
    m = statistics.median(xs)
    if len(xs) < 5:
        return f"{m:.2f} [{min(xs):.2f}, {max(xs):.2f}] range"
    samples = sorted(statistics.median(s) for s in itertools.product(xs, repeat=len(xs)))
    return f"{m:.2f} [{samples[int(.025*(len(samples)-1))]:.2f}, {samples[int(.975*(len(samples)-1))]:.2f}] boot95"


def read(path):
    with path.open() as f:
        return list(csv.DictReader(f))


def summarize(out, quick):
    data = {mode: read(out / f"{mode}.csv") for mode in ["timing", "footprint", "concurrent"]}
    report = ["# Paired lifecycle relocation study" + (" — local smoke" if quick else ""),
              "", "Virtual arrival time and coordinated waves, not open-loop service latency.",
              "All timings include every attempt, including denials. Separate graph snapshots.",
              "Paired percentiles across seeds are descriptive, not population SLO bounds.",
              "", "| Mode | Forks | Attempts | Unsafe |", "|---|---:|---:|---:|"]
    for mode, rs in data.items():
        report.append(f"| {mode} | {len(rs)//9} | {sum(int(r['offers']) for r in rs):,} | {sum(int(r['unsafe']) for r in rs)} |")
    for scale, horizon in CONDITIONS:
        report.extend(["", f"## Scale {scale}; recovery {horizon}s",
                       "| Phase | Variant | Grant / oracle % | Good / oracle % | Late good / oracle % | p99 / p99.9 us | Graph MiB |",
                       "|---|---|---:|---:|---:|---:|---:|"])
        def subset(rs, variant, phase):
            return [r for r in rs if r["variant"]==variant and r["phase"]==phase
                    and int(r["scale"])==scale and int(r["recoverySec"])==horizon]
        for phase in PHASES:
            for variant in VARIANTS:
                rs = subset(data["timing"], variant, phase)
                if not rs:
                    continue
                def pct(n,d):
                    return statistics.median(100*int(r[n])/int(r[d]) for r in rs)
                m = lambda col: statistics.median(int(r[col]) for r in rs)
                fs = subset(data["footprint"], variant, phase)
                mem = f"{statistics.median(int(r['reachableBytes']) for r in fs)/2**20:.3f}" if fs else "—"
                report.append(f"| {phase} | {variant} | {pct('grants','idealGrants'):.2f} | {pct('goodGrants','idealGood'):.2f} | {pct('lateGoodGrants','idealLateGood'):.2f} | {m('p99ns')/1e3:.2f} / {m('p999ns')/1e3:.2f} | {mem} |")
        report.extend(["", "| Pressure-1 paired v2 minus control | Seeds | Grant Δ pp | Good Δ pp | Late-good Δ pp | p99.9 Δ % (*) |",
                       "|---|---:|---:|---:|---:|---:|"])
        aa = {r["seed"]:r for r in subset(data["timing"],"v2","pressure-1")}
        for control in ["v1","fixed"]:
            bb = {r["seed"]:r for r in subset(data["timing"],control,"pressure-1")}
            pairs = [(aa[s],bb[s]) for s in sorted(aa.keys() & bb.keys())]
            if not pairs:
                continue
            def deltas(n,d):
                return [100*(int(a[n])/int(a[d])-int(b[n])/int(b[d])) for a,b in pairs]
            agg, good, late = [deltas(n,d) for n,d in [("grants","idealGrants"),("goodGrants","idealGood"),("lateGoodGrants","idealLateGood")]]
            matched = all(abs(x)<=1 for x in agg+good)
            latency = interval([100*(int(a["p999ns"])/int(b["p999ns"])-1) for a,b in pairs]) if matched else "—"
            report.append(f"| {control} | {len(pairs)} | {interval(agg)} | {interval(good)} | {interval(late)} | {latency} |")
    report.extend(["", "(*) Paired latency comparison suppressed when aggregate or labelled-good utility differs by more than one percentage point in any pair.",
                   "", "## Four-worker waves",
                   "| Variant | Pressure grants | Pressure good grants | p99 / p99.9 us | Attempts/s | Drain p99.9 us |",
                   "|---|---:|---:|---:|---:|---:|"])
    for variant in VARIANTS:
        p = [r for r in data["concurrent"] if r["phase"]=="pressure-1" and r["variant"]==variant]
        d = [r for r in data["concurrent"] if r["phase"]=="drain-late" and r["variant"]==variant]
        m = lambda rs,col: statistics.median(float(r[col]) for r in rs)
        report.append(f"| {variant} | {m(p,'grants'):,.0f} | {m(p,'goodGranted'):,.0f} | {m(p,'p99ns')/1e3:.2f} / {m(p,'p999ns')/1e3:.2f} | {m(p,'waveOpsPerSecond'):,.0f} | {m(d,'p999ns')/1e3:.2f} |")
    (out/"report.md").write_text("\n".join(report)+"\n")


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("baseline")
    p.add_argument("candidate")
    p.add_argument("agent")
    p.add_argument("output")
    p.add_argument("--cpus")
    p.add_argument("--quick",action="store_true")
    args=p.parse_args()
    out=pathlib.Path(args.output).resolve()
    out.mkdir(parents=True,exist_ok=False)
    raw=out/"raw"
    raw.mkdir()
    seeds=[82] if args.quick else [82,83,84,85,86]
    conditions=[(1,64)] if args.quick else CONDITIONS
    schedule=[]
    for seed in seeds:
        for scale,h in conditions:
            variants=list(VARIANTS)
            random.Random(seed*100+scale+h).shuffle(variants)
            schedule.extend(("timing",scale,h,seed,v) for v in variants)
    for scale,h in conditions:
        schedule.extend(("footprint",scale,h,82,v) for v in VARIANTS)
    for seed in seeds:
        variants=list(VARIANTS)
        random.Random(4101+seed).shuffle(variants)
        schedule.extend(("concurrent",1,64,seed,v) for v in variants)
    (out/"order.json").write_text(json.dumps(schedule,indent=2))
    for number,(mode,scale,h,seed,v) in enumerate(schedule):
        stem=f"{number:03d}-{mode}-{scale}-{h}-{v}-{seed}"
        cp=args.candidate if v=="v2" else args.baseline
        engine,width,hot=("exact-fixed","524288","4096") if v=="fixed" else ("hybrid","8192","360448")
        cmd=["java","-Xms256m","-Xmx4g","-XX:+UseSerialGC",
             "-Xlog:gc*,safepoint:file="+str(raw/(stem+".gc.log"))+":time,uptimemillis,level,tags"]
        if mode=="footprint":
            cmd+=["-javaagent:"+str(pathlib.Path(args.agent).resolve())]+[f"--add-opens=java.base/{m}=ALL-UNNAMED" for m in MODULES]
        cmd+=["-cp",cp]
        if mode=="concurrent":
            cmd += [WAVES,engine,width,"4",str(seed),hot,"warm"]
        else:
            cmd += [MAIN,mode,engine,width,hot,str(seed),str(h),str(scale)]
            if mode=="timing":
                cmd += ["warm"]
        if args.cpus:
            cmd=["taskset","-c",args.cpus]+cmd
        timer=shutil.which("time")
        if timer:
            cmd=[timer,"-v","-o",str(raw/(stem+".rss.txt"))]+cmd
        elif not args.quick:
            raise RuntimeError("GNU time required for full run")
        (raw/(stem+".cmd.json")).write_text(json.dumps(cmd))
        start=time.monotonic()
        result=subprocess.run(cmd,capture_output=True,text=True,timeout=300)
        (raw/(stem+".stdout")).write_text(result.stdout)
        (raw/(stem+".stderr")).write_text(result.stderr)
        if result.returncode:
            raise RuntimeError(stem+" failed")
        rs=list(csv.DictReader(result.stdout.splitlines()))
        assert len(rs)==9 and all(int(r["unsafe"])==0 for r in rs),stem
        for r in rs:
            r["variant"]=v
        path=out/(mode+".csv")
        with path.open("a",newline="") as f:
            writer=csv.DictWriter(f,list(rs[0]))
            if f.tell()==0:
                writer.writeheader()
            writer.writerows(rs)
        print(f"LAB relocation {stem} {rs[2]['grants']} in {time.monotonic()-start:.1f}s",flush=True)
    summarize(out,args.quick)


if __name__=="__main__":
    main()
