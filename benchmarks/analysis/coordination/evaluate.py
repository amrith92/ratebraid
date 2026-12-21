"""Replay all accepted charges against an independent menu oracle."""
import csv
from pathlib import Path
import struct
import sys
import numpy as np

U = 10**12
assert __debug__
base, trial = map(Path, sys.argv[1:])

def forced(n, burst, rate, calls):
    # Evaluate every silent split from FULL, with exact fractional carry.
    # Once balanced fails on w, only hot(w) can survive. Replay from the
    # start of this segment. Cut immediately upon exhausting the menu.
    cold = min(burst // n, max(10**9, burst // (8*n)))
    low = rate // (8*n)
    def split(hot):
        if hot < 0:
            return ([(burst//n + (w < burst%n))*1000 for w in range(n)],
                    [rate//n + (w < rate%n) for w in range(n)])
        c, r = [cold*1000]*n, [low]*n
        c[hot], r[hot] = (burst-(n-1)*cold)*1000, rate-(n-1)*low
        return c, r
    penalties = 0
    start = 0
    while start < len(calls):
        hot = -1
        for _ in range(2):
            cap, speeds = split(hot)
            money, last = cap.copy(), [0]*n
            for j in range(start, len(calls)):
                t, w = calls[j]
                money[w] = min(cap[w], money[w] + (t-last[w])*speeds[w])-U
                last[w] = t
                if money[w] < 0:
                    if hot < 0:
                        hot = w
                    else:
                        start = j+1
                        penalties += 1
                    break
            else:
                return penalties
    return penalties

def check(row):
    name = row['trace']
    rel = Path(row['matrix'])/'traces'/(name+'.bin')
    ref, cur = [(d/rel).read_bytes() for d in (base,trial)]
    assert ref[:60] == cur[:60] and len(cur) == len(ref)
    n, period, m, *pairs = struct.unpack_from('>iii6q', cur)
    assert m == 3
    def parse(x):
        return np.frombuffer(x, dtype=[('t','>i4'),('w','u1'),('f','u1')], offset=60)
    a, b = parse(ref), parse(cur)
    f, g = a['f'], b['f']
    assert (a['t']==b['t']).all() and (a['w']==b['w']).all() and ((f&3)==(g&3)).all()
    z = g >> 4
    assert (z<=2).all() and ((z==0) | ((g&12)==12)).all()
    hits = int(np.count_nonzero(z))
    attempts = int(np.count_nonzero(g&8))
    changes = int(z.sum())
    assert int(np.count_nonzero(f&8))==int(row['attempts'])
    admitted = int(np.count_nonzero((g&6)==6))
    assert int(np.count_nonzero((f&6)==6))==int(row['admitted'])
    penalties = []
    for k in range(3):
        cap, rate = pairs[2*k:2*k+2]
        if not cap:
            continue
        selected = (g&4)!=0
        if k:
            selected &= (g&1)==(2-k)
        calls = list(zip(b['t'][selected].tolist(), b['w'][selected].tolist()))
        balance = last = 0
        for t, w in calls:
            balance = min(cap*1000, balance+(t-last)*rate)-U
            assert balance >= 0, (name, k, t)
            last = t
        penalties.append(forced(n,cap,rate,calls))
    # Per-budget disjoint witness counts. Never add them as a global floor.
    budget_limit = 2*sum(penalties)+len(penalties)
    assert hits<=changes<=budget_limit, (name,hits,changes,penalties)
    return [row['path'], name, int(row['count']), int(row['feasible']), int(row['attempts']),
            attempts, attempts-hits, changes, budget_limit,
            int(row['admitted']), admitted, admitted-int(row['admitted']),
            int(np.count_nonzero((g&6)==4))-int(np.count_nonzero((f&6)==4))]

rows = list(csv.DictReader((base/'bounds.csv').open()))
assert len(rows)==578 and len(set(x['trace'] for x in rows))==578
results = [check(row) for row in rows]
header = 'path trace floor plan adaptive online residual changes switch_limit legit_base legit_trial delta abuse_delta'.split()
with (trial/'comparison.csv').open('w') as out:
    w = csv.writer(out, lineterminator='\n')
    w.writerow(header)
    w.writerows(results)
print(*header, 'regressions')
for path in sorted({r[0] for r in results}):
    group = [r for r in results if r[0]==path]
    print(path,len(group),*map(sum,list(zip(*group))[2:]),sum(r[-2]<0 for r in group))
    for r in group:
        if r[-2]<0 or path in ('rotating','placement'):
            print(' ',*r[1:])
