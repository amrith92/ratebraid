"""From Admission Bench, PYTHONPATH=. python3 PATH/check.py EVIDENCE_DIRECTORY."""
from pathlib import Path
from statistics import median
import shutil
import sys
import tempfile
from check_comparison import combine, compare, read, require


def timing(rows, key):
    cols = ("opsPerSec", "p50Ns", "p99Ns", "p999Ns", "granted")
    print(*key, len(rows), *(median(float(r[c]) for r in rows) for c in cols))


def verify(src):
    paired = []
    for rev in ("before", "after"):
        root = src / rev
        print(rev)
        with tempfile.TemporaryDirectory() as temp:
            p = Path(temp)
            shutil.copyfile(root / "histories.csv", p / "histories.csv")
            combine([root / f"{v}.csv" for v in ("direct", "shared")], p / "matrix.csv")
            combine([root / f"paced-{i}.csv" for i in range(1, 6)], p / "paced.csv", True)
            contention, focused = [], []
            for i in (1, 2):
                f = root / f"contention-{i}.csv"
                shutil.copyfile(f, p / "contention.csv")
                compare(p, ["direct", "shared"])
                contention.extend(read(f))
                burst = read(root / f"focus-{i}.csv")
                require([int(r["round"]) for r in burst] == list(range(1, 13)), i)
                require(all(r["adapter"] == "ratebraid-shared" and r["workers"] == "8"
                            and r["shape"] == "hot-tenant" and r["offered"] == "100000"
                            and 0 < int(r["granted"]) <= 100000 for r in burst), i)
                focused.extend(burst)
            print("Pooled medians, calls/s, p50, p99, p99.9 in ns, grants")
            for k in sorted({(r["adapter"], r["shape"], r["workers"]) for r in contention}):
                timing([r for r in contention if (r["adapter"], r["shape"], r["workers"]) == k], k)
            timing(focused, ["focused"])
            matrix = read(p / "matrix.csv")
            twitter = [r for r in matrix if r["adapter"] == "ratebraid-shared" and r["trace"].startswith("cluster")]
            require(len(twitter) == 40 and all(r["missed"] == r["extra"] == "0" for r in twitter), rev)
            fixed = read(root / "paired.csv")
            require(sorted((r["trace"], r["profile"], r["round"]) for r in fixed) ==
                    sorted((r["trace"], r["profile"], r["round"]) for r in matrix
                           if r["adapter"] == "ratebraid-shared" and r["round"] in ("1","2")), rev)
            require(all(r["unsafe"] == "0" and r["adapter"] == "ratebraid-shared" for r in fixed), rev)
            paired.append(fixed)
    require(paired[0] == paired[1], "different fixed-salt decisions or scores")
    print("Matched 26 fixed-salt rows including decision digests")


if __name__ == "__main__":
    verify(Path(sys.argv[1]))
