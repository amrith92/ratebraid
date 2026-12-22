from server import *
import random
if not __debug__:raise SystemExit("assertions required")
with Server() as s:
    c=s.c
    def plan(e,era,*weights):
        return c('EVALSHA',s.plan,1,'plan',era,e,'a','b','c','d',*weights)
    assert plan(0,'g',*[0]*12)==-1
    c('HSET','plan','era','g','epoch',-1)
    rng=random.Random(22)
    for e in range(1000):
        v=[rng.randrange(1_000_001) for _ in range(12)]
        assert plan(e,'g',*v)==1 and plan(e,'g',*[0]*12)==0
        assert plan(e+1,'x',*v)==-1
        for j in range(4):
            got=c('HGET','plan','owner'+str(j+1)).decode().split()
            assert got[:3]==['g',str(e),'abcd'[j]]
            assert list(map(int,got[3:]))==[r*(v[4*k+j]+1)//(sum(v[4*k:4*k+4])+4) for k,r in enumerate([12000,8000,8000])]
    c('HSET','ledger','era','g')
    bal=[60000,40000,40000]+[50000]*4
    rate=[12000,8000,8000]+[10000]*4
    caps=bal.copy()
    due={}
    def op(t,k,w):return ('EVALSHA',s.sha,1,'ledger',t,k.to_bytes(8,'big'),k%4,w,'g',100)
    tested=0
    for tick in range(100):
        bal=[min(b+r,m) for b,r,m in zip(bal,rate,caps)]
        sends=[];expected=[]
        for j in range(250 if tick else 1600):
            k=rng.randrange(1,100000)
            if not tick:k=k//4*4+4
            w=rng.randrange(2)
            active=(0,1+w,3+k%4)
            ok=due.get(k,0)<=tick and all(bal[i]>=100 for i in active)
            if ok:
                due[k]=tick+100
                for i in active:bal[i]-=100
            sends.append(encode(*op(tick,k,w)))
            expected.append(int(ok))
        c.sock.sendall(b''.join(sends))
        for value in expected:assert c.read()==value
        tested+=len(expected)
    print("1000 allocation plans and",tested,"Redis decisions matched")
    # A client disappears after sending. A separate observer confirms the write.
    lost=Client(s.port)
    order=op(1000,499999,0)
    lost.sock.sendall(encode(*order))
    for _ in range(100):
        if c('HEXISTS','ledger',order[5]):break
        time.sleep(.001)
    assert c('HEXISTS','ledger',order[5])==1
    lost.close()
    before=c("HMGET","ledger","S","W0","T3")
    assert c(*order)==0 and before==c("HMGET","ledger","S","W0","T3")
    s.stop(False);s.start()
    assert s.c(*order)==-1
    s.c('HSET','ledger','era','g')
    assert s.c(*order)==1
    print("Lost reply charged once. Empty restart fenced. Unsafe manual reinitialisation let the duplicate through.")
