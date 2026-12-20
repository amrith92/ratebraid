import io.ratebraid.core.*;
import java.util.*;
import java.util.concurrent.*;
import java.lang.management.*;

/** Open-loop scheduled offers, one selector and two stable owners.
 * The selector models an already authenticated principal and routes by canonical hash.
 * The bounded SPSC mailboxes and measurements are experimental. */
public final class QueueTrial {
    static final boolean SURVIVAL=Boolean.getBoolean("survival");
    static final int CAP=256, WIDTH=32;
    // 100 burst credits split between owners. Interval selected for the episode.
    static final long PERIOD=Long.getLong("servicePeriod",1000000L);
    static final boolean SOAK=Boolean.getBoolean("soak");
    static final int[] RATES=SOAK?new int[]{2000000,2000000,2000000,2000000,2000000,2000000,2000000}:new int[]{100000,500000,2000000,6000000,100000};
    static final int[] SECONDS=SOAK?new int[]{10,10,10,10,10,10,10}:new int[]{1,2,2,8,2};
    static final Thread[] threads=new Thread[2];
    static final Box[] boxes={new Box(),new Box()};
    static final CyclicBarrier sync=new CyclicBarrier(3);
    static final ThreadMXBean cpu=ManagementFactory.getThreadMXBean();
    static OwnedAdmission ledger;
    static volatile boolean sent;
    static long origin;
    static int keyId;
    static final int interval=Integer.getInteger("interval",1);
    static final int seed=Integer.getInteger("seed",16);
    static final int repeats=SOAK?1:2;
    static final class Box {
        volatile int put;
        volatile int take;
        final long[] key=new long[CAP], planned=new long[CAP], entered=new long[CAP];
        final int[] logical=new int[CAP];
        final long[] keys=new long[WIDTH];
        final boolean[] trusted=new boolean[WIDTH];
        final byte[] result=new byte[WIDTH];
        SurvivalTrial adaptive;
        int issued,goodTickets,badTickets,debtDenied;
        int attempts,offeredGood,dropGood,offeredV,droppedV,samples,grants,grantedV,grantedOpen,batches,peak,denied;
        long[] queue,elapsed,scheduled,late;
        long workerCpu,execution;
        void reset(int count) {
            issued=goodTickets=badTickets=debtDenied=0;
            put=take=attempts=offeredGood=dropGood=offeredV=droppedV=samples=grants=grantedV=grantedOpen=batches=peak=denied=0;
            int n=count/32+1000;
            queue=new long[n]; elapsed=new long[n]; scheduled=new long[n]; late=new long[n];
            execution=0;
        }
        void enqueue(long k,int id,long due,long enteredAt) {
            int p=put, used=p-take;
            boolean good=id%500>=400;
            boolean v=id%500>=415;
            attempts++;
            if(good) offeredGood++;
            if(v) offeredV++;
            if(used==CAP){
                if(good) dropGood++;
                if(v) droppedV++;
                return;
            }
            peak=Math.max(peak,used+1);
            int i=p&(CAP-1);
            key[i]=k;
            logical[i]=id;
            planned[i]=due;
            entered[i]=enteredAt;
            put=p+1;
        }
        void drain(ReadyAdmission gate) {
            int head=take;
            int size=Math.min(put-head,WIDTH);
            if(size==0) {Thread.onSpinWait();return;}
            long start=System.nanoTime();
            for(int j=0;j<size;j++) {
                int i=(head+j)&(CAP-1);
                keys[j]=key[i];
                // Synthetic server-side session availability. No caller-provided class.
                trusted[j]=logical[i]%500>=415;
            }
            long t=start-origin;
            int ok=SURVIVAL ? adaptive.admit(head,size,t) : gate.admit(keys,trusted,result,size,t);
            long end=System.nanoTime();
            execution+=end-start;
            grants+=ok;
            batches++;
            for(int j=0;j<size;j++) {
                int i=(head+j)&(CAP-1);
                int id=logical[i];
                if(result[j]==1 && trusted[j])grantedV++;
                if(result[j]==1 && !trusted[j] && id%500>=400)grantedOpen++;
                if(result[j]==2)denied++;
                if((Scale.mix(id+0x123456L)&127)==0) {
                    queue[samples]=start-entered[i];
                    elapsed[samples]=end-entered[i];
                    scheduled[samples]=end-planned[i];
                    late[samples++]=entered[i]-planned[i];
                    if(result[j]==1 && ledger.checkNanos(keys[j],t)==0) throw new AssertionError("retry");
                }
            }
            take=head+size;
        }
    }
    static void barrier() throws Exception {sync.await(500,TimeUnit.SECONDS);}
    static void work(int id) throws Exception {
        Box b=boxes[id];
        int live=0;
        for(int i=0;i<Scale.n;i++) {
            long k=Scale.key(i);
            if(ledger.ownerIndex(k)==id) {
                if(ledger.checkNanos(k,0)!=0) throw new AssertionError("fill");
                live++;
            }
        }
        if(SURVIVAL)b.adaptive=new SurvivalTrial(id,live,b);
        var gate=new ReadyAdmission(ledger::checkNanos,30,20,PERIOD,5,WIDTH,new SplittableRandom(seed+id));
        barrier();
        for(int j=0;j<RATES.length*repeats;j++) {
            barrier();
            long c=cpu.getCurrentThreadCpuTime();
            while(!sent || b.take!=b.put)b.drain(gate);
            b.workerCpu=cpu.getCurrentThreadCpuTime()-c;
            barrier();
        }
    }
    static long pct(long[] a,int n,double p) {
        if(n==0)return -1;
        return a[(int)Math.ceil(p*n)-1];
    }
    static void run(int round,int stage) throws Exception {
        int rate=RATES[stage], count=SECONDS[stage]*rate*interval;
        if(count<=0)throw new IllegalArgumentException();
        for(Box b:boxes)b.reset(count);
        boolean skew=SOAK || round%2==1;
        sent=false;
        barrier();
        long begin=System.nanoTime();
        for(int i=0;i<count;i++) {
            long due=begin+((long)i*1000000000)/rate;
            while(System.nanoTime()-due<0)Thread.onSpinWait();
            long now=System.nanoTime();
            long k;
            int owner;
            do {
                if(keyId==Integer.MAX_VALUE)throw new AssertionError("key range");
                k=Scale.key(keyId++);owner=ledger.ownerIndex(k);
            } while(skew && i%500<400 && owner!=0);
            boxes[owner].enqueue(k,i,due,now);
        }
        long sender=System.nanoTime()-begin;
        sent=true;
        barrier();
        long dur=System.nanoTime()-begin;
        for(int id=0;id<2;id++) {
            Box b=boxes[id];
            int n=b.samples;
            if(b.put!=b.take || b.grants>b.put)throw new AssertionError();
            for(long[] arr:new long[][]{b.queue,b.elapsed,b.scheduled,b.late})Arrays.sort(arr,0,n);
            System.out.printf(Locale.ROOT,
                "%d,%d,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",
                round,stage,skew?"skew":"balanced",id,rate,count,b.attempts,b.put,b.attempts-b.put,b.offeredGood,b.dropGood,
                b.offeredV,b.droppedV,b.grants,b.grantedV,b.grantedOpen,b.denied,b.batches,b.peak,n,
                pct(b.queue,n,.99),pct(b.elapsed,n,.50),pct(b.elapsed,n,.99),pct(b.elapsed,n,.999),
                pct(b.scheduled,n,.99),pct(b.late,n,.99),b.execution,b.workerCpu,sender,dur,keyId,
                b.issued,b.goodTickets,b.badTickets,b.debtDenied);
        }
    }
    public static void main(String[] args)throws Exception {
        Scale.configure(100000000,86400);
        keyId=Scale.n;
        for(int i=0;i<2;i++) {
            int id=i;
            threads[i]=new Thread(()->{try{work(id);}catch(Throwable t){t.printStackTrace();System.exit(2);}});
            threads[i].setDaemon(true);
        }
        ledger=new OwnedAdmission(Scale.policy,Scale.slots,OwnedAdmission.Layout.BLOCKED,threads);
        for(var t:threads)t.start();
        barrier();
        origin=System.nanoTime();
        System.err.println("100M live before first stage");
        System.out.println("round,stage,mix,owner,target,count,offered,accepted,drops,offeredGood,dropGood,offeredV,dropV,grants,grantedV,grantedOpen,keyRefused,batches,peak,samples,queue99,elapsed50,elapsed99,elapsed999,scheduled99,late99,executionNs,workerCpuNs,senderNs,drainedNs,nextKey,issued,goodTickets,badTickets,debtDenied");
        for(int r=0;r<repeats;r++)for(int j=0;j<RATES.length;j++)run(r,j);
        for(var t:threads)t.join();
    }
}
