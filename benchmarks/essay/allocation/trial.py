"""Four processes, one ordered dispatcher, loopback Redis. Run after the checks."""
from server import *
import sys, json, struct, gzip, uuid, csv, math
if not __debug__:raise SystemExit("assertions required")
ROOT=Path(os.getenv('RESULTS','raw'));ROOT.mkdir(exist_ok=True)
mono=time.monotonic_ns
class JVM:
    def __init__(self,server,mode,i,start,era,memory=False):
        self.boot=uuid.uuid4().hex
        w=Path(os.environ['WORK'])
        opts=['-XX:ActiveProcessorCount=1','-XX:+UseSerialGC','-Xms64m','-Xmx256m','-javaagent:'+str(w/'size.jar')]
        opts+=['--add-opens=java.base/java.'+x+'=ALL-UNNAMED' for x in
               'lang lang.ref util util.concurrent util.concurrent.atomic util.concurrent.locks time lang.invoke math io security'.split()]
        self.p=subprocess.Popen(['taskset','-c',str(1+i),'java']+opts+['-cp',str(w/'bin')+':'+os.environ['CORE_CP'],
              'Worker',mode,str(i),str(server.port),era,self.boot,server.sha,str(start),'memory' if memory else 'trace'],
              stdin=subprocess.PIPE,stdout=subprocess.PIPE)
    def send(self,cmd):
        self.p.stdin.write((cmd+'\n').encode());self.p.stdin.flush()
    def read(self,n):
        data=self.p.stdout.read(n)
        if len(data)!=n:raise RuntimeError('owner failed')
        return data
    def size(self,cmd=None):
        if cmd:self.send(cmd)
        return struct.unpack('>q',self.read(8))[0]
    def link(self,up):
        self.send('link up' if up else 'link down')
        assert self.read(4)==b'\0\0\0\1'
    def close(self,kill=False):
        if self.p.poll() is None:
            if kill:self.p.kill()
            else:self.send('exit')
            self.p.wait(10)
            assert self.p.returncode==(-9 if kill else 0)
def setup(s):
    era=uuid.uuid4().hex
    for key in ['warm','ledger','plan']:s.c('HSET',key,'era',era,'epoch',-1)
    return era
def amount(case,t,i):
    if case=='light':return (10,0)
    if case=='traffic' and 100<=t<400:
        hot=0 if t<250 else 1
        return (130,1) if i==hot else (10,0)
    return (40,0)
def use(c,k):
    return c('MEMORY','USAGE',k,'SAMPLES',0) or 0
def trial(mode,case,seed):
    path=ROOT/(case+'-'+mode+'-'+str(seed))
    assert not path.with_suffix('.json').exists()
    with Server() as s:
        era=setup(s);peers=[]
        try:
            for i in range(4):peers.append(JVM(s,mode,i,0,era))
            base=[p.size() for p in peers]
            online=True
            if mode!='fixed':
                for p in peers:p.link(True)
            if mode in ('redis','pipe'):
                for t in range(-100,-1):
                    for p in peers:p.send(f"{t} 40 {seed} 0")
                    for p in peers:p.read(40*17)
            s.c('DEL','warm')
            duration=500 if case=='traffic' else 350
            counts=[0]*12;weights=counts.copy()
            timings=[];allocation=[];events=[];records=bytearray()
            origin=mono()+100_000_000
            for tick in range(duration):
                target=origin+tick*10_000_000
                delay=(target-mono())/1e9
                if delay>0:time.sleep(delay)
                if tick%50==0:
                    weights=counts;counts=[0]*12
                if case=='outage' and tick in (62,125):
                    t=mono()
                    if mode!='fixed':
                        for p in peers:p.link(False)
                    s.stop(True);online=False
                    try:
                        probe=Client(s.port);probe.close();raise AssertionError('still up')
                    except ConnectionRefusedError:pass
                    events.append([tick,'down',(mono()-t)//1000])
                if case=='outage' and tick in (80,210):
                    t=mono()
                    s.start();online=True
                    if mode!='fixed':
                        for p in peers:p.link(True)
                    events.append([tick,'up',(mono()-t)//1000])
                if case=='crash' and tick==125:
                    t=mono();peers[0].close(True);peers[0]=None
                    events.append([tick,'kill',(mono()-t)//1000])
                if case=='crash' and tick==(126 if mode in ('redis','pipe') else 225):
                    t=mono()
                    peers[0]=JVM(s,mode,0,tick,era)
                    peers[0].size()
                    if mode!='fixed':peers[0].link(True)
                    events.append([tick,'restart',(mono()-t)//1000])
                if mode=='lease' and online and (tick%50==0 or (case=='outage' and tick==210)):
                    begin=mono()
                    boots=[p.boot if p else 'retired' for p in peers]
                    result=s.c('EVALSHA',s.plan,1,'plan',era,tick//50,*boots,*weights)
                    assert result==1
                    publish=mono()-begin
                    for p in peers:
                        if p:p.send(f'grant {tick}')
                    receipts=[p.size() if p else None for p in peers]
                    assert all(v is None or v>0 for v in receipts)
                    timings.append([tick,publish,mono()-begin,receipts])
                    rows=[list(map(int,s.c('HGET','plan','owner'+str(i+1)).split()[3:])) for i in range(4)]
                    allocation.append([tick,weights,rows])
                for i,p in enumerate(peers):
                    n,bias=amount(case,tick,i)
                    if p:p.send(f'{tick} {n} {seed} {bias}')
                    counts[i]+=n
                    one=n//4 if bias else n//2
                    counts[4+i]+=n-one;counts[8+i]+=one
                for i,p in enumerate(peers):
                    n=amount(case,tick,i)[0]
                    if not p:
                        records.extend(struct.pack('>bQQ',-1,0,0)*n)
                        continue
                    for status,ns,end in struct.iter_unpack('>bqq',p.read(17*n)):
                        assert status in (-1,0,1) and 0<=ns<=end-target<2**63, (status,ns,end-target)
                        records.extend(struct.pack('>bQQ',status,ns,end-target))
            elapsed=mono()-origin
            final=[p.size('size') for p in peers]
            data=dict(mode=mode,case=case,seed=seed,duration=duration,initial=base,final=final,
                ledger=use(s.c,'ledger') if mode in ('redis','pipe') else 0,coordinator=use(s.c,'plan') if mode=='lease' else 0,
                elapsed=elapsed,timings=timings,events=events,allocation=allocation)
            with gzip.open(path.with_suffix('.bin.gz'),'wb',compresslevel=3) as f:f.write(records)
            path.with_suffix('.json').write_text(json.dumps(data))
            print(path,'elapsed',round(elapsed/1e9,3),events,flush=True)
        finally:
            for p in peers:
                if p and p.p.poll() is None:p.close()
if __name__=='__main__':
    for seed in map(int,sys.argv[1:]):
        orders=['redis','fixed','lease']
        for case in ['traffic','outage','crash']:
            for j in range(3):
                trial(orders[(seed+j)%3],case,seed)

