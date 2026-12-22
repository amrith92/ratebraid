"""Offline. Link the scheduled tail to previous work and long gaps in both workers."""
import csv
import hashlib
from pathlib import Path
import sys

import numpy as np


def study(folder, table):
    dtype = np.dtype([(k, ">i8") for k in ["due","entry","end","cpu","acquire","hold"]] + [("ok","u1")])
    with table.open() as f:
        for row in csv.DictReader(f):
            if row["window"] != "-1":
                continue
            name = "-".join(row[k] for k in ("mode","layout","seed"))
            data = (folder / (name + ".bin")).read_bytes()
            assert hashlib.sha256(data).hexdigest() == row["sha256"]
            a = np.frombuffer(data, dtype)
            due, entry, end = (a[k].astype(np.int64) for k in ("due","entry","end"))
            assert len(a) == 192000 and a["ok"].sum() == int(row["grants"])
            assert np.all(np.diff(due.reshape(2,-1),axis=1) == 20000)
            assert np.all(entry.reshape(2,-1)[:,1:] >= end.reshape(2,-1)[:,:-1])
            total = end-due
            service = end-entry
            worst = np.argsort(total, kind="stable")[-192:]
            slow = np.argsort(service, kind="stable")[-192:]
            assert sum(100*(entry[worst]-due[worst]) >= 95*total[worst]) == int(row["pre95"])
            # Backlog observable only after the first measured request per worker.
            backlog = np.maximum(np.roll(end,1)-due,0)
            backlog[[0,len(a)//2]] = 0
            gaps = np.diff(np.sort(np.concatenate((entry,end))))
            out = {k:row[k] for k in ("order","mode","layout","seed","trace")}
            out.update(backlog95=int(np.sum(100*backlog[worst] >= 95*total[worst])),
                       gaps1ms=int(np.sum(gaps >= 1000000)),gaps30ms=int(np.sum(gaps >= 30000000)),
                       maxGapNs=gaps.max(),serviceOver1ms=int(np.sum(service >= 1000000)),
                       maxServiceNs=service.max(),maxTotalNs=total.max())
            if row["trace"] == "1":
                off = 2*a["cpu"][slow] < service[slow]
                acquire = 2*a["acquire"][slow] >= service[slow]
                hold = 2*a["hold"][slow] >= service[slow]
                out.update(lowCPU=off.sum(),lowCPUAcquire=(off & acquire).sum(),lowCPUHold=(off & hold).sum())
            else:
                out.update(lowCPU="", lowCPUAcquire="", lowCPUHold="")
            yield out


if __name__ == "__main__":
    rows = list(study(Path(sys.argv[1]),Path(sys.argv[2])))
    writer = csv.DictWriter(sys.stdout, fieldnames=list(rows[0]),lineterminator="\n")
    writer.writeheader()
    writer.writerows(rows)
