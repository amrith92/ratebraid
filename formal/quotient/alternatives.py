"""Bounded state closure with deferred tombstones, preferred and fallback.
Distinct logical targets, one stripe, four keys, three cells, two probes.
Cell tuple is (quotient, displacement, remaining); reservation is transient.
The reference stores all four debts indexed by full key.
"""
from itertools import permutations, combinations
from collections import deque
M=3
keys=(0,1,3,4)
dead=(-1,-1,0)
def path(k):
    return [k%M, (k%M+1+(k//M)%2)%M]
def prepare(c,k,res,mut):
    chosen=None
    for j,i in enumerate(path(k)):
        v=c[i]
        hit=v is not None and v[:2]==(k//M,j)
        if hit and v[2]:return None
        if (chosen is None and (v is None or not v[2])) or hit:
            if i not in res:chosen=(i,(k//M,j,2))
            elif v is None and res[i] and mut!='skip':return None
        if (v is None and chosen is not None) or hit:break
    return chosen
def check(c,d):
    for k,t in zip(keys,d):
        remain=0
        for j,i in enumerate(path(k)):
            v=c[i]
            if v is None:break
            if v[:2]==(k//M,j):
                remain=v[2]
                break
        if t!=remain:return False
    return True
requests=[]
for n in range(1,5):
    for ix in combinations(range(4),n):
        for a,b in [(-1,-1),*permutations(ix,2)]:
            requests.append([(i,1 if i==a else 2 if i==b else 0) for i in ix])
def run(mut):
    start=((None,)*3,(0,)*4,2)
    seen={start}
    q=deque([start]);edges=0
    while q:
        c,d,r=q.popleft()
        if not check(c,d):return False,len(seen),edges
        ns=[]
        # Age without removing an expired key. A page slide can occur later.
        ns.append((tuple(v[:2]+(max(0,v[2]-1),) if v else v for v in c),
                   tuple(max(0,t-1) for t in d),min(2,r+1)))
        for j,v in enumerate(c):
            if v and not v[2] and v!=dead:
                ns.append((c[:j]+(dead,)+c[j+1:],d,r))
        for req in requests:
            res={};failed=set();cand=[]
            for ix,role in req:
                pending=prepare(c,keys[ix],res,mut)
                if pending is None:failed.add(role)
                else:
                    slot,v=pending
                    res[slot]=role
                    cand.append((ix,role,slot,v))
            if not r or 0 in failed or {1,2}<=failed:
                ns.append((c,d,r));continue
            chosen=2 if 1 in failed else 1
            cc=list(c);dd=list(d)
            for ix,role,slot,v in cand:
                if role in (0,chosen) or mut=='both':cc[slot]=v
            for ix,role in req:
                if role in (0,chosen):
                    if dd[ix]:return False,len(seen),edges
                    dd[ix]=2
            ns.append((tuple(cc),tuple(dd),r-1))
        for state in ns:
            edges+=1
            if state not in seen:
                seen.add(state);q.append(state)
    return True,len(seen),edges
for m in ('','skip','both'):
    valid,n,e=run(m)
    print(m or 'correct',valid,n,e)
    assert valid==(m=='')
