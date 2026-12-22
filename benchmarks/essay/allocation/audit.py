"""Replay each grant independently of the benchmark. All times are logical ticks."""
import csv, gzip, math, json, struct, sys, statistics, os
from pathlib import Path
if not __debug__:raise SystemExit("enable assertions")
root=Path(os.getenv('RESULTS','raw'))
partial='partial' in sys.argv
def pct(xs,p):
    return sorted(xs)[math.ceil(p*len(xs))-1] if xs else 0
def audit(path):
    data=json.loads(path.read_text())
    mode,case,seed,n=(data[k] for k in ['mode','case','seed','duration'])
    records=iter(struct.iter_unpack('>bQQ',gzip.decompress(path.with_suffix('.bin.gz').read_bytes())))
    primary=mode in ('redis','pipe')
    cap=[60000,40000,40000]+[50000]*4
    rates=[12000,8000,8000]+[10000]*4
    balance=list(cap)
    due={}
    calls=[];arrivals=[];grant_times=[];per_tick=[];by_owner=[];ends=[];lost=0;refused=0
    issue={t:rows for t,weights,rows in data['allocation']}
    for t,weights,rows in data['allocation']:
        for k,total in enumerate(rates[:3]):
            denom=sum(weights[4*k:4*k+4])+4
            assert sum(row[k] for row in rows)<=total
            assert all(row[k]==total*(1+weights[4*k+i])//denom for i,row in enumerate(rows))
    subcap=[15000,10000,10000]
    sub=[subcap.copy() for i in range(4)]
    subrate=[[3000,2000,2000] for i in range(4)]
    expiry=0
    for tick in range(n):
        balance=[min(z+x,c) for c,z,x in zip(cap,balance,rates)]
        if tick and (mode=='fixed' or tick<=expiry):
            for i in range(4):
                # The plan at 200 named the retired owner. No lease earns for its successor.
                if mode=='lease' and case=='crash' and i==0 and 225<tick<=250:continue
                sub[i]=[min(c,z+x) for c,z,x in zip(subcap,sub[i],subrate[i])]
        if tick in issue:subrate=issue[tick];expiry=(tick//50+1)*50
        ok=[0]*4;completion=[[] for _ in range(4)];denied=[]
        for i in range(4):
            hot=(0 if tick<250 else 1) if case=='traffic' and 100<=tick<400 else -1
            count=10 if case=='light' else 40 if hot<0 else 130 if hot==i else 10
            if tick==225 and case=='crash' and i==0 and not primary:sub[i]=[0]*3
            absent=case=='crash' and i==0 and 125<=tick<(126 if primary else 250 if mode=='lease' else 225)
            offline=case=='outage' and ((primary and (62<=tick<80 or 125<=tick<210)) or
                                      (mode=='lease' and 150<=tick<210))
            for j in range(count):
                code,ns,delay=next(records)
                assert (code==-1)==(absent or offline) and ns<=delay
                if code==-1:lost+=1;continue
                calls.append(ns);arrivals.append(delay)
                key=(i,(tick*160+(j-1 if j%10==9 else j)+seed*177)%32768)
                w=(int(j%4==3) if hot==i else (j+tick+seed+i)%2)+1
                group=[0,w,3+i]
                if not primary:
                    expected=(sub[i][0]>=100 and sub[i][w]>=100 and balance[3+i]>=100 and due.get(key,0)<=tick)
                    assert expected==bool(code),(path,tick,i,j,expected,code)
                if code==0:
                    refused+=1
                    if primary:denied.append((key,group))
                    continue
                assert code==1 and due.get(key,0)<=tick and all(balance[b]>=100 for b in group),(path,tick,key,balance)
                for b in group:balance[b]-=100
                due[key]=tick+100
                if not primary:sub[i][0]-=100;sub[i][w]-=100
                ok[i]+=1
                grant_times.append(ns)
                completion[i].append(tick*10_000_000+delay)
        # Clients may interleave inside a tick. A denied offer must still
        # be blocked after its peers finish. This is necessary, not sufficient.
        for key,group in denied:
            assert due.get(key,0)>tick or any(balance[b]<100 for b in group),(tick,key)
        per_tick.append(sum(ok));by_owner.append(ok);ends.append(completion)
    assert next(records,None) is None
    total=sum(per_tick)
    assert len(calls)+lost==total+lost+refused==n*(40 if case=='light' else 160)
    def gap(lo,hi,owner=None):
        def found(t):
            return ends[t][owner] if owner is not None else sum(ends[t],[])
        prev=max(v for t in range(lo) for v in found(t))
        cur=min(v for t in range(hi,n) for v in found(t))
        return round((cur-prev)/1e6,2)
    result=dict(case=case,mode=mode,seed=seed,offers=total+lost+refused,grants=total,
         denied=refused,unavailable=lost,
         p50_us=round(pct(calls,.5)/1000,3),p99_us=round(pct(calls,.99)/1000,3),
         p999_us=round(pct(calls,.999)/1000,3),grant99_us=round(pct(grant_times,.99)/1000,3),
         arrival99_ms=round(pct(arrivals,.99)/1e6,3),arrival999_ms=round(pct(arrivals,.999)/1e6,3),
         wall_s=round(max(data['elapsed']/1e9,n/100),4),
         grants_s=round(total/max(data['elapsed']/1e9,n/100)),graph=sum(data['final']),
         redis_bytes=data['ledger']+data['coordinator'],
         first=sum(per_tick[:100]),shift=sum(per_tick[100:150]),settled=sum(per_tick[150:250]),
         reversal=sum(per_tick[250:300]),adapted=sum(per_tick[300:400]),back=sum(per_tick[400:]),
         brief=sum(per_tick[62:80]),long=sum(per_tick[125:210]),after=sum(per_tick[210:235]))
    if case=='crash':
        ret=next(t for t in range(125,n) if by_owner[t][0])
        result.update(restart_tick=ret,gap_ms=gap(125,ret,0),
                      peers=sum(sum(o[1:]) for o in by_owner[125:225]))
    if case=='outage':
        result.update(first_back=next(t for t in range(210,n) if per_tick[t]),
                      outage_ms=gap(125 if primary else 150 if mode=='lease' else 210,210))
    return result
allrows=[audit(p) for p in sorted(root.glob('*-*-*.json'))]
if not partial:
    assert len(allrows)==34
    for case,modes in [('traffic',4),('outage',3),('crash',3),('light',4)]:
        group=[r for r in allrows if r['case']==case]
        assert len({r['mode'] for r in group})==modes
        assert len(group)==(modes if case=='light' else modes*3)
    with (root/'summary.csv').open('w') as f:
        out=csv.DictWriter(f,lineterminator="\n",fieldnames=list(dict.fromkeys(k for r in allrows for k in r)))
        out.writeheader()
        out.writerows(allrows)
for r in allrows:
    print(*(r[k] for k in ['case','mode','seed','grants','unavailable','p99_us','p999_us','arrival99_ms','grants_s','brief','long']),r.get('gap_ms',''))
print('verified',len(allrows),'trials',sum(r['offers'] for r in allrows),'offers')
