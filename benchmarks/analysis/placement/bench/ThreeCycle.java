import io.ratebraid.core.*;
import java.util.*;
import java.util.concurrent.*;
import java.lang.management.*;

// Rotate modes per tick on one continuously occupied ledger. The first
// half primes all paths. Time each sampled request from window entry.
public class ThreeCycle extends Affinity {
    static final int[] WIDTH={1,3,3};
    static final class Stats {
        long cpu,work,ok,denied,blocked;
        long[] latency=new long[N/4/WIDTH.length/64+10000];
        int size;
    }
    static final class Calls implements OwnerDispatch.Handler {
        Stats stats;
        long sampleId=Long.MIN_VALUE, start;
        public void execute(long id,long k){
            if(id<0)throw new AssertionError("unpaid");
            if(id==sampleId)stats.latency[stats.size++]=System.nanoTime()-start;
            stats.ok++;
        }
        public void denied(long id,long k,long wait){
            if(wait<=0)throw new AssertionError();
            if(id<0)stats.blocked++;
            else {
                if(id==sampleId)stats.latency[stats.size++]=System.nanoTime()-start;
                stats.denied++;
            }
        }
    }
    static Stats[] partition(int owner)throws Exception{
        var timer=ManagementFactory.getThreadMXBean();
        var cb=new Calls();
        long[] key=new long[STEP*2], t=key.clone(), id=key.clone(), retries=key.clone();
        long[] k=new long[32], time=k.clone(), req=k.clone(), out=k.clone();
        Stats[] arms=new Stats[WIDTH.length];
        for(int i=0;i<arms.length;i++)arms[i]=new Stats();
        Stats prime=new Stats();
        for(int tick=0;tick<2*N/STEP;tick++){
            sync.await(120,TimeUnit.SECONDS);
            int first=tick*STEP;
            long now=Cycle.when(first,PERIOD,N);
            boolean measure=first>=N;
            int arm=(tick+tick/WIDTH.length)%WIDTH.length;
            cb.stats=measure?arms[arm]:prime;
            int width=WIDTH[arm],count=0;
            for(int j=first;j<first+STEP;j++){
                long h=Frontier.key(j);
                if(route(h)==owner){
                    key[count]=h;t[count]=now;id[count++]=j;
                    if(measure && (j&31)==3){
                        key[count]=h;t[count]=now;id[count++]=-1L-j;
                    }
                }
                if(measure && (j&127)==20 && j<2*N-STEP){
                    long old=Frontier.key(j-N+STEP);
                    if(route(old)==owner){key[count]=old;t[count]=now;id[count++]=-1L-j;}
                }
            }
            long before=timer.getCurrentThreadCpuTime();
            int sample=(tick*31+owner*17)&127;
            for(int i=0;i<count;i+=width){
                int n=Math.min(count-i,width);
                if(arm==1){
                    System.arraycopy(key,i,k,0,n);System.arraycopy(t,i,time,0,n);System.arraycopy(id,i,req,0,n);
                }
                cb.sampleId=Long.MIN_VALUE;
                if(measure && sample<i+n) {
                    if(id[sample]>=0){cb.sampleId=id[sample];cb.start=System.nanoTime();}
                    sample+=128;
                }
                if(arm==0){
                    long wait=owned.dispatchNanos(key[i],t[i],id[i],cb);
                    if(wait!=0)cb.denied(id[i],key[i],wait);
                } else if(arm==1){
                    owned.dispatchStagedNanos(k,time,req,out,n,cb);
                } else if(n==3){
                    owned.dispatchThreeNanos(key,t,id,retries,i,cb);
                } else {
                    for(int j=i;j<i+n;j++){
                        long wait=owned.dispatchNanos(key[j],t[j],id[j],cb);
                        if(wait!=0)cb.denied(id[j],key[j],wait);
                    }
                }
            }
            cb.stats.cpu+=timer.getCurrentThreadCpuTime()-before;
            cb.stats.work+=count;
            if(owner==0 && tick%1000==999)System.err.println((tick+1)+" ticks");
        }
        if(prime.ok!=prime.work)throw new AssertionError("incomplete fill");
        return arms;
    }
    public static void main(String[] args)throws Exception{
        var tasks=new ArrayList<FutureTask<Stats[]>>();
        for(int i=0;i<W;i++){int p=i;var f=new FutureTask<Stats[]>(()->partition(p));tasks.add(f);threads[i]=new Thread(f);}
        var pool=ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream().filter(x->x.getName().equals("direct")).findFirst().orElseThrow();

        // Initialize supporting classes before the retained-size baseline.
        init("FIXED",1<<20);owned=null;
        long heap=Frontier.used(), direct=pool.getMemoryUsed();
        init("WORDS",105000000);
        Frontier.seed=Integer.getInteger("seed",17);
        long delta=Frontier.used()-heap, nativeBytes=pool.getMemoryUsed()-direct;
        for(var th:threads)th.start();
        for(var f:tasks)f.get();
        System.out.println("mode,width,offered,grants,refused,blocked,unsafe,cpu_ns_check,samples,p50_ns,p99_ns,p999_ns,heap,direct");
        long fresh=0,blocked=0;
        for(int i=0;i<WIDTH.length;i++){
            long cpu=0,work=0,ok=0,no=0,neg=0;
            long[] lat=new long[N/64];int n=0;
            for(var f:tasks){
                Stats a=f.get()[i];
                cpu+=a.cpu;work+=a.work;ok+=a.ok;no+=a.denied;neg+=a.blocked;
                System.arraycopy(a.latency,0,lat,n,a.size);n+=a.size;
            }
            if(work!=ok+no+neg)throw new AssertionError();
            fresh+=ok+no;blocked+=neg;
            Arrays.sort(lat,0,n);
            System.out.println((i==0?"scalar":i==1?"staged":"three")+","+WIDTH[i]+","+(ok+no)+","+ok+","+no+","+neg+",0,"+(double)cpu/work+","+n+","+lat[n/2]+","+lat[(int)Math.ceil(.99*n)-1]+","+lat[(int)Math.ceil(.999*n)-1]+","+delta+","+nativeBytes);
        }
        for(var f:tasks)for(var r:f.get())if(r.denied!=0)throw new AssertionError("refused fresh");
        if(fresh!=N || blocked!=3906172)throw new AssertionError();
        Object[] shards=(Object[])RouteTrace.field(owned,"shards");
        for(String k:List.of("moves","reserveWrites","reserveReuses","reserveFull"))System.err.println(k+" "+Measured.count(shards,k));
    }
}
