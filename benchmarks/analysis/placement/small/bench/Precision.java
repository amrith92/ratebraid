import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;

public class Precision {
    public static void main(String[] args) {
        System.out.println("seconds,burst,ticks,anchors,available_at_nominal,available_at_fixed,base_lateness_ns,extra_p50_ns,extra_p99_ns,extra_max_ns,extra_bound_ns");
        for (long period : new long[]{1,60,3600,86400}) {
            long nominal = period * 1_000_000_000L;
            double speed=1.0/period;
            long r = new BigDecimal(speed).movePointRight(9).setScale(0,RoundingMode.DOWN).longValueExact();
            long u=1_000_000_000_000_000_000L;
            long fixed=1+(u-1)/r;
            for (int burst:new int[]{1,3}) for (int q:new int[]{0,1,10,1000,100000,1000000}) {
                // One stripe. One customer repeatedly starts from a fully
                // drained balance at a different phase of the tick grid.
                var gate=RatebraidLimiter.builder().withPackedLedger(2,q,false).build();
                var b=gate.bind(new LimitPolicy("p",speed,burst,1));
                int n=10001,ready=0;
                long bound=q==0?0:1+(u/q-1)/r;
                long[] extra=new long[n];
                long cycle = 6*fixed;
                for(int i=0;i<n;i++) {
                    long anchor = cycle*i + (fixed/n)*i + 1;
                    for(int j=0;j<burst;j++)if(b.checkNanos(13,anchor)!=0)throw new AssertionError("burst");
                    long delay=b.checkNanos(13,anchor+nominal);
                    if(delay==0)ready++;
                    if(delay < fixed-nominal) throw new AssertionError("early");
                    extra[i]=delay-(fixed-nominal);
                    if(extra[i]>bound)throw new AssertionError("bound "+extra[i]+" "+bound);
                    if(delay!=0 && b.checkNanos(13,anchor+nominal+delay)!=0)throw new AssertionError("repeat");
                }
                int ontime=0;
                for(long x:extra)if(x==0)ontime++;
                Arrays.sort(extra);
                System.out.printf("%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",period,burst,q,n,ready,ontime,fixed-nominal,extra[n/2],extra[9900],extra[n-1],bound);
            }
        }
    }
}
