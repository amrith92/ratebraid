"""Use CPU time-accounting records at their publicly reported resolution."""
import os, sys, subprocess, time, csv
from pathlib import Path
cpu=int(sys.argv[1])
out=Path(sys.argv[2])
out.mkdir()
proc=subprocess.Popen(sys.argv[3:])
hz=os.sysconf("SC_CLK_TCK")
os.sched_setaffinity(0,{4})
prev=-1
with (out/'host.csv').open('w') as f,open('/proc/stat') as stat:
    w=csv.writer(f,lineterminator='\n')
    w.writerow(['time','steal','hz'])
    previous=0
    while True:
        stat.seek(0)
        n=int(next(s for s in stat if s.startswith(f"cpu{cpu} ")).split()[8])
        now=time.monotonic_ns()
        if n!=prev or now-previous>=100_000_000:
            w.writerow([now,n,hz])
            prev=n
            previous=now
        if proc.poll() is not None: break
        time.sleep(.002)
sys.exit(proc.wait())
