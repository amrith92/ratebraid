"""Each bar spans at most 8,000 offers, regardless of store or phase."""
from pathlib import Path
import struct,gzip
exec(Path('figures.py').read_text().split("start('01-permit'")[0])
def results(mode):
    trials=[]
    for p in sorted(Path('allocation/raw').glob('traffic-'+mode+'-*.bin.gz')):
        with gzip.open(p,'rb') as f:
            grants=[v for v,ns,d in struct.iter_unpack('>bQQ',f.read())]
        assert len(grants)==80000 and min(grants)>=0
        trials.append([sum(grants[i:i+8000]) for i in range(0,len(grants),8000)])
    assert len(trials)==3 and all(v==trials[0] for v in trials)
    return [int(statistics.median(v)) for v in zip(*trials)]
start('12-shares',579,'The clerk at the wrong counter',
      'Permits issued in each half second    ·    8,000 applications per row')
txt(21,122,'Demand',16,weight=700)
columns=[('redis','One ledger',ink),('fixed','Equal shares',weak),('lease','Revised shares',green)]
labels=['Evenly','Evenly','Mostly to A','Mostly to A','Mostly to A','Mostly to B','Mostly to B','Mostly to B','Evenly','Evenly']
for i,label in enumerate(labels):
    y=156+39*i
    if i in (2,5,8):line(20,y-21,744,y-21)
    txt(22,y+5,label,17,ink,weight=700 if i in (2,5,8) else 400)
for j,(m,title,c) in enumerate(columns):
    x=190+186*j
    txt(x,122,title,17,c,weight=700)
    values=results(m)
    for i,v in enumerate(values):
        y=156+39*i
        box(x,y-7,108,14,'#e6e8e4')
        shade=rust if j==2 and i in (5,8) else c
        box(x,y-7,108*v/8000,14,shade)
        txt(x+171,y+5,f'{v:,}',16,shade,'end',700 if shade==rust else 400)
line(21,531,742,531)
txt(22,559,'Revised shares use the preceding half second. Each bar runs from 0 to 8,000.',16,weak)
end()
