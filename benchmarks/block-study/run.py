"""Run from a checkout with a JMH jar and JDK 21. Only quota trials need sudo."""
import argparse
import csv
import getpass
import hashlib
import os
from pathlib import Path
import random
import re
import shutil
import struct
import subprocess
import sys

HERE = Path(__file__).resolve().parent
SOURCE = HERE.parents[1] / "core/src/main/java/io/ratebraid/core/RatebraidLimiter.java"
N = 16000
W = 6
ROW = struct.Struct(">6qB")


def intervals(log):
    events = []
    for line in log.read_text().splitlines():
        m = re.match(r"\[(\d+)ns\]\[([^\]]+)\]", line)
        if not m:
            continue
        t, tag = int(m[1]), m[2].strip()
        if tag == "jit,compilation":
            events.append((t, t, "jit"))
        elif tag == "safepoint" and "Total:" in line:
            events.append((t - int(re.search(r"Total: (\d+) ns", line)[1]), t, "safepoint"))
        elif tag == "gc" and "Pause" in line:
            events.append((t - round(float(re.search(r"([.\d]+)ms$", line)[1])*1e6), t, "gc"))
    return events


def analyze(binary, log, trace):
    data = binary.read_bytes()
    assert len(data) == N * W * 2 * ROW.size
    records = list(ROW.iter_unpack(data))
    events = intervals(log)
    assert events and any(t < records[0][0] for _, t, _ in events)
    assert all(d <= b <= e and (not trace or (0 < c and 0 <= a and 0 < h and a+h <= e-b))
               for d, b, e, c, a, h, g in records)
    for win in [*range(W), -1]:
        rows = records if win < 0 else [r for k in [win, win+W] for r in records[k*N:(k+1)*N]]
        due, begin, end, cpu, acquire, hold, grants = zip(*rows)
        start, stop = min(due), max(due) + 10000
        assert stop - start == len(rows) * 10000
        service = [e-b for e,b in zip(end,begin)]
        pre = [b-d for b,d in zip(begin,due)]
        total = [e-d for e,d in zip(end,due)]
        out = dict(window=win, offers=len(rows), grants=sum(grants),
                   debt=sum(d < stop <= e for d,b,e,_,_,_,_ in records))
        series = dict(service=service, pre=pre, total=total)
        if trace:
            series.update(cpu=cpu, acquire=acquire, hold=hold)
        else:
            series.update(cpu=[], acquire=[], hold=[])
        for name, values in series.items():
            s = sorted(values)
            for q in [500, 990, 999]:
                out[f"{name}_{q}_ns"] = s[len(s)*q//1000-1] if s else ""
        k = len(rows)//1000
        tail = sorted(range(len(rows)),key=service.__getitem__)[-k:]
        slow = sorted(range(len(rows)),key=total.__getitem__)[-k:]
        out["tail_n"] = k
        out["pre95"] = sum(100*pre[i] >= 95*total[i] for i in slow)
        for name, values in [("acquire",acquire), ("hold",hold), ("cpu",cpu)]:
            out[name+"_majority"] = sum(2*values[i] >= service[i] for i in tail) if trace else ""
        for name in ("gc","safepoint","jit"):
            left, right = min(begin), max(end)
            spans = [(a,b) for a,b,t in events if name == t and a <= right and b >= left]
            out[name+"_events"] = len(spans)
            out[name+"_tail"] = sum(any(a<=end[i] and b>=begin[i] for a,b in spans) for i in tail)
        yield out


def scheduled(binary):
    records = list(ROW.iter_unpack(binary.read_bytes()))
    out = {}
    for win in [*range(W), -1]:
        rows = records if win < 0 else [r for k in [win,win+W] for r in records[k*N:(k+1)*N]]
        peer = rows[len(rows)//2:]
        data = {}
        for label, sample in (("all",rows), ("peer",peer)):
            data[label+"_grants"] = sum(r[6] for r in sample)
            for us in [100,1000]:
                data[f"{label}_by_{us}us"] = sum(r[6] for r in sample if r[2]-r[0] <= us*1000)
            data[label+"_over1ms"] = sum(r[2]-r[1]>1000000 for r in sample)
            data[label+"_root_wait100us"] = sum(r[4] > 100000 for r in sample)
            data[label+"_root_hold1ms"] = sum(r[5] > 1000000 for r in sample)
            data[label+"_root_hold_sum_ns"] = sum(r[5] for r in sample)
            data[label+"_service_p999_ns"] = sorted(r[2]-r[1] for r in sample)[len(sample)*999//1000-1]
            data[label+"_total_p999_ns"] = sorted(r[2]-r[0] for r in sample)[len(sample)*999//1000-1]
        out[win] = data
    return out


def run(*args, **kw):
    subprocess.run([str(a) for a in args], check=True, timeout=120, **kw)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("jar", type=Path)
    p.add_argument("output", type=Path)
    p.add_argument("--modes", default="normal,rival,quota")
    p.add_argument("--seeds", default="601,602,603,604,605")
    p.add_argument("--jit-study", action="store_true", help="2x2 compiler and training control, no injected pressure")
    p.add_argument("--staged", action="store_true", help="root and worker scheduling controls")
    p.add_argument("--renewal", action="store_true", help="treatments for repeated boundary recovery")
    args = p.parse_args()
    if args.renewal:
        args.staged = True
    root = args.output.resolve()
    root.mkdir(parents=True, exist_ok=True)
    raw = root/"raw"
    raw.mkdir(exist_ok=True)
    plain, instrument = root/"plain", root/"instrument"
    plain.mkdir(exist_ok=True)
    instrument.mkdir(exist_ok=True)
    run("javac", "-cp", args.jar, "-d", plain, HERE/"Paced.java", HERE/"GuardProbe.java")
    cp = f"{plain}:{args.jar.resolve()}"
    probe = "root_probe.py" if args.staged else "trace.py"
    run(sys.executable, HERE/probe, SOURCE, instrument/SOURCE.name)
    run("javac", "-cp", cp, "-d", instrument, instrument/SOURCE.name)
    affinity = sorted(os.sched_getaffinity(0))[:2]
    assert len(affinity) == 2
    cpus = ",".join(map(str,affinity))
    modes = args.modes.split(",")
    rng = random.Random(4401)
    trials = []
    for idx, seed in enumerate(args.seeds.split(",")):
        rng.shuffle(modes)
        for mode in modes:
            group = [(mode,layout,seed,0) for layout in ["clock","grouped","blocks"]]
            rng.shuffle(group)
            trials.extend(group)
    for mode in modes:
        group = [(mode,layout,"606",1) for layout in ["grouped","blocks"]]
        rng.shuffle(group)
        trials.extend(group)
    if args.jit_study:
        trials = []
        for seed in args.seeds.split(","):
            group = [(mode,layout,seed,0)
                     for mode in ("batch-short","default-short","batch-full","default-full")
                     for layout in ("grouped","blocks")]
            rng.shuffle(group)
            trials.extend(group)
    if args.staged:
        trials = []
        for seed in args.seeds.split(","):
            rng.shuffle(modes)
            for mode in modes:
                layouts = ["compact","staged"] if mode == "stall" else ["grouped","blocks","compact","staged"]
                if mode == "quota":
                    layouts += ["park","nospin","aware"]
                if args.renewal:
                    layouts = ["renewalBase","renewal"]
                    if mode != "stall":
                        layouts += ["blocks","staged"]
                    if mode == "quota":
                        layouts.append("renewalAware")
                rng.shuffle(layouts)
                trials.extend((mode,k,seed,int(mode == "stall")) for k in layouts)
        for mode in modes:
            if mode != "stall":
                controls = ["compact","staged"] + (["aware"] if mode == "quota" else [])
                if args.renewal:
                    controls = ["renewalBase","renewal"] + (["renewalAware"] if mode == "quota" else [])
                for layout in controls:
                    trials.append((mode,layout,"706",1))
    with (root/"windows.csv").open("w") as f:
        for j,(mode,layout,seed,trace) in enumerate(trials):
            name = f"{mode}-{layout}-{seed}"
            print(j, name, flush=True)
            log, binary = raw/(name+".log"), raw/(name+".bin")
            java = [shutil.which("taskset"),"-c",cpus,shutil.which("java"),"-Xms512m","-Xmx512m",
                    "-XX:+UseSerialGC","-Xbatch","-XX:ActiveProcessorCount=2",
                    f"-Xlog:gc,safepoint,jit+compilation=debug:file={log}:timenanos,tags",
                    f"-Dtrace={str(bool(trace)).lower()}","-cp",f"{instrument}:{cp}" if trace else cp,
                    "io.ratebraid.benchmarks.Paced",layout,seed,mode,binary]
            if args.staged:
                java.remove("-Xbatch")
                java.insert(4,"-Dfull=true")
                if mode == "stall":
                    java.insert(4,"-Dstall=true")
                if layout == "renewalAware":
                    java.insert(4,"-Daware=true")
                if layout in ("park","aware"):
                    java.insert(4,f"-D{layout}=true")
            if mode.startswith("default-"):
                java.remove("-Xbatch")
            if mode.endswith("-full"):
                java.insert(4, "-Dfull=true")
            info = dict(order=j,mode=mode,layout=layout,seed=seed,trace=trace,cpus=cpus,
                        quota="",period="",nr_throttled="",throttled_usec="")
            if mode == "quota":
                stat = raw/(name+".stat")
                run("sudo","-n","systemd-run","--quiet","--wait","--collect","--pipe",
                    "--uid="+getpass.getuser(),"--working-directory="+str(Path.cwd()),
                    "-p","CPUQuota=120%","-p","CPUQuotaPeriodSec=100ms",
                    "/bin/bash","-ec",'''d=/sys/fs/cgroup$(cut -d: -f3 /proc/self/cgroup)
cat "$d/cpu.max" > "$1"
stat=$1
shift
"$@"
cat "$d/cpu.stat" >> "$stat"''',"trial",stat,*java)
                lines = stat.read_text().splitlines()
                info["quota"],info["period"] = map(int,lines[0].split())
                stats = dict(line.split() for line in lines[1:])
                for field in ("nr_throttled","throttled_usec"):
                    info[field] = int(stats[field])
                assert info["quota"] == 120000 and info["period"] == 100000
                if layout not in ("aware","park","renewalAware"):
                    assert info["nr_throttled"] > 0
            else:
                run(*java)
            info["sha256"] = hashlib.sha256(binary.read_bytes()).hexdigest()
            if args.staged:
                extra = scheduled(binary)
            for sample in analyze(binary,log,trace):
                row = dict(**info,**sample)
                if args.staged:
                    row.update(extra[sample["window"]])
                if j == 0 and sample["window"] == 0:
                    writer = csv.DictWriter(f,fieldnames=list(row))
                    writer.writeheader()
                writer.writerow(row)
            f.flush()


if __name__ == "__main__":
    main()
