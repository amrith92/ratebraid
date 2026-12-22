"""List >1 ms calls and overlapping compiler messages without counting messages as durations."""
import csv
import hashlib
from pathlib import Path
import re
import sys

import numpy as np


def study(folder, table):
    with table.open() as f:
        for r in csv.DictReader(f):
            if r["window"] != "-1":
                continue
            name = "-".join(r[k] for k in ("mode","layout","seed"))
            raw = (folder / (name + ".bin")).read_bytes()
            assert hashlib.sha256(raw).hexdigest() == r["sha256"]
            rows = np.frombuffer(raw, dtype=">i8,>i8,>i8,>i8,>i8,>i8,u1")
            events = []
            for line in (folder / (name + ".log")).read_text().splitlines():
                m = re.match(r"\[(\d+)ns\]\[jit,compilation\s*\](.*)",line)
                if m:
                    events.append((int(m[1]),m[2].split()))
            for i in np.flatnonzero(rows["f2"]-rows["f1"] > 1000000):
                due,entry,end,cpu,acq,hold,ok = rows[i]
                hits = [msg for t,msg in events if entry <= t <= end]
                methods = sorted({item for msg in hits for item in msg if "::" in item})
                yield dict(order=r["order"],mode=r["mode"],layout=r["layout"],seed=r["seed"],
                           worker=i//96000,offsetNs=entry-rows[0][0],serviceNs=end-entry,
                           cpuNs=cpu,acquireNs=acq,holdNs=hold,grant=ok,jit=len(hits),
                           blockingJit=sum("b" in msg for msg in hits),methods=" ".join(methods))


if __name__ == "__main__":
    rows = list(study(Path(sys.argv[1]),Path(sys.argv[2])))
    writer = csv.DictWriter(sys.stdout, fieldnames=["order","mode","layout","seed","worker","offsetNs",
                            "serviceNs","cpuNs","acquireNs","holdNs","grant","jit","blockingJit","methods"],
                            lineterminator="\n")
    writer.writeheader()
    writer.writerows(rows)
