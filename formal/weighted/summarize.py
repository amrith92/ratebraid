"""python3 summarize.py path/to/raw.log ...   Python 3.10+, no packages."""
import csv, re, sys
from pathlib import Path
from statistics import median
from collections import defaultdict
modes = 'postgres static jointLag minimaxLag estimateLag pull1 pull8 pull8Delay'.split()
profiles = 'balanced skew reverse swing jitter burst trap shock'.split()
def bound(p, d):
    # Smallest positive size of a home's last window. Jitter is conservatively >= 2.
    small = dict(balanced=20, skew=4, reverse=4, swing=2, jitter=2, burst=20, trap=5, shock=10)[p]
    if d == 1: return 399
    return 395 if small >= 12 else 398 if small >= 4 else 399

def report(src):
    inputs, misses = {}, {}
    for line in src.read_text().splitlines():
        match = re.search(r'(ADAPT|PIPE|MISS)_CSV,(\w+(?:,\w+)+)',line)
        if not match: continue
        tag, data = match.groups()
        values = data.split(',')
        d = int(values.pop(0)) if tag == 'MISS' else (1 if tag == 'ADAPT' else 8)
        t,p,m,*nums = values
        assert p in profiles and m in modes and t in '12345'
        key = d, p, m, int(t)
        dest = misses if tag == 'MISS' else inputs
        assert key not in dest
        dest[key] = list(map(int, nums))
    assert len(inputs)==640 and len(misses)==240, (len(inputs), len(misses))
    groups = defaultdict(list)
    with src.with_suffix('.csv').open('w') as output:
        writer=csv.writer(output)
        writer.writerow('depth profile mode trial left right tokens work paise elapsed_ns reserve_p99_ns success_p99_ns all_p99_ns control_ns longest_tick_ns proactive_sends coordinated_reserves funded_pulls opt_upper regret_upper'.split())
        for key in sorted(inputs):
            d,p,m,t = key
            a,b,x,y,z,ns,r,s,q,c,h,k = inputs[key]
            n = a+b
            assert 0<n<=bound(p,d) and x+8*y==56*n and x<=12800 and y<=1200 and z<=2800
            assert 0<=h<=c<=ns and min(r,s,q)>0 and r<=q
            calls, funded = misses[key] if m.startswith('pull') else (400 if m=='postgres' else 0,0)
            if m.startswith('pull'):
                assert k==c==0 and 0<=funded<=calls<=400 and 400-n<=calls
            writer.writerow([*key,*inputs[key],calls,funded,bound(p,d),bound(p,d)-n])
            groups[d,p,m].append([n,x/128,y/12,z/28,r/1e6,s/1e6,q/1e6,calls/4,funded,k,bound(p,d)-n,n*1e9/ns])
    lines = ['# Two-home weighted replay', '', 'Each row gives medians of five trials. Latency is in ms. The final column includes inter-window control costs. Regret is an upper bound in jobs against any feasible path under the same FIFO rule. Synchronous coordination counts admission attempts that contact a peer or pooled store. Proactive sends occur separately.', '']
    for d in [1,8]:
        lines += [f'## FIFO depth {d}', '', '| Profile | Mode | OK /400 | Token % | Work % | Paise % | Reserve p99 | Success p99 | All p99 | Coord % | Funded | Sends | Regret ≤ | OK/s |', '|---|---|'+'---:|'*12]
        for p in profiles:
            for m in modes:
                g=groups[d,p,m]
                assert len(g)==5
                v=list(map(median,zip(*g)))
                lines.append('| '+p+' | '+m+' | '+' | '.join(f'{x:.2f}' if i in [1,2,3,4,5,6,7,11] else str(x) for i,x in enumerate(v))+' |')
        lines+=['','### Across all eight profiles', '', 'Equal-sized trials. Utilization and coordination use totals, p99 columns are medians of 40 trial p99s.', '', '| Mode | OK | Attempts | Token % | Work % | Paise % | Coord % | Reserve p99 | Success p99 | All p99 | Worst regret bound |', '|---|'+'---:|'*10]
        for m in modes:
            data=[row for p in profiles for row in groups[d,p,m]]
            cols=list(zip(*data))
            vals=[sum(cols[0]),16000]+[sum(cols[i])/40 for i in [1,2,3,7]]+[median(cols[i]) for i in [4,5,6]]+[max(cols[10])]
            lines.append('| '+m+' | '+' | '.join(str(u) if isinstance(u,int) else f'{u:.2f}' for u in vals)+' |')
        lines+=['','### Trial details','','| Profile | Mode | Completed | Coordination % | Reserve p99 range | Success p99 range | All p99 range |','|---|---|---|---|---|---|---|']
        for p in profiles:
            for m in modes:
                samples=groups[d,p,m]
                ranges=['%.2f–%.2f'%(min(r[i] for r in samples),max(r[i] for r in samples)) for i in (4,5,6)]
                lines.append(f'| {p} | {m} | {[r[0] for r in samples]} | {[r[7] for r in samples]} | '+' | '.join(ranges)+' |')
        lines.append('')
    src.with_suffix('.md').write_text('\n'.join(lines)+'\n')
for path in sys.argv[1:]:
    report(Path(path))
