"""Exhaustively compare a small staged quotient stripe with full keys.
Three positions, two probes, four keys, two-tick permits and a root of
capacity two. Histories close under time, requests and pair admissions.
Cells store (quotient, probe number, remaining debt), never a full key.
"""
from collections import deque
from itertools import combinations

M=3
KEYS=(0,1,3,4)
D=2
empty=None
dead=(-1,0,0)
def place(k,j):
    return (k%M+j*(1+(k//M)%2))%M

def probe(cells,k,occupied=frozenset(),fault=''):
    free=None
    for j in range(2):
        i=place(k,j)
        v=cells[i]
        hit=v is not None and v[:2]==(k//M,j)
        if hit and v[2]>0:
            return None
        if ((free is None and (v is None or v[2]==0)) or hit):
            if i not in occupied or fault=='alias':
                free=(i,(k//M,j,D))
        if (v is None and free is not None) or hit:
            break
    return free

def state_check(cells,debts):
    for k,d in zip(KEYS,debts):
        represented=0
        for j in range(2):
            v=cells[place(k,j)]
            if v is None:break
            if v[:2]==(k//M,j):
                represented=v[2]
                break
        if d!=represented: return False
    return True

def explore(fault):
    init=((None,)*M,(0,)*len(KEYS),2)
    seen={init}
    queue=deque([init])
    edges=0
    while queue:
        cells,d,r=queue.popleft()
        if not state_check(cells,d):return False,len(seen),edges
        nxt=[]
        def age(v):
            if v is None:return None
            if v[2]<=1:return None if fault=='hole' else dead
            return v[:2]+(v[2]-1,)
        nxt.append((tuple(map(age,cells)),tuple(max(0,x-1) for x in d),min(2,r+1)))
        for count in [1,2,3]:
            for req in combinations(range(len(KEYS)),count):
                reserved={}
                for index in req:
                    hit=probe(cells,KEYS[index],reserved,fault)
                    if hit is None: break
                    reserved[hit[0]]=hit[1]
                else:
                    if r:
                        if any(d[i] for i in req):return False,len(seen),edges
                        new=tuple(reserved.get(i,v) for i,v in enumerate(cells))
                        nxt.append((new,tuple(D if i in req else x for i,x in enumerate(d)),r-1))
                        continue
                if fault=='partial' and reserved:
                    nxt.append((tuple(reserved.get(i,v) for i,v in enumerate(cells)),d,r))
                else:
                    nxt.append((cells,d,r))
        for s in nxt:
            edges+=1
            if s not in seen:
                queue.append(s)
                seen.add(s)
    return True,len(seen),edges

for fault in ('','alias','hole','partial'):
    ok,n,e=explore(fault)
    print(fault or 'correct',ok,n,e)
    assert ok==(fault=='')
