import io.ratebraid.core.*;
import java.util.*;
import java.util.concurrent.*;

/** One JVM per block. Every offered index has a fixed scheduled time and one disposition. */
public final class ScheduledTrial {
    static final int N=Integer.getInteger("n",100_000_000), SIZE=Integer.getInteger("offers",4_000_000);
    static final int FORK=Integer.getInteger("fork",0), WIDTH=32, CAP=32;
    // Second experiment crosses expiry, audit scope and floor. Same mailbox throughout.
    static final boolean CROSS=Boolean.getBoolean("cross");
    static final long TTL=CROSS?50_000:20_000;
    static final long[] offeredAt=CROSS?new long[SIZE]:null;
    static final String[] ARMS=CROSS?
        new String[]{"global0","global10","local0","local10","global0cut","global10cut","local0cut","local10cut"}:
        new String[] {"uncut","fixed","none","quality","proof","pressure","purge","combined"};
    static final int[] ORDER={0,1,7,2,6,3,5,4};
    static final String[] TYPES={"bot","open","verified"};
    static final String[] STATUS={"sourceLate","noCredit","pressure","full","ownerLate","service","key","debt",
                                   "reserve","onTime","lateGrant","onTimeTicket","lateTicket"};
    static final long[] trace=new long[SIZE];
    static final byte[] route=new byte[SIZE];
    static final Worker[] boxes=new Worker[2];
    static final Thread[] threads=new Thread[2];
    static final CyclicBarrier sync=new CyclicBarrier(3);
    static OwnedAdmission ledger;
    static long begin,sourceNs,elapsed,origin;
    static volatile boolean sent;
    static int arm,position;
    static int type(int i){return i%500<400?0:i%500<415?1:2;}
    static final class Samples {
        final long[] values;
        int n;
        Samples(int capacity){values=new long[capacity];}
        void add(long ns){if(ns<0)throw new AssertionError("clock");values[n++]=ns;}
        long p99(){
            if(n==0)return -1;
            Arrays.sort(values,0,n);
            return values[(int)Math.ceil(.99*n)-1];
        }
    }
    static class Worker implements SurvivalAdmission.Authority {
        final int owner;
        final OwnerMailbox.Batch batch=new OwnerMailbox.Batch(WIDTH);
        final long[] lost=new long[CAP],keys=new long[WIDTH];
        final byte[] results=new byte[WIDTH];
        final int[] ids=new int[WIDTH];
        final SurvivalAdmission.Ticket[] tickets=new SurvivalAdmission.Ticket[WIDTH];
        final OutcomeAudit.Sample[] pending=new OutcomeAudit.Sample[WIDTH];
        final int[][] dispositions=new int[3][STATUS.length];
        final Samples[] latency={new Samples(200000),new Samples(200000),new Samples(200000)};
        final Samples queue=new Samples(SIZE/32+1000),lag=new Samples(SIZE/32+1000);
        final Samples residence=CROSS?new Samples(SIZE/32+1000):null;
        final int[] offered=new int[3],within=new int[3];
        int size,waiting,opening,paid,labels,changes,priority,selectedFloor,retries;
        long issuing,cut;
        boolean forecast,adaptive,purge;
        SurvivalAdmission gate;
        OutcomeAudit audit;
        OwnerMailbox box;
        Worker(int owner){this.owner=owner;}
        void reset(){
            forecast=!CROSS && (arm==4||arm==5||arm==7);
            adaptive=!CROSS && (arm==5||arm==6||arm==7);
            purge=!CROSS && (arm==6||arm==7);
            if(CROSS)residence.n=0;
            box=new OwnerMailbox(Thread.currentThread(),threads[owner],CAP,(CROSS?arm<4:arm==0)?Long.MAX_VALUE:TTL,
                    new OwnerMailbox.Limits(forecast,adaptive?2:0));
            for(int[] row:dispositions)Arrays.fill(row,0);
            Arrays.fill(offered,0);Arrays.fill(within,0);
            for(var a:latency)a.n=0;
            queue.n=lag.n=labels=changes=priority=selectedFloor=retries=0;
        }
        void setup(){
            int live=opening+paid,slots=Scale.slots/2;
            // Reserve independent headroom per epoch. Transfer every existing grant conservatively.
            int a=61_000,b=10_000;
            var ordinary=new SurvivalAdmission.Lane(45,1_000_000,
                new DebtPlan(live+a,Scale.period,2_000_000_000L,new DebtPlan.Cohort(live,Scale.period)));
            var fresh=new SurvivalAdmission.Lane(5,1_000_000,new DebtPlan(b,Scale.period,2_000_000_000L));
            var p=new SurvivalAdmission.Policy(slots,slots-live-a-b,ordinary,fresh,85,WIDTH,64,1_000_000,500_000_000L);
            audit=new OutcomeAudit(128,20000,s->pending[waiting++]=s,new SplittableRandom(3000+FORK*10+owner));
            var random=new SplittableRandom(5000+FORK*10+owner);
            if(CROSS){
                boolean global=(arm&2)==0;
                gate=new SurvivalAdmission(p,this,(key,time)->ledger.checkNanos(key,time-origin),begin,random,
                    (arm&1)*10,global?null:audit);
                if(global)globalReport(begin);
            }else if(arm<=2)gate=new SurvivalAdmission(p,this,(key,time)->ledger.checkNanos(key,time-origin),begin,random,arm==2?0:10,audit);
            else gate=SurvivalAdmission.adaptive(p,this,(key,time)->ledger.checkNanos(key,time-origin),begin,random,15,audit);
            box.bind(gate);
            cut=begin+100_000_000L;
        }
        void globalReport(long now){
            gate.update(new SurvivalAdmission.Audit(now,1700,1700,30,830),now);
        }
        int rank(long k){
            for(int j=0;j<size;j++)if(keys[j]==k)return ids[j]%500;
            throw new AssertionError("principal");
        }
        public boolean verified(long k,long t){return rank(k)>=415;}
        public boolean eligibleNewcomer(long k,long t){return k==issuing;}
        void send(int i,long now,long due){
            int type=type(i);
            offered[type]++;
            if(now-due<TTL)within[type]++;
            if((Scale.mix(i+0x998877L)&63)==0)lag.add(now-due);
            if(CROSS && (Scale.mix(i+0x445566L)&63)==0)offeredAt[i]=now;
            var result=box.submit(i,trace[i],due,now);
            switch(result){
                case QUEUED: break;
                case EXPIRED: dispositions[type][0]++;break;
                case NO_CREDIT: dispositions[type][1]++;break;
                case PRESSURE: dispositions[type][2]++;break;
                case FULL: dispositions[type][3]++;break;
            }
        }
        void observe(int i,long start){
            if((Scale.mix(i+0x445566L)&63)==0){
                queue.add(start-(begin+500L*i));
                if(CROSS)residence.add(start-offeredAt[i]);
            }
        }
        void drain(){
            if(!box.ready()){Thread.onSpinWait();return;}
            long start=System.nanoTime();
            if(purge){
                int discarded=box.purgeExpired(lost,start);
                for(int j=0;j<discarded;j++){
                    int i=(int)lost[j];dispositions[type(i)][4]++;observe(i,start);
                }
                // A new publication can occur while the old prefix is being purged.
                if(!box.ready())return;
                start=System.nanoTime();
            }
            int n=box.drain(batch,start);
            size=0;
            for(int j=0;j<n;j++){
                int i=(int)batch.ids[j];
                if(batch.expired(j)){dispositions[type(i)][4]++;continue;}
                ids[size]=i;keys[size++]=batch.keys[j];
            }
            if(start>=cut){
                if(CROSS && (arm&2)==0)globalReport(start);
                else{
                    var r=gate.closeAudit(start);
                    if(r.overflow()||r.missing()!=0)throw new AssertionError("audit");
                }
                changes++;
                selectedFloor+=gate.openFloorPercent(start);
                if(gate.state(start).prioritizingVerified())priority++;
                cut=start+100_000_000;
            }
            for(int j=0;j<size;j++){
                int r=ids[j]%500;tickets[j]=null;
                if(r<415 && Long.remainderUnsigned(Scale.mix(keys[j]+17803),100)<(r>=400?80:1)){
                    issuing=keys[j];tickets[j]=gate.issue(issuing,start);
                }
            }
            int ok=size==0?0:gate.admit(keys,tickets,results,size,start);
            if(forecast||adaptive)box.completed(start,System.nanoTime()-start,n);
            long end=System.nanoTime();
            paid+=ok;
            for(int j=0;j<waiting;j++)
                if(!audit.resolve(pending[j],rank(pending[j].principal())>=400))throw new AssertionError();
            labels+=waiting;waiting=0;
            // Every sampled queued offer, including later expiry, contributes an age.
            for(int j=0;j<n;j++)observe((int)batch.ids[j],start);
            int grants=0;
            for(int j=0;j<size;j++){
                int i=ids[j],c=type(i),code;
                switch(results[j]){
                    case ReadyAdmission.SERVICE_LIMIT:code=5;break;
                    case ReadyAdmission.KEY_LIMIT:code=6;break;
                    case SurvivalAdmission.DEBT_LIMIT:code=7;break;
                    case SurvivalAdmission.RESERVED:code=8;break;
                    case ReadyAdmission.GRANTED:
                        long elapsed=end-(begin+i*500L);
                        latency[c].add(elapsed);grants++;
                        code=(elapsed<TTL?9:10)+(tickets[j]==null?0:2);
                        if((Scale.mix(i+7234)&63)==0){
                            if(ledger.checkNanos(keys[j],start-origin)==0)throw new AssertionError("repeat");
                            retries++;
                        }
                        break;
                    default:throw new AssertionError("unexpected status");
                }
                dispositions[c][code]++;
            }
            if(grants!=ok)throw new AssertionError();
        }
        void report(){
            long q=queue.p99(),l=lag.p99();
            long local=CROSS?residence.p99():-1;
            for(int c=0;c<3;c++){
                if(Arrays.stream(dispositions[c]).sum()!=offered[c])throw new AssertionError("disposition");
                System.out.print(FORK+","+position+","+ARMS[arm]+","+owner+","+TYPES[c]+","+offered[c]+","+within[c]);
                for(int v:dispositions[c])System.out.print(","+v);
                if(CROSS)System.out.print(","+local);
                System.out.printf(",%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",
                        latency[c].p99(),q,l,labels,changes,priority,selectedFloor,retries,sourceNs,elapsed);
            }
        }
        void run()throws Exception{
            for(int i=0;i<N;i++){
                long k=Scale.key(i);
                if(ledger.ownerIndex(k)==owner){
                    if(ledger.checkNanos(k,0)!=0)throw new AssertionError("fill");
                    opening++;
                }
            }
            sync.await();
            for(int block=-1;block<8;block++){
                sync.await();
                setup();
                sync.await();
                while(!sent || box.ready())drain();
                sync.await();
            }
        }
    }
    public static void main(String[] args)throws Exception{
        Scale.configure(N,86400);
        System.out.println("fork,pos,arm,owner,group,offered,arrivedInTime,"+String.join(",",STATUS)+(CROSS?",residence99":"")+
                ",grant99,queueAge99,generator99,labels,reports,priority,floorSum,retries,senderNs,drainedNs");
        for(int i=0;i<2;i++){
            Worker w=boxes[i]=new Worker(i);
            threads[i]=new Thread(()->{try{w.run();}catch(Throwable t){t.printStackTrace();System.exit(2);}});
        }
        ledger=new OwnedAdmission(Scale.policy,Scale.slots,OwnedAdmission.Layout.BLOCKED,threads);
        for(var t:threads)t.start();
        int next=N;
        sync.await();
        origin=System.nanoTime();
        for(position=-1;position<8;position++){
            arm=position<0?7:(ORDER[position]+FORK)%8;
            int count=position<0?SIZE/2:SIZE;
            for(int i=0;i<count;i++){
                long k;int owner;
                do{k=Scale.key(next++);owner=ledger.ownerIndex(k);}while(i%500<400 && owner!=0);
                trace[i]=k;route[i]=(byte)owner;
            }
            for(var b:boxes)b.reset();
            sent=false;
            begin=System.nanoTime()+50_000_000L;
            sync.await();
            sync.await();
            for(int i=0;i<count;i++){
                long now,due=begin+i*500L;
                while((now=System.nanoTime())-due<0)Thread.onSpinWait();
                boxes[route[i]].send(i,now,due);
            }
            sourceNs=System.nanoTime()-begin;
            sent=true;sync.await();
            elapsed=System.nanoTime()-begin;
            if(position>=0)for(var b:boxes)b.report();
        }
        for(var t:threads)t.join();
    }
}
