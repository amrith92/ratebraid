"""Verify published tables directly from the committed CSV observations."""
import csv
from pathlib import Path
from statistics import median

HERE = Path(__file__).resolve().parent


def read(name):
    with (HERE / (name + ".csv")).open() as f:
        return list(csv.DictReader(f))


def report():
    timed = read("time")
    graph = read("graph")
    assert len(timed) == 90 and len(graph) == 18
    assert all(int(r["unsafe"]) == 0 for r in timed + graph)
    print("replay offers", sum(int(r["offers"]) for r in timed + graph))
    for engine in ("grouped", "blocks"):
        sizes = {int(r["reachableBytes"]) for r in graph if r["engine"] == engine}
        assert len(sizes) == 1 and 0 < max(sizes) <= 4637896
        print(engine, sizes)
        for shape in ("frontier", "frontier-heavy", "sustained"):
            rows = [r for r in timed if (r["phase"], r["engine"], r["shape"]) == ("2", engine, shape)]
            assert sorted(int(r["seed"]) for r in rows) == list(range(501,506))
            recovery = [100*int(r["oracleHits"])/int(r["oracle"]) for r in rows]
            print(shape, "recovery % (min, median, max)", *(round(f(recovery), 4) for f in (min,median,max)),
                  "p99, p99.9, maintenance (ns)", *(median(int(r[k]) for r in rows)
                                                     for k in ("p99ns","p999ns","maintenanceNs")))
    replica = read("replica-time") + read("replica-graph")
    assert len(replica) == 108 and sum(int(r["offers"]) for r in replica) == 14040000
    assert all(int(r["unsafe"]) == 0 for r in replica)
    assert all(int(r["reachableBytes"]) == (4637584 if r["engine"] == "blocks" else 4637896)
               for r in read("replica-graph"))
    edge = read("edge")
    assert all(int(r["earlyGrants"]) == int(r["duplicateGrants"]) == 0 for r in edge)
    print("early and duplicate probes", *(sum(int(r[k]) for r in edge) for k in ("initialGrants","boundaryGrants")))
    print("deadline comparisons", sum(int(r["checks"]) for r in read("audit")))
    windows = read("windows")
    assert len(windows) == 51*7
    forks = [r for r in windows if r["window"] == "-1"]
    for f in forks:
        rows = [r for r in windows if r["order"] == f["order"] and r["window"] != "-1"]
        assert sorted(int(r["window"]) for r in rows) == list(range(6))
        for k in ("grants","offers","tail_n"):
            assert sum(int(r[k]) for r in rows) == int(f[k])
        if f["mode"] == "quota":
            assert int(f["nr_throttled"]) > 0 and int(f["quota"]) == 120000 and int(f["period"]) == 100000
    for mode in ("normal","rival","quota"):
        print(mode)
        primary = [r for r in forks if r["mode"] == mode and r["trace"] == "0"]
        for layout in ("clock","grouped","blocks"):
            runs = sorted((r for r in primary if r["layout"] == layout),key=lambda r:r["seed"])
            assert [int(r["seed"]) for r in runs] == list(range(601,606))
            for k in ("service_990_ns","service_999_ns","pre_990_ns","total_990_ns","total_999_ns","grants","pre95","debt"):
                a = [int(r[k]) for r in runs]
                print(layout,k,median(a),a)
        for k in ("service_990_ns","service_999_ns","total_999_ns"):
            x = {(r["seed"],r["layout"]):int(r[k]) for r in primary}
            diffs = [x[str(i),"blocks"]-x[str(i),"grouped"] for i in range(601,606)]
            print(k, "paired changes", diffs, "median", median(diffs))
        for r in forks:
            if r["mode"] == mode and r["trace"] == "1":
                print("diagnostic",r["layout"],{k:r[k] for k in r if k.endswith(("_majority","_events","_tail","_999_ns"))})




def validate_paced(name, prefix, count):
    rows = read(name)
    gaps = read(prefix+"gaps")
    stalls = read(prefix+"stalls")
    forks = [r for r in rows if r["window"] == "-1"]
    assert len(rows) == count*7 and len(gaps) == len(forks) == count
    assert sum(int(r["serviceOver1ms"]) for r in gaps) == len(stalls)
    for i, f in enumerate(forks):
        assert all(f[k] == gaps[i][k] for k in ("mode","layout","seed","order"))
        w = [r for r in rows if r["order"] == f["order"] and r["window"] != "-1"]
        assert sorted(int(r["window"]) for r in w) == list(range(6))
        assert all(x["sha256"] == f["sha256"] for x in w)
        assert sum(int(r["grants"]) for r in w) == int(f["grants"])
        assert sum(int(r["offers"]) for r in w) == int(f["offers"]) == 192000
    if name == "windows":
        real = [dict(f, **g) for f,g in zip(forks,gaps) if f["layout"] != "clock" and f["trace"] == "0"]
        print("scheduled tail, pre95, backlog95",*(sum(int(x[k]) for x in real)
                                                 for k in ("tail_n","pre95","backlog95")))
        for mode in ("normal","rival","quota"):
            events = [r for r in stalls if r["mode"] == mode and r["layout"] != "clock" and r["seed"] != "606"]
            print(mode, len(events), "long calls,", sum(int(r["blockingJit"]) > 0 for r in events), "blocking overlaps")
        return
    for mode in ("batch-short","default-short","batch-full","default-full"):
        for engine in ("grouped","blocks"):
            a = sorted((dict(f,**g) for f,g in zip(forks,gaps) if f["mode"] == mode and f["layout"] == engine),
                       key=lambda x:x["seed"])
            assert [int(f["seed"]) for f in a] == list(range(601,606))
            print(mode,engine)
            for k in ("service_990_ns","service_999_ns","total_990_ns","total_999_ns","serviceOver1ms",
                      "jit_events","gc_events","safepoint_events"):
                values = [int(r[k]) for r in a]
                print(k, median(values),values)


if __name__ == "__main__":
    report()
    validate_paced("windows","",51)
    validate_paced("compiler","compiler-",40)
