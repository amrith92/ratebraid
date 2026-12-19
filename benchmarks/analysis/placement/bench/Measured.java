import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
import java.lang.management.ManagementFactory;
import java.util.Arrays;

// Issue one new debit at exactly each old debtor's fixed-point eligibility.
// The fill uses one full interval. All N are simultaneously live at N-1.
public final class Measured {
    static long when(long i,long period,int n) {
        return i * (period / n) + (i * (period % n)) / n;
    }
    static long count(Object[] stripes,String name)throws Exception{
        long sum=0;
        for(Object s:stripes)sum+=(long) RouteTrace.field(RouteTrace.field(s,"packed"),name);
        return sum;
    }
    public static void main(String[] args) throws Exception {
        int n=Integer.parseInt(args[0]), slots=Integer.parseInt(args[1]), k=Integer.parseInt(args[2]);
        if (k>n || k<1280 || k%1280!=0 || n>100000000) throw new IllegalArgumentException();
        Frontier.seed=4;
        long[] lat=new long[(k+127)/128];
        var pool=ManagementFactory.getPlatformMXBeans(java.lang.management.BufferPoolMXBean.class).stream().filter(p->p.getName().equals("direct")).findFirst().orElseThrow();
        var layout=io.ratebraid.core.OwnedAdmission.Layout.valueOf(args[3]);
        var policy=new LimitPolicy("daily",1.0/86400,1,1);
        long base=Frontier.used(), direct=pool.getMemoryUsed();
        var b=new io.ratebraid.core.OwnedAdmission(policy,slots,layout,Thread.currentThread());
        Object[] stripes=(Object[])RouteTrace.field(b,"shards");
        var rng=new java.util.Random(92843);
        for(Object shard:stripes){
            long[] salts=(long[])RouteTrace.field(RouteTrace.field(shard,"packed"),"salts");
            for(int j=0;j<salts.length;j++) salts[j]=rng.nextLong();
        }
        if (b.checkNanos(Frontier.key(0),0)!=0) throw new AssertionError();
        long period=b.checkNanos(Frontier.key(0),0);
        if (period != 1+(1_000_000_000_000_000_000L-1)/11574L) throw new AssertionError(period);
        int live=1;
        for (int i=1; i<n; i++) {
            if (b.checkNanos(Frontier.key(i),when(i,period,n))==0) live++;
            if (i%10000000==0) System.err.println(i+" primed, "+live+" live");
        }
        long heap=Frontier.used()-base, nativeBytes=pool.getMemoryUsed()-direct, bytes=heap+nativeBytes;
        long startLocal=count(stripes,"localOnly"); long single=count(stripes,"homeOnly"), search=count(stripes,"lookups"), reads=count(stripes,"probes"), fix=count(stripes,"repairs");
        System.err.println("fill "+live+" "+single+" "+search+" "+reads+" "+fix);
        if (live!=n) throw new AssertionError("incomplete fill "+live);
        int accepted=0, unsafe=0, retries=0, p=0;
        var clock=ManagementFactory.getThreadMXBean();
        int window=k/10;
        int oldOk=0,oldProbes=0,oldSamples=0;
        long cpu=0, fingerprint=0,totalReuses=0;
        System.err.println("window,offered,admitted,forbidden,unsafe,cpu_ns_call,p50_ns,p99_ns,p999_ns,denied_key_checksum,overflow,reuses");
        long startCpu=clock.getCurrentThreadCpuTime();
        for (int i=0;i<k;i++) {
            long t=period+when(i,period,n);
            long key=Frontier.key(n+i);
            long wait;
            if ((i&127)==0) {
                long start=System.nanoTime();
                wait=b.checkNanos(key,t);
                lat[p++]=System.nanoTime()-start;
            } else wait=b.checkNanos(key,t);
            if (wait!=0) fingerprint=31*fingerprint+i;
            if (wait==0) {
                accepted++;
                if ((i&31)==3) {
                    retries++;
                    if (b.checkNanos(key,t)==0) unsafe++;
                }
            }
            if ((i&127)==20) {
                retries++;
                if (b.checkNanos(Frontier.key(i+1),t)==0) unsafe++;
            }
            if ((i+1)%window==0) {
                long elapsed=clock.getCurrentThreadCpuTime()-startCpu;
                cpu+=elapsed;
                long[] slice=Arrays.copyOfRange(lat,oldSamples,p);
                Arrays.sort(slice);
                int l=slice.length;
                long ow=0,re=0; for(Object stripe:stripes){Object x=RouteTrace.field(stripe,"packed");ow+=(long)RouteTrace.field(x,"overflow");re+=(long)RouteTrace.field(x,"reclaims");}
                System.err.println((i+1)/window+","+window+","+(accepted-oldOk)+","+(retries-oldProbes)+","+unsafe+","+
                    (double)elapsed/(window+retries-oldProbes)+","+slice[l/2]+","+slice[(int)Math.ceil(.99*l)-1]+","+
                    slice[(int)Math.ceil(.999*l)-1]+","+fingerprint+","+ow+","+re);
                totalReuses=re;oldOk=accepted; oldProbes=retries; oldSamples=p;
                startCpu=clock.getCurrentThreadCpuTime();
            }
        }
        Arrays.sort(lat);
        System.out.println("live_start,slots,period_ns,total_bytes,offered,admitted,live_end,forbidden,unsafe,reuses,cpu_ns_call,samples,p50_ns,p99_ns,p999_ns,retained_heap,direct_bytes,home,checks,reads,repairs,moves,local,fill_local,reserve_writes,reserve_reuses,reserve_full");
        System.out.println(live+","+slots+","+period+","+bytes+","+k+","+accepted+","+(live-k+accepted)+","+retries+","+unsafe+","+totalReuses+","+(double)cpu/(k+retries)+","+p+","+lat[p/2]+","+lat[(int)Math.ceil(.99*p)-1]+","+lat[(int)Math.ceil(.999*p)-1]+","+heap+","+nativeBytes+","+(count(stripes,"homeOnly")-single)+","+(count(stripes,"lookups")-search)+","+(count(stripes,"probes")-reads)+","+(count(stripes,"repairs")-fix)+","+count(stripes,"moves")+","+(count(stripes,"localOnly")-startLocal)+","+startLocal+","+count(stripes,"reserveWrites")+","+count(stripes,"reserveReuses")+","+count(stripes,"reserveFull"));
        java.lang.ref.Reference.reachabilityFence(b);
        if(unsafe!=0)throw new AssertionError();
    }
}
