"""Verify the matched owner/day replay and account for every renewal attempt."""
import csv
from pathlib import Path
import sys

if not __debug__:
    raise RuntimeError('Run with assertions enabled')
directory=Path(sys.argv[1])
days=int(sys.argv[2])
assert 1<=days<=100
samples={}
for arm in ('false','true'):
    with (directory/(arm+'.csv')).open() as stream:
        rows=list(csv.DictReader(stream))
    assert len(rows)==days*4
    data={}
    for row in rows:
        assert row.pop('guarded')==arm
        r={k:int(v) for k,v in row.items()}
        assert all(v>=0 for v in r.values())
        assert r['incumbents']+r['spare']==26_250_000
        assert max(r['live'],r['added'])<=r['spare']
        assert r['added']+r['denied']<=r['offered']
        assert r['witness']+r['other']==r['miss'] and r['witness']<=r['evicted']
        if arm=='true':
            assert r['miss']==r['evicted']==0, r
        data[r['day'],r['owner']]=r
    for d in range(1,days+1):
        daily=[data[d,o] for o in range(4)]
        assert sum(x['incumbents'] for x in daily)==100_000_000
        assert sum(x['offered'] for x in daily)==10_000_000
    samples[arm]=data
    print(arm,{k:sum(x[k] for x in data.values()) for k in
               ('incumbents','offered','added','miss','evicted','witness','other','retries')})
a,b=samples.values()
for key in a:
    assert all(a[key][k]==b[key][k] for k in ('incumbents','spare','offered'))
print('Fresh grant change',sum(b[key]['added']-a[key]['added'] for key in a))
