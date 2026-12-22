"""Replay the recorded checks behind section N and Figure 9. Python 3.11+."""
import csv, subprocess, sys, statistics
from pathlib import Path
for script in ('analyse.py','extended.py'):
    subprocess.run([sys.executable,script],check=True,cwd='matched',stdout=subprocess.DEVNULL)
for name,copy in [('waves','matched'),('long-waves','long-waves')]:
    assert Path('matched',name+'.csv').read_text()==Path('data',copy+'.csv').read_text()
def read(file):
    with open(file) as f:return list(csv.DictReader(f))
def total(rows,column):return sum(int(r[column]) for r in rows)
def grants(rows):return total(rows,'new')+total(rows,'returning')
a=read('data/matched.csv')
b=read('data/long-waves.csv')
assert [total(rows,'early')+total(rows,'duplicate') for rows in [a,b]]==[68292,92850]
arms=['tag','compact','quotient','dense']
for clock,expected in [('ns',[844650,1998880,1625291,1415273]),('grid',[847455,1998895,1999459,1829575])]:
    groups=[[r for r in a if r['sec']=='64' and r['arm']==arm and r['clock']==clock] for arm in arms]
    assert [grants(g) for g in groups]==expected
    assert len({tuple(r['trace'] for r in g) for g in groups})==1
    if clock=='ns':
        assert total(groups[1],'new')==499598 and total(groups[2],'new')==276369
        assert total(groups[2],'renewed')==total(groups[2],'prior')
        assert max(int(g[-1]['lag']) for g in groups)<41e6
for s,expected in [('8',[3473772,7994527,6340949,5659205]),('4',[3466300,7994725,6340949,5659205])]:
    groups=[[r for r in b if r['sec']==s and r['arm']==arm] for arm in arms]
    assert [grants(g) for g in groups]==expected
    for g in groups:
        if s=='8':assert int(g[-1]['lag'])==0
        else:assert max(int(r['lag']) for r in g)>1e9
for s in ['1','2']:
    assert all(int(r['lag'])>0 for r in a if r['sec']==s and r['wave']=='2')
for name,want in [('turnover',327782),('pressure-turnover',999054)]:
    assert statistics.median(int(r['served']) for r in read('matched/historical/'+name+'.csv') if r['arm']=='tag')==want
tag=next(csv.reader(open('matched/historical/tag-100000000.csv')))
assert [int(tag[i]) for i in [4,5,6,12,18]]==[0,962243032,100000000,99927230,72770]
big=[r for r in read('data/quotient-summary.csv') if r['n']=='100000000' and r['phase']=='0']
assert sorted(int(r['refusals']) for r in big)==[0,20037051]
used=int(next(r['bytes'] for r in big if r['refusals']=='0'))
assert [round(100*(1-used/(100000000*item/.92)),2) for item in [10.25,10]]==[13.64,11.48]
assert 1_000_000_000//64==4*3_906_250
assert 2*16000+16000+12499==60499<65536
print("Checked all 112 paced waves, historical controls, clock arithmetic and dense projections.")
