"""Validate the eight-window continuation and all compared inputs."""
from pathlib import Path
import csv
cols=Path('waves.csv').read_text().splitlines()[0].split(',')
rows=[]
for f in sorted(Path('extended').glob('*.csv')):
    lines=list(csv.reader(f.open()))
    assert len(lines)==8 and all(len(z)==len(cols) for z in lines)
    for i,row in enumerate(lines,1):
        r=dict(zip(cols,row[:2]+list(map(int,row[2:]))))
        assert r['wave']==i and r['bytes']<=10_000_000 and 0<=r['renewed']<=r['prior']<=750000
        assert r['p50']<=r['p99']<=r['p999'] and r['p99']<=r['arrival99']<=r['arrival_max']
        assert 0<=r['new']<=250000 and r['renewed']<=r['returning']<=750000
        assert int(f.with_suffix('.log').read_text().split()[-1])==r['bytes']
        rows.append(r)
assert len(rows)==64
for t in (8,4):
    for w in range(1,9):
        a=[r for r in rows if r['sec']==t and r['wave']==w]
        assert len(a)==4 and len({r['trace'] for r in a})==1
    for arm in ('tag','compact','quotient','dense'):
        a=[r for r in rows if r['sec']==t and r['arm']==arm]
        assert len(a)==8
        served=sum(r['new']+r['returning'] for r in a)
        print(t,arm,served,round(100*served/8e6,4),'%',[round(r['lag']/1e9,3) for r in a], 'end rate',round(8e6/(8*t+a[-1]['lag']/1e9)))
with open('long-waves.csv','w') as f:
    writer=csv.DictWriter(f,fieldnames=cols);writer.writeheader();writer.writerows(rows)
print('verified probes',sum(r['early']+r['duplicate'] for r in rows))
