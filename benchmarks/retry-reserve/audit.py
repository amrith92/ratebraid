"""Audit the recorded tables. Assertions are deliberately mandatory."""
from pathlib import Path
import sys, csv
if not __debug__: raise SystemExit('Enable assertions.')
here=Path(__file__).resolve().parent
raw=Path(sys.argv[1]) if len(sys.argv)>1 else here/'raw'
def rows(name):
    with (raw/(name+'.csv')).open() as f:
        return [{k:int(v) if v not in ('true','false') else v=='true' for k,v in r.items()}
            for r in csv.DictReader(line for line in f if not line.startswith('['))]
def timing(r,n):
    assert r['sample']==n and 0<=r['p50']<=r['p99']<=r['p999']<=r['max'] and r['wallNs']>0
    assert 0<=r['slow']<=n
def match(ref,new):
    assert new['bytes']<=ref['bytes']
    assert new['live']==ref['live']
def pair(n,salt,step):
    ref,new=[rows(f'{n}-{salt}-{step}-{a}') for a in ('ref','paired')]
    passes=4 if n==10**6 and (salt,step)!=(17,64) else 2
    assert len(ref)==len(new)==passes
    expiry={1000000:9991256,10000000:99991256,100000000:962242520}[n]
    side={1000000:64,10000000:512,100000000:4096}[n]
    for i,(a,b) in enumerate(zip(ref,new)):
        match(a,b)
        assert a['slots']-b['slots']==3*64*side+2048
        assert a['side']==0 and b['side']==side
        for r in (a,b):
            assert (r['n'],r['step'],r['salt'],r['pass'])==(n,step,salt,i)
            assert (r['initialMiss'],r['firstHash'])==(ref[0]['denied'],ref[0]['firstHash'])
            assert r['live']==n and r['bytes']<=expiry and 0<=r['denied']<=r['extras']<=n//100
            assert 0<=r['recovered']<=r['initialMiss']
            assert r['initialMiss']-r['recovered']<=r['denied']
            timing(r,n)
            if i<=1: assert r['denied']==r['initialMiss']-r['recovered']+r['previousLost']
            if i==0: assert r['early']==r['previousLost']==r['recovered']==0
            if step==0: assert r['early']==r['immediate']==0
            else:
                assert 0<r['immediate']<=n//step
                if i: assert 0<r['early']<=n//step
            if step==1: assert r['immediate']==n-r['denied']
        assert a['recovered']==0
        if i==0: assert a['extras']==b['extras']
        if i: assert 100*b['recovered']>95*b['initialMiss'],b
        assert b['denied']<=a['denied'],(a,b)
    for count in ('denied','extras'):
        assert sum(r[count] for r in new)<=sum(r[count] for r in ref)
    if n==10**6:
        old=rows(f'{n}-{salt}-{step}-legacy')
        assert len(old)==2
        for j,v in enumerate(old):
            timing(v,n)
            assert (v['step'],v['side'],v['salt'],v['live'],v['pass'])==(step,128,salt,n,j)
            assert v['firstHash']==ref[0]['firstHash'] and v['initialMiss']==ref[0]['denied']
            assert new[j]['bytes']<=v['bytes']<=ref[j]['bytes']
            assert new[j]['denied']<=v['denied'] and new[j]['extras']<=v['extras']
        assert old[0]['denied']==ref[0]['denied']
        assert old[1]['denied']==old[0]['denied']-old[1]['recovered']+old[1]['previousLost']
    print(f"{n:>9} {salt} step {step:>2} recovered {new[1]['recovered']}/{new[0]['denied']} return denials {ref[1]['denied']} -> {new[1]['denied']}")
    return ref,new

controls={}
for seed in (17,31,73):
    for step in (0,1,64):
        a,b=pair(10**6,seed,step)
        counts=[(r['firstHash'],r['recovered'],r['denied'],r['previousLost']) for r in b[:2]]
        assert counts==controls.setdefault(seed,counts)
        if step==1:
            for j in range(1,len(b)):
                for arm in (a,b): assert arm[j]['early']==arm[j-1]['immediate']
    cohorts=[]
    for step in (0,1):
        values=rows(f'explain-{seed}-{step}')
        assert len(values)==b[0]['denied']
        assert all(0<=r['position']<10**6 and r['salt']==seed and r['step']==step for r in values)
        assert len(set(r['position'] for r in values))==len(values)
        assert all(r['sameBits']==r['deniedAgain'] for r in values)
        assert sum(not r['deniedAgain'] for r in values)==b[1]['recovered']
        cohorts.append([(r['position'],r['deniedAgain']) for r in values])
    assert cohorts[0]==cohorts[1]
a,b=pair(10**7,17,64)
ref,new=[rows('bursts-'+arm) for arm in ['ref','paired']]
assert len(ref)==len(new)==20
for i,(u,v) in enumerate(zip(ref,new)):
    match(u,v)
    assert u['hash']==v['hash']==ref[0]['hash'] and u['live']==10**6
    for r in (u,v):
        timing(r,10**6)
        assert r['pass']==i and r['miss']<=r['extras']<10000 and r['bytes']<=9991256
        assert r['instant']>0 and (i==0 or r['early']>0)
        if i==0:
            assert r['missRetries']==3*r['miss'] and r['paidRetries']==3*(10**6-r['miss'])
        else: assert r['missRetries']==r['paidRetries']==0
    assert v['miss']+v['missRetries']<=u['miss']+u['missRetries']
    assert v['extras']+v['missRetries']<=u['extras']+u['missRetries']
    if i: assert 100*v['rec']>95*new[0]['miss']
print("Off-grid first-return recoveries",new[1]['rec'],"of",new[0]['miss'],"including eligible retries, total denials",*[sum(r['miss']+r['missRetries'] for r in arm) for arm in (ref,new)])
if '--partial' not in sys.argv: pair(10**8,17,64)
if (raw/'rebuild').is_dir():
    for arm in ('paired','ref'):
        name='1000000-17-64-'+arm
        keys=['initialMiss','firstHash','recovered','denied','previousLost','live','bytes','extras']
        assert [[r[k] for k in keys] for r in rows(name)]==[[r[k] for k in keys] for r in rows('rebuild/'+name)]
    print("Clean smoke build matched cohorts, decisions, extras and memory.")
print("All selected controls passed.")
