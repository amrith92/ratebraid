import io.ratebraid.core.*;
import java.util.*;
import java.util.concurrent.*;

/** Same scheduled offers and owner skew as QueueTrial, with grant-only tails and loss accounting. */
public final class LatencyTrial {
    static final int WIDTH=32, COUNT=Integer.getInteger("count",20_000_000), STAGES=Integer.getInteger("stages",7);
    static final String mode=System.getProperty("mode","bounded");
    static final boolean legacy=mode.equals("control"), sampled=!legacy;
    static final int cap=Integer.getInteger("cap",legacy?256:32);
    static final long ttl=Long.getLong("age",50_000L);
    static final int floor=Integer.getInteger("floor",10);
    static final Thread[] threads=new Thread[2];
    static final Box[] boxes=new Box[2];
    static final CyclicBarrier sync=new CyclicBarrier(3);
    static volatile boolean sent;
    static long origin,begin;
    static OwnedAdmission ledger;
    static int next;
    static final class Box implements SurvivalAdmission.Authority {
        final int id;
        final OwnerMailbox mail;
        final OwnerMailbox.Batch batch=new OwnerMailbox.Batch(WIDTH);
        final long[] oldKey=new long[cap],oldTime=new long[cap];
        final int[] oldId=new int[cap];
        volatile int head,tail;
        final long[] keys=new long[WIDTH];
        final int[] ids=new int[WIDTH];
        final byte[] result=new byte[WIDTH];
        final SurvivalAdmission.Ticket[] tickets=new SurvivalAdmission.Ticket[WIDTH];
        final OutcomeAudit.Sample[] pending=new OutcomeAudit.Sample[WIDTH];
        final long[] queue=new long[COUNT/32+2048],local=queue.clone(),scheduled=queue.clone(),grant=queue.clone();
        final long[] goodGrant=queue.clone(),goodSchedule=queue.clone();
        int offered,good,drops,dropGood,processed,expired,expiredGood,admitted,vg,og,passGood,passBad,refused;
        int size,waiting,samples,success,honest,snapshots,priority,retries,batches,labels;
        long issuing,cutoff;
        SurvivalAdmission gate;
        OutcomeAudit audit;
        Box(int id){
            this.id=id;
            mail=new OwnerMailbox(Thread.currentThread(),threads[id],cap,ttl);
        }
        void init(int live){
            var a=new SurvivalAdmission.Lane(45,1_000_000,
                new DebtPlan(52150000,Scale.period,71_000_000_000L,new DebtPlan.Cohort(live,Scale.period)));
            var b=new SurvivalAdmission.Lane(5,1_000_000,new DebtPlan(350000,Scale.period,71_000_000_000L));
            var p=new SurvivalAdmission.Policy(52500000,0,a,b,85,WIDTH,64,1_000_000,sampled?5_000_000_000L:120_000_000_000L);
            if(sampled)audit=new OutcomeAudit(256,20000,s->pending[waiting++]=s,new SplittableRandom(911+id));
            gate=new SurvivalAdmission(p,this,ledger::checkNanos,0,new SplittableRandom(17+id),sampled?floor:0,audit);
            if(!sampled)gate.update(new SurvivalAdmission.Audit(0,1700,1700,30,830),0);
            cutoff=1_000_000_000L;
        }
        public boolean verified(long k,long now){return rank(k)>=415;}
        public boolean eligibleNewcomer(long k,long now){return issuing==k;}
        int rank(long key){
            for(int j=0;j<size;j++)if(keys[j]==key)return ids[j]%500;
            throw new AssertionError();
        }
        void reset(){
            offered=good=drops=dropGood=processed=expired=expiredGood=admitted=vg=og=passGood=passBad=refused=0;
            samples=success=honest=snapshots=priority=retries=batches=labels=0;
        }
        void offer(int i,long key,long now){
            offered++;
            if(i%500>=400)good++;
            if(legacy){
                int p=tail;
                if(p-head<cap){
                    int pos=p&(cap-1);
                    oldKey[pos]=key;oldId[pos]=i;oldTime[pos]=now;
                    tail=p+1;
                    return;
                }
            } else if(mail.offer(i,key,now))return;
            drops++;
            if(i%500>=400)dropGood++;
        }
        boolean ready(){return legacy?tail!=head:mail.ready();}
        void drain(){
            if(!ready()){Thread.onSpinWait();return;}
            long start=System.nanoTime(),now=start-origin;
            int p=head,n=legacy?Math.min(tail-p,WIDTH):mail.drain(batch,start);
            size=0;
            int stale=0;
            for(int j=0;j<n;j++){
                int ix=(p+j)&(cap-1);
                int i=legacy?oldId[ix]:(int)batch.ids[j];
                if(!legacy && batch.expired(j)){
                    expired++;
                    if(i%500>=400)expiredGood++;
                    stale++;
                    continue;
                }
                ids[size]=i;
                keys[size++]=legacy?oldKey[ix]:batch.keys[j];
            }
            if(sampled && now>=cutoff){
                var report=gate.closeAudit(now);
                if(report.overflow()||report.missing()!=0)throw new AssertionError(report);
                cutoff=now+1_000_000_000L;
                snapshots++;
                if(gate.state(now).prioritizingVerified())priority++;
            }
            for(int j=0;j<size;j++){
                int r=ids[j]%500;
                tickets[j]=null;
                if(r<415 && Long.remainderUnsigned(Scale.mix(keys[j]+17803),100)<(r>=400?80:1)){
                    issuing=keys[j];
                    tickets[j]=gate.issue(issuing,now);
                }
            }
            int paid=size>0?gate.admit(keys,tickets,result,size,now):0;
            long end=System.nanoTime();
            // Synthetic independent truth is joined for sampled denials too, only after decisions.
            for(int j=0;j<waiting;j++)if(!audit.resolve(pending[j],rank(pending[j].principal())>=400))
                throw new AssertionError("duplicate label");
            labels+=waiting;waiting=0;
            processed+=size;batches++;
            admitted+=paid;
            int counted=0;
            for(int j=0;j<n;j++){
                int pos=(p+j)&(cap-1);
                long entered=legacy?oldTime[pos]:batch.times[j];
                int i=legacy?oldId[pos]:(int)batch.ids[j];
                // Arrival times are nondecreasing. Expiration removes only the prefix.
                int k=j-stale;
                if(k>=0 && ids[k]!=i)throw new AssertionError("order");
                boolean ok=k>=0 && result[k]==ReadyAdmission.GRANTED;
                if(ok){
                    counted++;
                    if(i%500>=415)vg++;
                    else if(i%500>=400)og++;
                    if(tickets[k]!=null){if(i%500>=400)passGood++;else passBad++;}
                }
                if(k>=0 && result[k]==ReadyAdmission.KEY_LIMIT)refused++;
                if((Scale.mix(i+0x123456L)&127)==0){
                    long due=begin+i*500L;
                    queue[samples]=start-entered;local[samples]=end-entered;scheduled[samples++]=end-due;
                    if(ok){
                        grant[success++]=end-entered;
                        if(i%500>=400){goodGrant[honest]=end-entered;goodSchedule[honest++]=end-due;}
                        if(ledger.checkNanos(keys[k],now)==0)throw new AssertionError("retry");
                        retries++;
                    }
                }
            }
            if(counted!=paid)throw new AssertionError("commit");
            if(legacy)head=p+n;
        }
        long p99(long[] a,int n){
            if(n==0)return -1;
            Arrays.sort(a,0,n);return a[(int)Math.ceil(n*.99)-1];
        }
        void report(int stage,long duration){
            if(offered!=processed+expired+drops || admitted>processed || vg+og>good-dropGood-expiredGood)
                throw new AssertionError("accounting");
            System.out.print(mode+","+stage+","+id+","+cap+","+ttl+","+(sampled?floor:0));
            for(long x:new long[]{offered,good,drops,dropGood,expired,expiredGood,processed,admitted,vg,og,passGood,
                    passBad,refused,batches,labels,snapshots,priority,samples,retries,honest,p99(queue,samples),
                    p99(local,samples),p99(scheduled,samples),p99(grant,success),p99(goodGrant,honest),
                    p99(goodSchedule,honest),duration})System.out.print(","+x);
            System.out.println();
        }
    }
    static void barrier() throws Exception{sync.await(600,TimeUnit.SECONDS);}
    static void work(int id)throws Exception{
        Box b=boxes[id];
        int live=0;
        for(int i=0;i<Scale.n;i++){
            long k=Scale.key(i);
            if(ledger.ownerIndex(k)!=id)continue;
            if(ledger.checkNanos(k,0)!=0)throw new AssertionError("fill");
            live++;
        }
        b.init(live);
        System.err.printf("owner=%d opening=%d%n",id,live);
        barrier();
        for(int stage=0;stage<STAGES;stage++){
            barrier();
            while(!sent||b.ready())b.drain();
            barrier();
        }
    }
    public static void main(String[] args)throws Exception{
        Scale.configure(100000000,86400);next=Scale.n;
        for(int i=0;i<2;i++){
            int id=i;
            threads[i]=new Thread(()->{try{work(id);}catch(Throwable t){t.printStackTrace();System.exit(2);}});
            boxes[i]=new Box(i);
        }
        ledger=new OwnedAdmission(Scale.policy,Scale.slots,OwnedAdmission.Layout.BLOCKED,threads);
        for(Thread t:threads)t.start();
        barrier();
        System.out.println("mode,stage,owner,cap,ttl,floor,offers,good,drops,dropGood,expired,expiredGood,processed,grants,verified,open,ticketGood,ticketBad,keyDenied,batches,labels,reports,priority,samples,retries,honest,queue99,local99,scheduled99,grant99,good99,goodScheduled99,ns");
        origin=System.nanoTime();
        for(int s=0;s<STAGES;s++){
            for(Box b:boxes)b.reset();
            sent=false;barrier();
            begin=System.nanoTime();
            for(int i=0;i<COUNT;i++){
                long due=begin+i*500L;
                while(System.nanoTime()-due<0)Thread.onSpinWait();
                long now=System.nanoTime(),k;
                int owner;
                do{k=Scale.key(next++);owner=ledger.ownerIndex(k);}while(i%500<400 && owner!=0);
                boxes[owner].offer(i,k,now);
            }
            sent=true;barrier();
            long ns=System.nanoTime()-begin;
            for(Box b:boxes)b.report(s,ns);
        }
        for(Thread t:threads)t.join();
    }
}
