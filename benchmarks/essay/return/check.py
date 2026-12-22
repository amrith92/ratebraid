"""Rebuild the cohort counts and verify the pressure run in this archive."""
import csv
from pathlib import Path
from collections import Counter
from subprocess import check_output
import sys
if not __debug__:raise SystemExit("Enable assertions")
here=Path(__file__).resolve().parent
raw=here/'raw'
def rows(p):
    with p.open() as f:
        return [dict((k,int(v)) for k,v in r.items() if k not in ('rolling','mode')) for r in csv.DictReader(f)]
summary=rows(here.parent/'data/compacting-summary.csv')
for n,miss,lost in [(10**6,457,0),(10**7,5831,1),(10**8,73006,1873)]:
    a,b=[r for r in summary if r['n']==n and r['phase']<2 and r['cap'] in (9991768,99991768,962243032)]
    assert a['refusals']==miss and a['grants']==b['previous'] and b['offers']==n
    assert b['grants']==b['renewed'] and b['previous']-b['renewed']==lost
    assert b['refusals']==miss+lost
assert 'Passed everyLiveSubset' in (raw/'masks.log').read_text()
for prefix,arms in [('r',['false','true','reserve','owner']),('plain',['diagnostic','reserve','owner'])]:
    for arm in arms:
        totals=[Counter() for _ in range(4)]
        for seed,first in [(17,472),(31,465),(73,475)]:
            rr=rows(raw/f'{prefix}-{seed}-{arm}.csv')
            assert len(rr)==4 and rr[0]['denied']==first and rr[0]['tag']==first
            for j,r in enumerate(rr):
                assert r['pass']==j and r['n']==1000000 and r['saltSeed']==seed
                assert r['bytes']==(9988696 if arm in ('reserve','owner') else 9991256)
                assert r['denied']==r['tag']+r['bank']+r['both'] and r['other']==0
                if arm!='true': assert r['denied']==r['tag'] and r['spills']==0
                assert 0<=r['firstStillDenied']<=min(first,r['denied'])
                if arm in ('false','diagnostic'): assert r['firstStillDenied']==first
                if j==1: assert r['denied']==r['firstStillDenied']+r['previousLost']
                if prefix=='plain':assert r['immediate']==r['early']==0
                else:assert r['immediate']>=15000 and (j==0 or r['early']>=15000)
                totals[j].update(r)
        expected={
            ('r','false'): [(1412,1416)]*3,
            ('r','true'): [(1,2847),(2,3676),(0,3538)],
            ('r','reserve'): [(994,998),(987,1406),(1167,1410)],
            ('r','owner'): [(994,998),(992,995),(992,995)],
            ('plain','diagnostic'): [(1412,1416)]*3,
            ('plain','reserve'): [(58,62),(58,1402),(1366,1391)],
            ('plain','owner'): [(58,62),(58,58),(58,58)]}
        assert [(r['firstStillDenied'],r['denied']) for r in totals[1:]]==expected[prefix,arm]
        print(prefix,arm,'  '.join(f"{r['firstStillDenied']}/{r['denied']}" for r in totals),
          'probes',sum(r['immediate']+r['early'] for r in totals),'tag/bank/both pass2',*(totals[1][k] for k in ['tag','bank','both']))
assert check_output([sys.executable,str(here/'proof/check.py')])==(raw/'proof.log').read_bytes()
p,=rows(raw/'pressure100.csv')
assert p['live']==100000000 and p['rounds']==500 and p['offers']==1000000
assert p['granted']==p['retries']==250000 and p['sideGrants']==125000
assert sum(p['w'+str(i)] for i in range(4))==250000
assert 0<=p['stillAvailable']<=250000 and 0<p['bytes']<=962243032
assert 0<p['p50']<=p['p99']<=p['p999']<=p['max']
print(p)
