"""Check raw paired Admission Bench rows before comparing latency."""
import csv
import sys
from pathlib import Path
from statistics import median

CASES = ["churn", "returning", "returning-sized", "flash", "hot-route", "stock", "million"]
CASES += ["cluster"+n+s for n in ("006", "001", "002", "003") for s in ("", "-tight")]
TIMINGS = ("p50Ns", "p99Ns", "p999Ns", "grantP99Ns")
ROUNDS = range(1, 6)


def require(ok, label):
    if not ok:
        raise ValueError(label)


def load(path):
    result = {}
    if path.is_dir():
        inputs = [(arm, path / f"{arm}-{n}.csv") for n in ROUNDS for arm in ("baseline", "tuned")]
    else:
        inputs = [(None, path)]
    for arm, file in inputs:
        with file.open(newline="") as f:
            for r in csv.DictReader(f):
                a = arm or r.pop("arm")
                key = a, r["case"], int(r["round"])
                require(key not in result, key)
                result[key] = r
    require(set(result) == {(a,c,n) for a in ("baseline","tuned") for c in CASES for n in ROUNDS}, "matrix")
    return result


def audit(rows):
    ignored = {"position", *TIMINGS}
    for c in CASES:
        for n in ROUNDS:
            a, b = (rows[e, c, n] for e in ("baseline","tuned"))
            require({a["position"],b["position"]} == {"1","2"}, (c,n,"order"))
            require(a.keys() == b.keys() and a["engine"]=="combined", (c,n,"columns"))
            require(all(a[k] == b[k] for k in a if k not in ignored), (c,n,"paired difference"))
            require(len(a["decisionSHA256"])==64 and a["unsafe"]=="0", (c,n,"safety"))
            require(int(a["bytes"])>0 and int(a["matching"])+int(a["extra"])==int(a["granted"])
                    and int(a["matching"])+int(a["missed"])==int(a["reference"]), (c,n,"counts"))
            expected=2_000_000 if c=="million" else 1_000_000 if c.startswith("cluster") else 100_000
            require(int(a["offers"])==expected, (c,n,"offers"))
            if c.startswith("cluster"):
                require(a["missed"]==a["extra"]=="0", (c,n,"Twitter mismatch"))
            if c in ("million","returning","returning-sized"):
                require(int(a["firstMissed"])+int(a["returnMissed"])==int(a["missed"]) and
                        int(a["repeatRefusals"])<=min(int(a["firstMissed"]),int(a["returnMissed"])),(c,n,"waves"))


def main():
    rows=load(Path(sys.argv[1]))
    audit(rows)
    if len(sys.argv)>2:
        with Path(sys.argv[2]).open("x",newline="") as out:
            writer=csv.writer(out,lineterminator="\n")
            writer.writerow(["arm",*next(iter(rows.values())).keys()])
            for key,row in rows.items():
                writer.writerow([key[0],*row.values()])
    writer=csv.writer(sys.stdout,lineterminator="\n")
    writer.writerow(["case","arm","missed","repeats","recoveryPct","bytes",*TIMINGS,"pairedP99Wins"])
    for c in CASES:
        for e, other in (("baseline","tuned"),("tuned","baseline")):
            g=[rows[e,c,n] for n in ROUNDS]
            def med(k):
                return median(int(r[k]) for r in g)
            recovery=[100*(1-int(r["repeatRefusals"])/int(r["firstMissed"])) for r in g if int(r["firstMissed"] or 0)]
            wins=sum(int(rows[e,c,n]["p99Ns"])<int(rows[other,c,n]["p99Ns"]) for n in ROUNDS)
            writer.writerow([c,e,med("missed"),med("repeatRefusals"),
                             round(median(recovery),3) if recovery else "",med("bytes"),*(med(k) for k in TIMINGS),wins])


if __name__ == "__main__":
    main()
