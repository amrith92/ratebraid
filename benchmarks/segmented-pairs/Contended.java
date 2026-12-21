package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Four closed-loop callers. Each fresh key is retried once with time frozen. */
public final class Contended {
    static final int THREADS = 4;
    static final int COUNT = 16000;

    public static void main(String[] args) throws Exception {
        String arm = args[0];
        int seed = Integer.parseInt(args[1]);
        boolean escrow = Boolean.parseBoolean(args[2]);
        var pool = Executors.newFixedThreadPool(THREADS);
        try {
            for (int pass = 12; pass >= 0; pass--) {
                var clock = new java.util.concurrent.atomic.AtomicLong();
                var b = RatebraidLimiter.builder().withPolicies(List.of()).withMaxPolicies(2)
                        .withSketch(4, 512).withShardCapacity(22528).withEscrowClock(clock::get);
                if (arm.equals("elastic")) {
                    b.withAdaptiveSegmentedExactMemory(48704, 6144, 16);
                } else {
                    b.withSegmentedExactMemory(48704, 6144, 16);
                }
                if (escrow) b.withIncrementalPairEscrow(THREADS);
                var limiter = b.build();
                var root = limiter.bindPinned(new LimitPolicy("route", 40000, 40000, 60), 0);
                var user = limiter.bind(new LimitPolicy("account", .125, 1, 60));
                clock.set(10_000_000_000L);
                long[] times = new long[THREADS * COUNT];
                boolean[] granted = new boolean[times.length];
                long base = (seed * 100L + pass) * times.length;
                var gate = new CyclicBarrier(THREADS);
                var jobs = new ArrayList<Future<Void>>();
                for (int id = 0; id < THREADS; id++) {
                    int worker = id;
                    jobs.add(pool.submit(() -> {
                        var batch = escrow ? limiter.newBatch(worker) : limiter.newBatch();
                        gate.await(10, TimeUnit.SECONDS);
                        int offset = worker * COUNT;
                        for (int i = 0; i < COUNT; i++) {
                            long key = base + offset + (i >>> 1);
                            long start = System.nanoTime();
                            batch.add(root, 0);
                            batch.add(user, key);
                            boolean ok = batch.checkNanos(10_000_000_000L) == 0;
                            times[offset+i] = System.nanoTime() - start;
                            granted[offset+i] = ok;
                            if (ok && i % 2 == 1 && granted[offset+i-1]) throw new AssertionError("retry");
                        }
                        return null;
                    }));
                }
                for (var job : jobs) job.get(20, TimeUnit.SECONDS);
                if (pass == 0) {
                    long[] g = new long[times.length];
                    long[] d = new long[times.length];
                    int yes = 0, no = 0;
                    for (int i = 0; i < times.length; i++) {
                        if (granted[i]) g[yes++] = times[i];
                        else d[no++] = times[i];
                    }
                    if (yes < 20000 || yes > THREADS * COUNT / 2) throw new AssertionError("grant count " + yes);
                    Arrays.sort(times);
                    Arrays.sort(g, 0, yes);
                    Arrays.sort(d, 0, no);
                    System.out.println(arm+","+seed+","+escrow+","+yes+","+Trace.quantile(times,times.length,990)
                            +","+Trace.quantile(times,times.length,999)+","+Trace.quantile(g,yes,990)
                            +","+Trace.quantile(g,yes,999)+","+Trace.quantile(d,no,990));
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
