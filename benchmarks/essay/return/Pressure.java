import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
import java.util.*;
import java.util.concurrent.*;

/** Background accounts, then four simultaneous staged callers and serial debit probes. */
public class Pressure {
    static final int THREADS=4, EACH=500;
    static void require(boolean b){if(!b)throw new AssertionError();}
    static long pct(long[] a,int permille){return a[(a.length*permille+999)/1000-1];}
    static boolean take(RatebraidLimiter.AdmissionBatch b, RatebraidLimiter.Budget acct,long key,
            RatebraidLimiter.Budget wh,int loc,RatebraidLimiter.Budget svc,long now) {
        b.add(acct,key);b.add(wh,loc);b.add(svc,1);
        return b.checkNanos(now)==0;
    }
    public static void main(String[] args) throws Exception {
        int n=Integer.parseInt(args[0]),rounds=Integer.parseInt(args[1]);
        int slots=Integer.parseInt(args[2]), width=Integer.parseInt(args[3]);
        long cap=Long.parseLong(args[4]);
        Study.seed=229;
        var l=RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4,width)
            .withShardCapacity(16384).withSegmentedExactMemory(1024,1024,64)
            .withCompactingTagIndex(slots,true).withStagedAdmission(4,4000).build();
        var a=l.bind(new LimitPolicy("account",1.0/64,1,60));
        var w=l.bind(new LimitPolicy("warehouse",500000,500,60));
        var s=l.bindPinned(new LimitPolicy("service",750000,750,60),1);
        var batch=new RatebraidLimiter.AdmissionBatch[THREADS];
        for(int j=0;j<THREADS;j++)batch[j]=l.newBatch();
        Object[] gate={l,a,w,s,batch};
        long bytes=Size.of(gate);
        System.err.println("initial "+bytes);
        require(bytes<=cap);
        if(rounds==0)return;
        ExecutorService pool=Executors.newFixedThreadPool(THREADS,r->{Thread t=new Thread(r);t.setDaemon(true);return t;});
        long start=System.nanoTime();
        int missed=0;
        for(int step=0;step<n;step+=1000000){
            int begin=step,end=Math.min(n,step+1000000);
            var jobs=new ArrayList<Callable<Integer>>();
            for(int j=0;j<THREADS;j++){
                final int id=j;
                jobs.add(()->{
                    int miss=0;
                    for(int i=begin+id;i<end;i+=THREADS){
                        long k=Study.key(i);
                        if(a.checkNanos(k,0)!=0)miss++;
                        else if((i&4095)==0)require(a.checkNanos(k,0)!=0);
                    }
                    return miss;
                });
            }
            for(var job:pool.invokeAll(jobs))missed+=job.get();
            if(end%10000000==0||end==n)System.err.println("filled "+end+" misses "+missed+" seconds "+(System.nanoTime()-start)/1e9);
        }
        int extra=0,paid=n-missed;
        while(paid<n){
            require(extra<n/100);
            if(a.checkNanos(Study.key(n+extra++),0)==0)paid++;
        }
        long filled=Size.of(gate);
        require(filled<=cap);
        System.err.println("live "+paid+" extra "+extra+" bytes "+filled);
        int widthOffers=THREADS*EACH;
        long[] ns=new long[rounds*widthOffers];
        boolean[] win=new boolean[widthOffers];
        int[] won=new int[THREADS];
        int retries=0,sideMiss=0,independent=0;
        long timed=0;
        for(int r=0;r<rounds;r++) {
            final int round=r,base=2*n+round*widthOffers;
            long tick=(r+1)*1000000L;
            var go=new CyclicBarrier(THREADS);
            var jobs=new ArrayList<Callable<Integer>>();
            for(int j=0;j<THREADS;j++){
                final int id=j;
                jobs.add(()->{
                    var b=batch[id];
                    go.await(60,TimeUnit.SECONDS);
                    int ok=0;
                    for(int i=id;i<widthOffers;i+=THREADS){
                        long key=Study.key(base+i);
                        long begin=System.nanoTime();
                        boolean pass=take(b,a,key,w,1,s,tick);
                        ns[round*widthOffers+i]=System.nanoTime()-begin;
                        win[i]=pass;
                        if(pass)ok++;
                    }
                    won[id]+=ok;
                    return ok;
                });
            }
            long then=System.nanoTime();
            int total=0;
            for(var job:pool.invokeAll(jobs))total+=job.get();
            timed+=System.nanoTime()-then;
            require(total==500);
            // Check that warehouse 1 really is empty. Warehouse 2 is fresh.
            require(w.checkNanos(1,tick)>0);
            var b=batch[0];
            for(int i=0;i<widthOffers;i++)if(win[i]) {
                require(!take(b,a,Study.key(base+i),w,2,s,tick));retries++;
            }
            int side=0;
            for(int i=0;i<widthOffers&&side<250;i++)if(!win[i]){
                if(take(b,a,Study.key(base+i),w,2,s,tick))side++;
                else sideMiss++;
            }
            require(side==250 && s.checkNanos(1,tick)>0);
            // Service is empty. A refusal must leave warehouse 3 and the account available.
            for(int j=0;j<500;j++){
                long key=Study.key(2*n+rounds*widthOffers+r*500+j);
                require(!take(b,a,key,w,3,s,tick));
                if(a.checkNanos(key,tick)==0)independent++;
            }
            for(int j=0;j<500;j++)require(w.checkNanos(3,tick)==0);
            require(w.checkNanos(3,tick)>0);
            // Warehouse 2 should still have its other half.
            for(int j=0;j<250;j++)require(w.checkNanos(2,tick)==0);
            require(w.checkNanos(2,tick)>0);
        }
        pool.shutdownNow();
        long after=Size.of(gate);
        require(after<=cap);
        Arrays.sort(ns);
        System.out.println("live,firstRefusals,extra,rounds,offers,granted,sideGrants,sideMiss,retries,stillAvailable,bytes,p50,p99,p999,max,timedNs,w0,w1,w2,w3");
        System.out.printf("%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",
            n,missed,extra,rounds,ns.length,500*rounds,250*rounds,sideMiss,retries,independent,Math.max(after,Math.max(bytes,filled)),pct(ns,500),pct(ns,990),pct(ns,999),ns[ns.length-1],timed,won[0],won[1],won[2],won[3]);
    }
}
