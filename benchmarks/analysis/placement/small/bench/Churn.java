import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
import java.util.*;
import java.util.concurrent.*;
import java.lang.management.ManagementFactory;

// All keys are distinct (bijective generator). Reuse comes only from
// explicit retries. Same virtual timestamp per barrier phase across workers.
public final class Churn {
    static final int WARM = 5, MEASURE = 12, STEPS = 125;
    record Result(long ok, long probes, long unsafe, long[] timings, long cpu) {}
    public static void main(String[] args) throws Exception {
        int w = Integer.parseInt(args[0]), rate = Integer.parseInt(args[1]);
        int slots = Integer.parseInt(args[2]), seed = Integer.parseInt(args[3]);
        int grace = Integer.parseInt(args[4]);
        if (rate % (STEPS * w * 16) != 0) throw new IllegalArgumentException();
        int block = rate / STEPS / w;
        var gate = RatebraidLimiter.builder().withPackedLedger(slots,0,grace).build();
        var b = gate.bind(new LimitPolicy("x",1,1,1));
        var clock = ManagementFactory.getThreadMXBean();
        if (!clock.isCurrentThreadCpuTimeSupported()) throw new UnsupportedOperationException();
        var barrier = new CyclicBarrier(w);
        var pool = Executors.newFixedThreadPool(w);
        List<Future<Result>> jobs = new ArrayList<>();
        Frontier.seed = seed;
        for (int worker = 0; worker < w; worker++) {
            int id = worker;
            jobs.add(pool.submit(() -> {
                long[] times = new long[rate * MEASURE / w / 16];
                int p=0;
                long ok=0, probes=0, unsafe=0, cpu=0;
                for (int tick=0; tick<(WARM+MEASURE)*STEPS; tick++) {
                    if (w>1) barrier.await(30,TimeUnit.SECONDS);
                    long now = tick * (1_000_000_000L / STEPS);
                    boolean measured = tick >= WARM*STEPS;
                    int base = (tick*w+id)*block;
                    long start = clock.getCurrentThreadCpuTime();
                    for (int j=0; j<block; j++) {
                        long key=Frontier.key(base+j);
                        long wait;
                        if (measured && (j & 15)==((tick+id)&15)) {
                            long a=System.nanoTime();
                            wait=b.checkNanos(key,now);
                            times[p++]=System.nanoTime()-a;
                        } else wait=b.checkNanos(key,now);
                        if (wait==0) {
                            if (measured) ok++;
                            if ((j & 7)==3) {
                                if (measured) probes++;
                                if (b.checkNanos(key,now)==0) unsafe++;
                            }
                        }
                    }
                    if (measured) cpu += clock.getCurrentThreadCpuTime()-start;
                }
                if (p!=times.length) throw new AssertionError();
                return new Result(ok,probes,unsafe,times,cpu);
            }));
        }
        pool.shutdown();
        long ok=0, probes=0, unsafe=0, cpu=0;
        int total=rate*MEASURE;
        long[] times=new long[total/16];
        int pos=0;
        for (var f:jobs) {
            var r=f.get();
            ok+=r.ok; probes+=r.probes; unsafe+=r.unsafe; cpu+=r.cpu;
            System.arraycopy(r.timings,0,times,pos,r.timings.length);
            pos+=r.timings.length;
        }
        if (unsafe!=0 || pos!=times.length || gate.storageStats("x").expiredReuses()==0) throw new AssertionError();
        Arrays.sort(times);
        System.out.printf(Locale.ROOT,"%d,%d,%d,%d,%d,%d,%d,%d,%d,%.2f,%d,%d,%d,%d,%d%n",
            w,rate,slots,seed,grace,total,ok,probes,unsafe,(double)cpu/(total+probes),
            pos,times[pos/2],times[(int)Math.ceil(.99*pos)-1],times[(int)Math.ceil(.999*pos)-1],times[pos-1]);
    }
}
