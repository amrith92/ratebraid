#!/usr/bin/env python3
"""Equal-envelope lifecycle experiment. Fresh warmed forks; separate footprint runs.

No cloud actions here. Run on an exclusive machine (or --quick for smoke);
every raw row, command, GC log, and JVM process RSS is retained.
"""
import argparse
import csv
import json
import pathlib
import random
import statistics
import shutil
import subprocess
import time

MAIN = "io.ratebraid.benchmarks.DynamicCardinality"
CONCURRENT = "io.ratebraid.benchmarks.DynamicCardinalityConcurrent"
MODULES = ["java.lang", "java.lang.invoke", "java.lang.ref", "java.util",
           "java.util.concurrent", "java.util.concurrent.atomic", "java.util.concurrent.locks",
           "java.math", "java.time", "java.io", "java.security"]
# (name, sketch width or exact table slots, exact/hot slots)
CONFIGS = [
    ("exact-fixed", 131072, 4096), ("exact-fixed", 524288, 4096),
    ("exact-fifo-fixed", 131072, 4096), ("exact-fifo", 0, 4096),
    ("exact-shrink", 0, 4096), ("bucket4j", 0, 4096),
    ("ratebraid", 16384, 4096), ("ratebraid", 65536, 4096),
    ("hybrid", 8192, 57344), ("hybrid", 8192, 360448),
]
SCALED = [CONFIGS[0], CONFIGS[1], CONFIGS[3], CONFIGS[7], CONFIGS[8], CONFIGS[9]]
WAVES = [CONFIGS[0], CONFIGS[1], CONFIGS[3], CONFIGS[7], CONFIGS[8], CONFIGS[9]]

def rows(path):
    return list(csv.DictReader(path.open()))

def median(values):
    return statistics.median(values)

def summarize(out,quick):
    t = rows(out / "timing.csv")
    f = rows(out / "footprint.csv")
    c = rows(out / "concurrent.csv")
    def key(r): return (r["engine"], int(r["width"]), int(r["hot"]))
    def ratio(rs, n, d): return median([100*int(r[n])/int(r[d]) for r in rs])
    report = ["# Lifecycle hybrid smoke (NOT dedicated)" if quick else "# Lifecycle hybrid dedicated-run report", "",
              "Virtual-time replay and coordinated waves; not open-loop HTTP latency.",
              "RSS includes oracle, JVM and harness. Graph snapshots isolate the reachable gate graph.",
              "Timings include all attempts; each row is a median across fresh warmed forks.",
              "", "| Mode | Forks | Offers | Unsafe |", "|---|---:|---:|---:|"]
    for name, rs in [("Timing",t),("Footprint",f),("Concurrent",c)]:
        report.append(f"| {name} | {len(rs)//9} | {sum(int(r['offers']) for r in rs):,} | {sum(int(r['unsafe']) for r in rs)} |")
    for scale,horizon in sorted({(int(r["scale"]),int(r["recoverySec"])) for r in t}):
        report.extend(["", f"## Scale {scale}, recovery {horizon}s",
            "| Engine (width, exact/hot) | Pressure 1 grants / ideal | Late cohort / ideal | Drain late / ideal | Pressure 1 p99 / p99.9 us | Drain late p99.9 us | Pressure graph MiB |",
            "|---|---:|---:|---:|---:|---:|---:|"])
        for cfg in sorted({key(r) for r in t if int(r["scale"])==scale and int(r["recoverySec"])==horizon}):
            rs=[r for r in t if key(r)==cfg and int(r["scale"])==scale and int(r["recoverySec"])==horizon]
            p=[r for r in rs if r["phase"]=="pressure-1"]; d=[r for r in rs if r["phase"]=="drain-late"]
            fs=[r for r in f if key(r)==cfg and int(r["scale"])==scale and int(r["recoverySec"])==horizon and r["phase"]=="pressure-1"]
            mem=f"{median([int(r['reachableBytes']) for r in fs])/2**20:.3f}" if fs else "—"
            pm=lambda q,col:median([int(r[col]) for r in q])/1e3
            report.append(f"| {cfg[0]} ({cfg[1]}, {cfg[2]}) | {ratio(p,'grants','idealGrants'):.2f}% | "
                f"{ratio(p,'lateGoodGrants','idealLateGood'):.2f}% | {ratio(d,'grants','idealGrants'):.2f}% | "
                f"{pm(p,'p99ns'):.2f} / {pm(p,'p999ns'):.2f} | {pm(d,'p999ns'):.2f} | {mem} |")
    report.extend(["","## Four-worker waves","",
        "| Engine (width, exact/hot) | Pressure 1 grants | Pressure 1 p99 / p99.9 us | Wave attempts/s | Drain late grants | Drain late p99.9 us |",
        "|---|---:|---:|---:|---:|---:|"])
    for cfg in sorted({key(r) for r in c}):
        p=[r for r in c if key(r)==cfg and r["phase"]=="pressure-1"]
        d=[r for r in c if key(r)==cfg and r["phase"]=="drain-late"]
        m=lambda q,col:median([float(r[col]) for r in q])
        report.append(f"| {cfg[0]} ({cfg[1]}, {cfg[2]}) | {m(p,'grants'):,.0f} | "
                      f"{m(p,'p99ns')/1e3:.2f} / {m(p,'p999ns')/1e3:.2f} | "
                      f"{m(p,'waveOpsPerSecond'):,.0f} | {m(d,'grants'):,.0f} | {m(d,'p999ns')/1e3:.2f} |")
    report.append("\nRaw CSVs include every fork and phase. Dedicated machine identity, CPU affinity, GC and process RSS are in the archive.")
    (out/"report.md").write_text("\n".join(report)+"\n")

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("classpath")
    parser.add_argument("agent")
    parser.add_argument("output")
    parser.add_argument("--cpus",help="comma-separated distinct physical cores on one socket")
    parser.add_argument("--quick",action="store_true")
    args=parser.parse_args()
    out=pathlib.Path(args.output).resolve()
    out.mkdir(parents=True,exist_ok=False)
    (out/"raw").mkdir()
    order=[]
    seeds=[82] if args.quick else [82,83,84,85,86]
    for seed in seeds:
        configs=list(CONFIGS)
        random.Random(7241+seed).shuffle(configs)
        for h in ([64] if args.quick else [4,64]):
            batch=list(configs); random.Random(8619+seed+h).shuffle(batch)
            order.extend(("timing",scale,h,seed,cfg) for scale in [1] for cfg in batch)
    if not args.quick:
        for seed in seeds[:3]:
            batch=list(SCALED);random.Random(9929+seed).shuffle(batch)
            order.extend(("timing",4,64,seed,cfg) for cfg in batch)
    for h in ([64] if args.quick else [4,64]):
        order.extend(("footprint",1,h,82,cfg) for cfg in CONFIGS)
    if not args.quick:
        order.extend(("footprint",4,64,82,cfg) for cfg in SCALED)
    for seed in seeds:
        batch=list(WAVES);random.Random(4101+seed).shuffle(batch)
        order.extend(("concurrent",1,64,seed,cfg) for cfg in batch)
    (out/"order.json").write_text(json.dumps(order,indent=2))
    for number,(mode,scale,h,seed,cfg) in enumerate(order):
        engine,width,hot=cfg
        stem=f"{number:03d}-{mode}-{scale}-{h}-{engine}-{width}-{hot}-{seed}"
        raw=out/"raw"
        cmd=["java","-Xms256m","-Xmx4g","-XX:+UseSerialGC",
             "-Xlog:gc*,safepoint:file="+str(raw/(stem+".gc.log"))+":time,uptimemillis,level,tags"]
        if mode=="footprint":
            cmd += ["-javaagent:"+str(pathlib.Path(args.agent).resolve())]+[f"--add-opens=java.base/{m}=ALL-UNNAMED" for m in MODULES]
        cmd += ["-cp",args.classpath]
        if mode=="concurrent":
            cmd += [CONCURRENT,engine,str(width),"4",str(seed),str(hot),"warm"]
        else:
            cmd += [MAIN,mode,engine,str(width),str(hot),str(seed),str(h),str(scale)]
            if mode=="timing":cmd += ["warm"]
        if args.cpus:cmd=["taskset","-c",args.cpus]+cmd
        timer=shutil.which("time")
        if timer:
            cmd=[timer,"-v","-o",str(raw/(stem+".rss.txt"))]+cmd
        elif not args.quick:
            raise RuntimeError("GNU time is required for the full run")
        else:
            (raw/(stem+".rss.txt")).write_text("GNU time unavailable in smoke environment\n")
        (raw/(stem+".cmd.json")).write_text(json.dumps(cmd))
        begin=time.monotonic()
        run=subprocess.run(cmd,capture_output=True,text=True,timeout=300)
        (raw/(stem+".stdout")).write_text(run.stdout)
        (raw/(stem+".stderr")).write_text(run.stderr)
        if run.returncode:raise RuntimeError(stem+" failed")
        rs=list(csv.DictReader(run.stdout.splitlines()))
        assert len(rs)==9 and all(int(r["unsafe"])==0 for r in rs),stem
        if mode!="concurrent" and engine in {"exact-fifo","exact-shrink","bucket4j"}:
            assert all(r["grants"]==r["idealGrants"] and r["goodGrants"]==r["idealGood"] and r["legalDenials"]=="0" for r in rs),stem
        dest=out/(mode+".csv")
        with dest.open("a",newline="") as handle:
            w=csv.DictWriter(handle,list(rs[0]))
            if handle.tell()==0:w.writeheader()
            w.writerows(rs)
        print(f"LAB hybrid {stem} {rs[2]['grants']} in {time.monotonic()-begin:.1f}s",flush=True)
    summarize(out,args.quick)

if __name__=="__main__":main()
