import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
import java.lang.management.ManagementFactory;
import java.util.Arrays;

// Issue one new debit at exactly each old debtor's fixed-point eligibility.
// The fill uses one full interval. All N are simultaneously live at N-1.
public final class Cycle {
    static long when(long i,long period,int n) {
        return i * (period / n) + (i * (period % n)) / n;
    }
    public static void main(String[] args) throws Exception {
        int n=Integer.parseInt(args[0]), slots=Integer.parseInt(args[1]), k=Integer.parseInt(args[2]);
        if (k>n || k<1280 || k%1280!=0 || n>100000000) throw new IllegalArgumentException();
        Frontier.seed=4;
        long[] lat=new long[(k+127)/128];
        long base=Frontier.used();
        var g=RatebraidLimiter.builder().withPackedLedger(slots,0,false).build();
        var b=g.bind(new LimitPolicy("daily",1.0/86400,1,1));
        // Pin the salts only in this diagnostic, before installing any key.
        var rng=new java.util.Random(92843);
        for(Object shard:(Object[])RouteTrace.field(RouteTrace.field(b,"ledger"),"shards")){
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
        long bytes=Frontier.used()-base;
        if (live!=n) throw new AssertionError("incomplete fill "+live);
        int accepted=0, unsafe=0, retries=0, p=0;
        var clock=ManagementFactory.getThreadMXBean();
        int window=k/10;
        int oldOk=0,oldProbes=0,oldSamples=0;
        long cpu=0, fingerprint=0;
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
                var stats=g.storageStats("daily");
                System.err.println((i+1)/window+","+window+","+(accepted-oldOk)+","+(retries-oldProbes)+","+unsafe+","+
                    (double)elapsed/(window+retries-oldProbes)+","+slice[l/2]+","+slice[(int)Math.ceil(.99*l)-1]+","+
                    slice[(int)Math.ceil(.999*l)-1]+","+fingerprint+","+stats.overflowWrites()+","+stats.expiredReuses());
                oldOk=accepted; oldProbes=retries; oldSamples=p;
                startCpu=clock.getCurrentThreadCpuTime();
            }
        }
        Arrays.sort(lat);
        System.out.println("live_start,slots,period_ns,heap_bytes,offered,admitted,live_end,forbidden,unsafe,reuses,cpu_ns_call,samples,p50_ns,p99_ns,p999_ns");
        System.out.println(live+","+slots+","+period+","+bytes+","+k+","+accepted+","+(live-k+accepted)+","+retries+","+unsafe+","+g.storageStats("daily").expiredReuses()+","+(double)cpu/(k+retries)+","+p+","+lat[p/2]+","+lat[(int)Math.ceil(.99*p)-1]+","+lat[(int)Math.ceil(.999*p)-1]);
        if(unsafe!=0)throw new AssertionError();
    }
}
