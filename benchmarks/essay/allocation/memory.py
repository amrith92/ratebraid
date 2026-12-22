"""Size a simultaneous million. The account interval is 128 seconds. No timing."""
from trial import *
dest=ROOT/'million.json'
assert not dest.exists()
with Server() as s:
    era=setup(s)
    peers=[]
    result={}
    try:
        for i in range(4):peers.append(JVM(s,'lease',i,0,era,True))
        result['start']=[p.size() for p in peers]
        for p in peers:p.link(True)
        count=[0]*4
        for tick in range(10000):
            if tick%50==0:
                assert s.c('EVALSHA',s.plan,1,'plan',era,tick//50,*[p.boot for p in peers],*([0]*12))==1
                for p in peers:assert p.size(f'grant {tick}')>0
            for p in peers:p.send(f"{tick} 25 0 0")
            for i,p in enumerate(peers):
                count[i]+=sum(r[0] for r in struct.iter_unpack('>bqq',p.read(25*17)))
        result['final']=[p.size('size') for p in peers]
        result['live']=count
        result['plan']=use(s.c,'plan')
        assert count==[250000]*4
    finally:
        for p in peers:p.close()
    def info():
        return int(next(k.split(b':')[1] for k in s.c('INFO','memory').splitlines() if k.startswith(b'used_memory:')))
    result['base']=info()
    passed=0
    for t in range(0,10000,10):
        batch=[]
        for tick in range(t,t+10):
            for i in range(4):
                for j in range(25):
                    k=((25*tick+j+1)*4+i).to_bytes(8,'big')
                    batch.append(encode('EVALSHA',s.sha,1,'ledger',tick,k,i,(j+tick+i)&1,era,12800))
        s.c.sock.sendall(b''.join(batch))
        for _ in batch:
            assert s.c.read()==1
            passed+=1
    result['ledger']=use(s.c,'ledger')
    result['filled']=info()
    result['encoding']=s.c('OBJECT','ENCODING','ledger').decode()
    result['fields']=s.c('HLEN','ledger')
    assert result['fields']==1000009 and passed==1000000
    print(result)
    dest.write_text(json.dumps(result))
