"""Audit the extra-space comparison. Run from any directory with Python 3.11+."""
from pathlib import Path
import sys, csv, math
if not __debug__:
    raise SystemExit("Run with assertions enabled")
here=Path(__file__).resolve().parent
folder=here/(sys.argv[1] if len(sys.argv)>1 else 'raw')
def table(path):
    with path.open() as f:
        return list(csv.DictReader(f))
earlier=table(here.parent/'data/matched.csv')
fields=list(earlier[0])
waves=table(here.parent/'data/long-waves.csv')
worst=[max(int(r['arrival99']) for r in waves if r['sec']=='8' and r['arm']==arm)
       for arm in ['tag','compact','quotient','dense']]
assert worst==[110000000,175000000,238000000,157000000]
N=1_000_000
def space(n):
    # exact integer ceiling, 100 * n / 92
    return 13*((n*100+91)//92)
assert space(N)==14130441
assert space(100*N)==1_413_043_489
measured,=[int(r['bytes']) for r in table(here.parent/'data/compacting-summary.csv')
           if r['mode']=='individual' and r['n']=='100000000' and r['phase']=='1']
assert measured==962125400
print('100M projected dense array bytes minus measured gate bytes',space(100*N)-measured)
assert round(100*(1-measured/space(100*N)),1)==31.9
probes=0
for name,cap in [('compact',10000000),('dense10',10000000),('denseFloor',space(N)+512),('dense145',14500000)]:
    arm='compact' if name=='compact' else 'dense'
    with (folder/(name+'.csv')).open() as f:
        data=list(csv.reader(f))
    assert len(data)==2 and all(len(r)==len(fields) for r in data)
    rows=[dict(zip(fields,r[:2]+list(map(int,r[2:])))) for r in data]
    logs=(folder/(name+'.log')).read_text().splitlines()
    initial=rows[0]['initial']
    used=rows[0]['bytes']
    assert int(logs[0].split(',')[-1])<=cap and logs[-1]==f'prefill {initial} {used}'
    assert 0<used<=cap and 0<initial<=N
    if arm=='dense':
        assert initial==min(N,((cap-512)//13)*92//100)
    for w,r in enumerate(rows,1):
        assert (r['wave'],r['bytes'],r['initial'])==(w,used,initial)
        assert (r['arm'],r['clock'],r['sec'],r['seed'])==(arm,'ns',64,331)
        control,=[x for x in earlier if x['clock']=='ns' and x['arm']==arm and x['sec']=='64' and x['wave']==str(w)]
        assert int(control['trace'])==r['trace']
        if name=='dense10':
            assert all(int(control[k])==r[k] for k in ['new','returning','initial','prior','renewed','bytes'])
        assert 0<=r['new']<=250000 and 0<=r['renewed']<=r['prior']<=750000
        assert r['renewed']<=r['returning']<=750000
        assert r['p50']<=r['p99']<=r['p999'] and r['p99']<=r['arrival99']<=r['arrival_max']
        assert 0<r['early']<=980 and 0<r['duplicate']<=980
        probes+=r['early']+r['duplicate']
    new=sum(r['new'] for r in rows)
    grants=new+sum(r['returning'] for r in rows)
    if name=='denseFloor':
        assert (N-initial,2*N-grants,N//2-new)==(0,49135,42315)
    if name=='dense145':
        assert initial==N and grants==2*N and new==N//2
    def pair(k,scale,digits):
        return ' / '.join(f"{r[k]/scale:.{digits}f}" for r in rows)
    label={'compact':'Compacting tag, 10 MB','dense10':'Dense, 10 MB','denseFloor':'Dense, 14.13 MB','dense145':'Dense, 14.5 MB'}[name]
    line=f"| {label} | {used:,} | {initial:,} | {2*N-grants:,} | {N//2-new:,} | "+pair('p99',1000,2)+' | '+pair('arrival99',1000000,3)+' |'
    if folder.name=='raw':
        assert line in (here/'table.md').read_text()
    print(line)
print('Early and duplicate probes in eight paced waves',probes)
