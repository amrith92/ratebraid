"""Render the numerical tables in appendix P from audited summaries."""
import csv, json, statistics
from pathlib import Path
from statistics import median
raw=Path('raw')
names={'redis':'Redis, individual','pipe':'Redis, pipeline','fixed':'Equal shares','lease':'Revised shares'}
rows=list(csv.DictReader((raw/'summary.csv').open()))
def values(case,mode,k):
    return [float(r[k]) for r in rows if r['case']==case and r['mode']==mode]
def v(case,mode,k):
    return median(values(case,mode,k))
def num(n):
    return f'{int(n):,}'
def table(cols,entries):
    return '\n'.join(['| '+' | '.join(cols.split('/'))+' |','| --- |'+' ---: |'*cols.count('/')]+
        ['| '+' | '.join(row)+' |' for row in entries])
def normal(case):
    data=[]
    for m,name in names.items():
        f=lambda k:v(case,m,k)
        times=values(case,m,'p99_us')
        data.append([name,num(f('grants')),num(f('grants_s')),f"{f('p99_us'):,.1f}",
                     f"{f('p999_us'):,.1f}",f"{f('arrival99_ms'):,.1f}",
                     f"{f('wall_s'):.3f}"])
    return table("Arrangement/Grants/Grants per s/Call p99 µs/Call p99.9 µs/Arrival p99 ms/Elapsed s",data)
def faults(case):
    data=[]
    for m in ('redis','fixed','lease'):
        f=lambda k:v(case,m,k)
        extra=[num(f('brief')),num(f('long'))] if case=='outage' else [num(f('restart_tick')),f"{f('gap_ms'):,.1f}"]
        data.append([names[m]]+extra+[num(f('grants')),num(f('unavailable')),f"{f('p99_us'):,.1f}",f"{f('p999_us'):,.1f}",f"{f('arrival99_ms'):,.1f}"])
    title="Short grants/Long grants" if case=='outage' else 'First grant tick for A/Gap for A, ms'
    return table("Arrangement/"+title+"/All grants/Unavailable/Call p99 µs/Call p99.9 µs/Arrival p99 ms",data)
def rates():
    samples=[x[2]/1e6 for p in raw.glob('traffic-lease-*.json') for x in json.loads(p.read_text())['timings']]
    assert len(samples)==30
    return (f"Each five-second run with revised shares used ten plan publications and forty reads, against 80,000 script calls for central decisions. The pipelined client sent 2,000 batches. "
        f"Across 30 allocations the median time to publish and collect four replies was {median(samples):.2f} ms. The largest was {max(samples):,.2f} ms. The first allocation includes cold client work. "
        "The dispatch clock includes this pause. The individual local call clock does not.")
def material():
    return {'NORMAL':normal('traffic'),'FAILURES':faults('outage'),'CRASH':faults('crash'),'PLAN':rates(),
            'LIGHT':normal('light')}
if __name__=='__main__':
    for k,item in material().items():print(k,item,sep='\n')
