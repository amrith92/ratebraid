"""Recheck the two evidence sets with Python 3.10+ using the committed fork summaries."""
from pathlib import Path
import csv
from statistics import median


def read(path):
    with path.open() as f:
        return list(csv.DictReader(f))


def values(rows, key):
    return [int(r[key]) for r in rows]


def spread(seq):
    return tuple(round(f(seq), 4) for f in (min, median, max))


def recovery(folder):
    timing, graph = read(folder/"time.csv"), read(folder/"graph.csv")
    assert len(timing) == 135 and len(graph) == 27
    assert all(int(r["unsafe"]) == 0 for r in timing + graph)
    print("Oracle offers",sum(values(timing+graph, "offers")))
    for engine in sorted({r["engine"] for r in graph}):
        sizes = {int(r["reachableBytes"]) for r in graph if r["engine"] == engine}
        assert len(sizes) == 1
        if engine in {"staged","renewal"}:
            assert 0 < max(sizes) <= 4637584
        print(engine,"bytes",sizes)
        for shape in ("frontier","frontier-heavy","sustained"):
            rows = [r for r in timing if (r["phase"],r["shape"],r["engine"]) == ("2",shape,engine)]
            assert len({r["seed"] for r in rows}) == len(rows) == 5
            print(shape,spread([100*int(r["oracleHits"])/int(r["oracle"]) for r in rows]),
                  "p99 and p99.9 in ns", median(values(rows,"p99ns")),median(values(rows,"p999ns")))
    data = read(folder/"boundary.csv")
    for engine in sorted({r["layout"] for r in data}):
        for n in ("120000","150000"):
            rows = [r for r in data if (r["layout"],r["offers"]) == (engine,n)]
            assert len(rows) == len({r["seed"] for r in rows}) == 5
            assert all(int(r["early"]) == int(r["duplicates"]) == 0 for r in rows)
            if engine in {"compact","renewal"}:
                assert max(values(rows,"bytes")) <= min(int(r["bytes"]) for r in data if r["layout"] == "blocks")
                assert all(int(r["due"]) > 0.95 * int(n) for r in rows)
            print(engine,n,"previous grants",spread([100*int(r["due"])/int(r["initial"]) for r in rows]),
                  "all offers", spread([100*int(r["due"])/int(n) for r in rows]),"bytes",set(values(rows,"bytes")))
    if (folder/"renew.csv").exists():
        data = read(folder/"renew.csv")
        assert len(data) == 220
        for layout in ("compact","renewal"):
            for n in ("120000","150000"):
                rows = [r for r in data if r["offers"] == n and r["layout"] == layout]
                assert len(rows) == 55
                assert all(int(r["early"]) == int(r["duplicate"]) == 0 for r in rows)
                for seed in range(5):
                    seq = sorted((r for r in rows if int(r["seed"]) == seed), key=lambda r:int(r["period"]))
                    assert values(seq,"period") == list(range(11))
                    assert values(seq,"previous")[1:] == values(seq,"grants")[:-1]
                refills = [r for r in rows if r["period"] != "0"]
                renew = [100*int(r["renewed"])/int(r["previous"]) for r in refills]
                offers = [100*int(r["grants"])/int(n) for r in refills]
                print("ten refills",layout,n,spread(renew),spread(offers),"below 95%",sum(v<=95 for v in renew))
                if layout == "renewal":
                    assert min(renew+offers)>95


def latency(path):
    data = read(path)
    forks = [r for r in data if r["window"] == "-1"]
    assert len(data) == 7*len(forks)
    for f in forks:
        rows = [r for r in data if r["order"] == f["order"] and r["window"] != "-1"]
        assert sorted(values(rows,"window")) == list(range(6))
        assert all(r["sha256"] == f["sha256"] for r in rows)
        assert int(f["offers"]) == 192000
        for k in ("grants","offers","all_by_100us","all_by_1000us","peer_root_wait100us","all_root_hold1ms"):
            assert sum(values(rows,k)) == int(f[k])
        assert 0 <= int(f["all_by_100us"]) <= int(f["all_by_1000us"]) <= int(f["grants"])
        if f["mode"] == "quota":
            assert int(f["quota"]) == 120000 and int(f["period"]) == 100000
        if f["trace"] == "1":
            assert int(f["hold_500_ns"]) > 0
    for mode,t,engine in sorted({(r["mode"],r["trace"],r["layout"]) for r in forks}):
        a = [r for r in forks if (r["mode"],r["trace"],r["layout"]) == (mode,t,engine)]
        assert len(a) == len({r["seed"] for r in a}) == (5 if t == "0" or mode == "stall" else 1)
        keys = ["service_990_ns","service_999_ns","total_990_ns","total_999_ns","grants","all_by_100us","all_by_1000us"]
        if t == "1":
            keys.extend(["peer_root_wait100us","all_root_hold1ms","hold_990_ns","peer_total_p999_ns","peer_by_100us"])
        if mode == "quota":
            keys.append("nr_throttled")
        print(mode,engine,"trace" if t == "1" else "plain", {k:median(values(a,k)) for k in keys})


if __name__ == "__main__":
    root = Path(__file__).resolve().parents[1]/"analysis"/"staged-admission"
    print("Queue checks", sum(values(read(root/"audit.csv"),"checks")))
    for study in ["first","repeat"]:
        directory = root/study
        print(study)
        recovery(directory)
        for mode in (["normal","quota","rival"] if study == "first" else ["normal","quota"]):
            latency(directory/(mode+"-windows.csv"))
