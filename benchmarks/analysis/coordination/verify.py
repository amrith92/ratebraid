"""Independent checks from raw traces. No optimizer code, no floating point."""
import bisect, csv, struct, sys, math
from fractions import Fraction as Q
from pathlib import Path
from concurrent.futures import ProcessPoolExecutor
from collections import defaultdict,deque
U=10**12
root=Path(__file__).resolve().parent
assert __debug__, 'do not disable assertions'
def load(p):
    raw=p.read_bytes()
    n,period,m,*v=struct.unpack_from('>iii6q',raw)
    assert m==3 and (len(raw)-60)%6==0
    rights={b:(v[2*b]*1000,v[2*b+1]) for b in range(3) if v[2*b]}
    events=[]; attempts=[]; slow=0; last=0; charged=0; activity=0
    for i,(t,w,f) in enumerate(struct.iter_unpack('>iBB',memoryview(raw)[60:])):
        assert 0<=w<n and last<=t and f<16
        last=t
        b=2-(f&1)
        if 0 in rights or b in rights: activity+=1
        if f&8:
            assert 0 in rights or b in rights,(p,b,rights)
            attempts.append(i)
            slow+=int(bool(f&4))
        if f&2:
            events.append((i,t,w,b,bool(f&4)))
        if f&4:charged+=1
    return n,period,rights,events,attempts,slow,charged,(len(raw)-60)//6,activity
def old(n,period,rights,served):
    if 0 not in rights:return 0
    c,r=rights[0]
    q=deque();count=[0]*n;peaks=[0]*n;bound=0
    for i,t,w,b,ok in served:
        while q and t-q[0][0]>period:
            count[q.popleft()[1]]-=1
        q.append((t,w));count[w]+=1;peaks[w]=max(peaks[w],count[w])
        if sum(peaks)*U>c+n*1000+period*r:
            bound+=1;q.clear();count=[0]*n;peaks=[0]*n
    return bound
def validate_schedule(p,rights,n,served):
    rows=(root/'plan'/(p.stem+'.txt')).read_text().splitlines()
    ev=[(t,w,b)for _,t,w,b,_ in served if 0 in rights or b in rights]
    if not ev:
        assert not rows or not rights
        return 0
    bank={b:0 for b in rights};at=-1
    for line in rows:
        l,h,*alloc=map(int,line.split())
        assert l==at and l<h<=len(ev) and len(alloc)==3*n*len(rights)
        at=h
        start=0 if l<0 else ev[l][0]
        end=ev[h][0] if h<len(ev) else ev[-1][0]
        for j,(b,(B,R)) in enumerate(rights.items()):
            a=alloc[3*n*j:3*n*(j+1)]
            x,c,r=a[::3],a[1::3],a[2::3]
            assert min(a)>=0 and sum(c)<=B and sum(r)<=R
            debit=U if l>=0 and b in (0,ev[l][2]) else 0
            assert sum(x)+debit<=bank[b] and all(s<=cap for s,cap in zip(x,c))
            prev=[start]*n
            for i in range(l+1,h):
                t,w,lane=ev[i]
                if b not in (0,lane):continue
                x[w]=min(c[w],x[w]+(t-prev[w])*r[w])-U
                assert x[w]>=0,(p,l,h,i,w,b,x[w])
                prev[w]=t
            bank[b]=sum(min(c[w],x[w]+(end-prev[w])*r[w])for w in range(n))
    assert at==len(ev)
    return len(rows)-1
def prefix_costs(n,rights,ev,selected):
    # Evaluate weighted prefix demands at a predetermined grid of prices.
    # Compute in integer micro-permits with terms rounded DOWN. No event
    # has more than 60,000 ms or 400,000 legitimate offers in these traces.
    import numpy as np
    T=np.array(list(range(1,41))+[50,60,75,100,125,150,175,200,250,500,1000,2500,5000,10000,20000,40000,60000],
               dtype=np.int64)
    M=10**6
    assert len(ev)<=400000 and (not ev or ev[-1][1]<=60000)
    endpoints=sorted(selected)
    assert endpoints and endpoints[-1]<=len(ev)
    costs={}
    for b,(cap,rate) in rights.items():
        scores=np.zeros((len(endpoints),len(T)),dtype=np.int64)
        for w in range(n):
            xs=[(j,e[1])for j,e in enumerate(ev[:endpoints[-1]]) if e[2]==w and b in (0,e[3])]
            if not xs:continue
            x,t=map(np.asarray,zip(*xs))
            cumulative=np.arange(1,len(xs)+1,dtype=np.int64)*M
            y=cumulative[:,None]*np.minimum(t[:,None],T)//np.maximum(1,t[:,None])
            y[t==0]=cumulative[t==0,None]
            peaks=np.maximum.accumulate(y,axis=0)
            idx=np.searchsorted(x,endpoints)
            scores[idx>0]+=peaks[idx[idx>0]-1]
        # One paid request is U exact units. Every omitted one removes at
        # most M micro-permits from its own worker's maximum.
        gap=(scores*(U//M)-T*rate).max(axis=1)
        costs[b]=np.maximum(0,(gap+U-1)//U)
    v=np.maximum(costs.get(0,0),costs.get(1,0)+costs.get(2,0))
    return dict(zip(endpoints,map(int,np.broadcast_to(v,(len(endpoints),)))))

def check(path):
    n,d,rights,ev,attempts,slow,charges,length,activity=load(path)
    se=[e for e in ev if e[4]]
    loss=len(ev)-len(se)
    arr=[e[0]for e in ev]; ti={i:t for i,t,*_ in ev}
    indexes=defaultdict(list)
    forced=[0];cnt=[0]*3;unavoidable=[0]*3
    for i,t,w,lane,ok in ev:
        for b in (0,lane):
            if b not in rights:continue
            indexes[True,b,w].append(i)
            if ok:indexes[False,b,w].append(i)
            cnt[b]+=1
            unavoidable[b]=max(unavoidable[b],cnt[b]-t*rights[b][1]//U)
        forced.append(max(unavoidable[0],unavoidable[1]+unavoidable[2]))
    assert loss>=forced[-1]
    def indices(a,z,l):
        return bisect.bisect_left(l,a),bisect.bisect_right(l,z)
    def window(b,w,k,a,z,first,last):
        if a==z==-1:return 0,0
        assert first<=a<=z<=last
        xs=indexes[k>0,b,w]
        lo,hi=indices(a,z,xs)
        assert hi>lo and xs[lo]==a and xs[hi-1]==z
        return ti[z]-ti[a],hi-lo
    def witness(row):
        k,first,last,b,d,*v=row
        assert len(v)==n*4 and first<=last and b in rights and d>=0
        lhs=0
        for w in range(n):
            a,z,c,e=v[4*w:4*w+4]
            dl,yl=window(b,w,k,a,z,first,last)
            dr,yr=window(b,w,k,c,e,first,last)
            if dl==dr:
                assert dl<=d and yl==yr
                lhs+=yl
            else:
                assert dl<=d<=dr
                lhs+=Q((dr-d)*yl+(d-dl)*yr,dr-dl)
        B,R=rights[b]
        assert lhs*U>B+n*1000+d*R+max(0,k-1)*U
    def primal(row):
        l,h,b=map(int,row[:3]); B,R=rights[b]
        rat=list(map(Q,row[3:]))
        assert len(rat)==2*n and min(rat)>=0
        assert sum(rat[::2])*U<=B+n*1000 and sum(rat[1::2])*U<=R
        for w,(c,r) in enumerate(zip(rat[::2],rat[1::2])):
            q=math.lcm(c.denominator,r.denominator)
            cap=x=int(c*q);rate=int(r*q);prev=0
            xs=indexes[False,b,w];lo,hi=indices(l,h,xs)
            for j in range(lo,hi):
                t=ti[xs[j]]
                x=min(cap,x+(t-prev)*rate)-q
                assert x>=0
                prev=t
        return l,h,b
    pos=length-1;total=0;best=0;blockcount={};pr=set();required=set();previous=-2;witnesses=0
    candidates=[(0,1,len(ev))];fixed_end=length
    for line in (root/'cert'/(path.stem+'.txt')).read_text().splitlines():
        code,*row=line.split()
        if code=='P':
            pr.add(primal(row));continue
        row=list(map(int,row))
        if code=='R':
            k,nb,bound=row
            assert nb==total and bound==best and k>previous
            previous=k
            if k==0 and pos<length:
                required.update((pos,length-1,b)for b in rights)
            blockcount[k]=best
            total=best=0;pos=0 if k<0 else length-1
            continue
        assert code=='W'
        witness(row);witnesses+=1
        k,l,h,b,width=row[:5];total+=1
        lo,hi=indices(l,h,attempts)
        if k<0:
            assert h==pos and hi>lo
            best=total
            fixed_end=l
            pos=l-1
        elif not k:
            assert l==pos and hi>lo,(path,l,h)
            if l<h:required.update((l,h-1,b)for b in rights)
            pos=h+1;best=total
        else:
            assert h==pos
            pos=l-1
            z=bisect.bisect_left(arr,l)
            candidates.append((total,k,z))
            best=max(best,total-(loss-forced[z])//k)
            if hi==lo:
                _,end=indices(l,h,arr)
                assert sum(not e[4] for e in ev[z:end])>=k
    assert total==0 and required==pr and 0 in blockcount and 1 in blockcount
    upper=validate_schedule(path,rights,n,se)
    oldval=old(n,d,rights,se);fixed=blockcount[0];flex=max(v for k,v in blockcount.items() if k>0)
    assert fixed==blockcount[-1]
    z=bisect.bisect_left([e[0] for e in se],fixed_end)
    extra=int(prefix_costs(n,rights,se,{z})[z]>0)
    if extra:assert attempts[0]<fixed_end
    strict=fixed+extra
    prefix=prefix_costs(n,rights,ev,{z for _,_,z in candidates})
    count=flex
    for m,k,z in candidates:
        # Either the prefix coordinated or its losses are at least H.
        F=forced[z];H=max(F,prefix[z])
        communicating=1+max(0,m-(loss-F)//k)
        silent=max(0,m-(loss-H)//k) if H<=loss else communicating
        count=max(count,min(communicating,silent))
        end=ev[z][0] if z<len(ev) else length
        if not attempts or attempts[0]>=end:assert sum(not e[4]for e in ev[:z])>=H
    assert oldval<=fixed<=strict<=len(attempts) and count<=strict<=upper,(path,oldval,fixed,count,strict,upper,len(attempts))
    return [path.parents[1].name,path.stem.split('-')[0],path.stem,n,d,len(rights),length,activity,len(ev),len(se),charges,len(attempts),slow,oldval,fixed,strict,blockcount[1],flex,count,upper,witnesses,len(pr)]
if __name__=='__main__':
    files=sorted(root.glob('*/traces/*.bin'))
    assert len(files)==578
    with ProcessPoolExecutor(6) as pool:
        results=list(pool.map(check,files,chunksize=3))
    header='matrix path trace workers period_ms budgets offered escrow_offered legit admitted all_admitted attempts slow prior reset_fixed fixed simple_count window_count count feasible certificates partitions'.split()
    with (root/'bounds.csv').open('w')as f:
        out=csv.writer(f);out.writerow(header);out.writerows(results)
    for path in ['standalone','integrated','shapes','traffic','rotating','placement']:
        group=[r for r in results if r[1]==path]
        print(path,len(group),dict(zip(header[6:],map(sum,zip(*(r[6:]for r in group))))))
