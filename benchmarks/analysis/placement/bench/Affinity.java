import io.ratebraid.core.*;
import io.ratebraid.core.policy.LimitPolicy;
import java.lang.management.ManagementFactory;
import java.util.*;
import java.util.concurrent.*;

public class Affinity {
    static final int W=4,N=100_000_000,STEP=10000;
    static final long PERIOD=1+(1_000_000_000_000_000_000L-1)/11574L;
    static volatile OwnedAdmission owned;
    static RatebraidLimiter.Budget locked;
    static final Thread[] threads=new Thread[W];
    static final CyclicBarrier sync=new CyclicBarrier(W);
    static boolean shared;
    static int route(long h){
        h=(h^(h>>>33))*0xff51afd7ed558ccdL;
        h=(h^(h>>>33))*0xc4ceb9fe1a85ec53L;
        return (int)(h^(h>>>33))&(W-1);
    }
    static final class Execute implements OwnedAdmission.Handler {
        long accepted,digest;
        public void execute(long requestId,long key){ accepted++;digest+=key; }
    }
    static final ThreadLocal<Execute> exec=ThreadLocal.withInitial(Execute::new);
    static long check(long k,long t) {
        if(owned!=null)return owned.dispatchNanos(k,t,k,exec.get());
        long retry=locked.checkNanos(k,t);
        if(retry==0)exec.get().execute(k,k);
        return retry;
    }
    static void init(String mode) throws Exception {
        init(mode,105_000_000);
    }
    static void init(String mode,int slots) throws Exception {
        Frontier.seed=4;
        shared=mode.equals("SHARED");
        var policy=new LimitPolicy("daily",1.0/86400,1,1);
        Object[] stripes;
        if(shared || mode.equals("AFFINE")){
            locked=RatebraidLimiter.builder().withPackedLedger(105_000_000,0,false).build().bind(policy);
            stripes=(Object[])RouteTrace.field(RouteTrace.field(locked,"ledger"),"shards");
        }else{
            owned=new OwnedAdmission(policy,slots,OwnedAdmission.Layout.valueOf(mode),threads);
            stripes=(Object[])RouteTrace.field(owned,"shards");
        }
        var r=new Random(92843);
        for(Object shard:stripes){
            long[] salts=(long[])RouteTrace.field(RouteTrace.field(shard,"packed"),"salts");
            for(int j=0;j<salts.length;j++)salts[j]=r.nextLong();
        }
    }
    record Result(long fill,long admitted,long probes,long cpu,long start,long end,long[] samples,int p,long hash){}
    static Result run(int id) throws Exception {
        var clock=ManagementFactory.getThreadMXBean();
        long[] times=new long[N/W/64];
        long cpu=0,live=0,ok=0,probes=0,start=0,hash=0;
        int p=0;
        for(int tick=0;tick<2*N/STEP;tick++){
            sync.await(60,TimeUnit.SECONDS);
            int first=tick*STEP;
            boolean measure=first>=N;
            long time=Cycle.when(first,PERIOD,N);
            if(first==N)start=System.nanoTime();
            long cpu0=clock.getCurrentThreadCpuTime();
            for(int j=0;j<STEP;j++){
                int index=first+j;
                long key=Frontier.key(index);
                // All four workers generate the same tick. Rejected routing
                // tests remain in CPU time, outside individual call samples.
                if((shared?j/(STEP/W):route(key))==id){
                    boolean sample=measure && (index&127)==(tick&127);
                    long a=sample?System.nanoTime():0;
                    long retry=check(key,time);
                    if(sample)times[p++]=System.nanoTime()-a;
                    if(!measure){
                        if(retry!=0)throw new AssertionError("fill "+index);
                        live++;
                    }else if(retry==0){
                        ok++;
                        if((index&31)==3){
                            probes++;
                            if(check(key,time)==0)throw new AssertionError("duplicate");
                        }
                    }else hash+=key;
                }
                if(measure && (index&127)==20 && index<2*N-STEP){
                    long old=Frontier.key(index-N+STEP);
                    if((shared?j/(STEP/W):route(old))==id){
                        probes++;
                        if(check(old,time)==0)throw new AssertionError("next tick");
                    }
                }
            }
            if(measure)cpu+=clock.getCurrentThreadCpuTime()-cpu0;
            if(id==0 && tick%1000==999)System.err.println((tick+1)+" ticks");
        }
        long end=System.nanoTime();
        if(exec.get().accepted!=live+ok)throw new AssertionError("executions");
        return new Result(live,ok,probes,cpu,start,end,times,p,hash);
    }
    public static void main(String[] args) throws Exception {
        var tasks=new ArrayList<FutureTask<Result>>();
        for(int i=0;i<W;i++){
            int id=i;
            var t=new FutureTask<Result>(()->run(id));
            tasks.add(t);threads[i]=new Thread(t);
        }
        init(args[0]);
        for(var thread:threads)thread.start();
        long live=0,ok=0,cpu=0,probes=0,start=Long.MAX_VALUE,end=Long.MIN_VALUE,hash=0;
        long[] times=new long[N/64]; int size=0;
        for(var task:tasks){
            var r=task.get();
            live+=r.fill;ok+=r.admitted;probes+=r.probes;cpu+=r.cpu;hash+=r.hash;
            start=Math.min(start,r.start);end=Math.max(end,r.end);
            System.arraycopy(r.samples,0,times,size,r.p);size+=r.p;
        }
        Arrays.sort(times,0,size);
        if(live!=N)throw new AssertionError();
        System.out.println("live_start,offered,admitted,forbidden,unsafe,cpu_ns_call,elapsed_ns_call,samples,p50_ns,p99_ns,p999_ns,hash");
        System.out.println(live+","+N+","+ok+","+probes+",0,"+(double)cpu/(N+probes)+","+(double)(end-start)/(N+probes)+","+size+","+times[size/2]+","+times[(int)Math.ceil(.99*size)-1]+","+times[(int)Math.ceil(.999*size)-1]+","+hash);
    }
}
