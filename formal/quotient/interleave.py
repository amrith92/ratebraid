"""Finite product of staged publication and a two-class transaction.

Ranks are two keys then two class roots. One earned quantum on the full
right root can retire one quantum of left debt. A transaction can spend
one key and the chosen root. Two transactions use the class pair. The
other two touch one key and one root and can release the root first.
Compare every linearization with an abstract all-or-nothing history and
check that no other holder can see an unpublished write.
"""
from collections import deque
from itertools import product

# (selected key, selected class root, both class locks)
PLAN=((0,2,True),(1,3,True),(0,2,False),(1,3,False))
def check(initial,mutation='none'):
    orders=[(k,2,3) if pair else (k,r) for k,r,pair in PLAN]
    if mutation=='inverted':
        orders[1]=(1,3,2)
    # pc: 0..len(order) locks taken, 4 pending key write, 5 done
    start=((0,)*4,initial,initial,False,0)
    seen={start}
    todo=deque([start])
    edges=0
    while todo:
        pc,phys,abstract,earned,wins=todo.popleft()
        locks=set()
        for i,stage in enumerate(pc):
            if stage==4:locks.add(PLAN[i][0])
            elif stage<4:locks.update(orders[i][:stage])
        for r in range(4):
            if phys[r]!=abstract[r] and r not in locks:
                return 'unprotected difference',len(seen),edges
        if sum(abstract)+2*wins>sum(initial)+int(earned) or min(abstract)<0:
            return 'capacity violation',len(seen),edges
        enabled=False
        for i,(k,r,pair) in enumerate(PLAN):
            stage=pc[i]
            if stage==5: continue
            state=list(pc)
            p=list(phys)
            a=list(abstract)
            e=earned
            w=wins
            if stage==4:
                p[k]-=1
                state[i]=5
            elif stage<len(orders[i]):
                target=orders[i][stage]
                if target in locks:continue
                if p[target]!=a[target]:return 'stale read',len(seen),edges
                state[i]+=1
            else:
                if pair and not earned:
                    # One fresh right-class quantum. Either fill the right
                    # class or pass only the excess into the left one.
                    a[2],a[3]=min(1,a[2]+a[3]),1
                    p[2],p[3]=min(1,p[2]+p[3]),1
                    e=True
                elif pair and mutation=='replay':
                    p[2]=min(1,p[2]+p[3])
                if (a[k]>0 and a[r]>0)!=(p[k]>0 and p[r]>0):
                    return 'inconsistent grant',len(seen),edges
                state[i]=5
                if a[k]>0 and a[r]>0:
                    a[r]-=1
                    a[k]-=1
                    p[r]-=1
                    w+=1
                    if pair:p[k]-=1
                    elif mutation!='early':state[i]=4
                elif mutation=='partial' and pair and p[r]>0:
                    p[r]-=1
            enabled=True
            edges+=1
            nxt=(tuple(state),tuple(p),tuple(a),e,w)
            if nxt not in seen:
                todo.append(nxt)
                seen.add(nxt)
        if not enabled and pc!=(5,)*4:
            return 'deadlock',len(seen),edges
    return 'passed',len(seen),edges
if __name__=='__main__':
    for fault in ('none','inverted','partial','replay','early'):
        counts={}
        n=t=0
        for initial in product([0,1],repeat=4):
            what,s,e=check(initial,fault)
            counts[what]=counts.get(what,0)+1
            n+=s;t+=e
        print(fault,n,t,counts)
        assert (counts.get('passed',0)==16)==(fault=='none')
