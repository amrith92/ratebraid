import csv,sys,math
from pathlib import Path
cols='arm clock sec seed wave bytes initial new returning prior renewed p50 p99 p999 new99 repeat99 arrival99 arrival_max lag early duplicate trace'.split()
rows=[]
for f in sorted(Path('out').glob('*.csv')):
    src=list(csv.reader(f.open()))
    if len(src)!=2:
        if 'partial' in sys.argv:continue
        raise AssertionError(f)
    for i,row in enumerate(src,1):
        assert len(row)==len(cols)
        r=dict(zip(cols,row[:2]+list(map(int,row[2:]))))
        assert r['wave']==i and r['bytes']<=10_000_000 and r['renewed']<=r['prior']<=750000
        assert r['p50']<=r['p99']<=r['p999'] and r['p99']<=r['arrival99']<=r['arrival_max']
        assert 0<=r['new']<=250000 and r['renewed']<=r['returning']<=750000
        assert int(f.with_suffix('.log').read_text().split()[-1])==r['bytes']
        rows.append(r)
assert len(rows)>0
if 'partial' not in sys.argv:
    assert len(rows)==48
    for t in {r['sec'] for r in rows}:
        for k in ['ns','grid'] if t==64 else ['ns']:
            for w in [1,2]:
                a=[r for r in rows if r['sec']==t and r['clock']==k and r['wave']==w]
                assert len(a)==4 and len({r['trace'] for r in a})==1
    with open('waves.csv','w') as f:
        writer=csv.DictWriter(f,fieldnames=cols);writer.writeheader();writer.writerows(rows)
for clock,sec in [('ns',64),('grid',64),('ns',8),('ns',4),('ns',2),('ns',1)]:
    for arm in ['tag','compact','quotient','dense']:
        a=[r for r in rows if (r['arm'],r['clock'],r['sec'])==(arm,clock,sec)]
        if len(a)!=2:continue
        def total(k):return sum(r[k] for r in a)
        print(clock,sec,arm,(total('new')+total('returning'))/20000,total('new')/5000,round(total('renewed')*100/total('prior'),3),[round(r['p99']/1000,2) for r in a],[round(r['arrival99']/1e6,3) for r in a],[round(r['lag']/1e6,3) for r in a])
print('verified probes',sum(r['early']+r['duplicate'] for r in rows))
