"""Finite protocol model. Two owners, two possible plan writers, two epochs.
A tuple holds tick, online flag, immutable record, issued messages, active rates.
Rate 1 is indivisible. A plan may give it to either owner. No wall-clock drift.
"""
from collections import deque
def explore(fault):
    # Four ticks, two ticks per epoch. Benign retries are stuttering transitions.
    init=(0,True,-1,(),(-1,-1))
    traces={init:()}
    q=deque([init])
    count=0
    while q:
        state=q.popleft()
        t,up,plan,msg,active=state
        e=t//2
        if sum(v>=0 and v%2==i and (v//2==e or fault=='sticky') for i,v in enumerate(active))>1:
            return len(traces),count,traces[state]
        actions=[("toggle", (t,not up,(-1 if up and fault=='lost_record' else plan),msg,active))]
        if t<3:
            actions.append(("tick",(t+1,up,(plan if t%2==0 else -1),msg,active)))
        if up and (plan<0 or fault=='overwrite'):
            for recipient in (0,1):
                v=e*2+recipient
                actions.append((f"issue {v}",(t,up,v,tuple(sorted(set(msg+(v,)))),active)))
        for v in msg:
            for i in (0,1):
                if v//2==e and active[i]//2<e:
                    new=list(active);new[i]=v
                    actions.append((f"deliver {v} to {i}",(t,up,plan,msg,tuple(new))))
        for label,s in actions:
            count+=1
            if s not in traces:
                q.append(s);traces[s]=traces[state]+(label,)
    return len(traces),count,None
if not __debug__:raise SystemExit("assertions required")
for fault in ('none','overwrite','sticky','lost_record'):
    n,c,w=explore(fault)
    print(fault,n,c,w)
    assert (w is None)==(fault=='none')

