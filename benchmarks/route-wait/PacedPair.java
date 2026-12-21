package io.ratebraid.benchmarks;

import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;

import java.util.Arrays;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;

/**
 * Fixed arrival grid. A late worker catches up in order without skipping arrivals.
 * Classpath contains the uninstrumented JMH jar and this standalone class only.
 */
public final class PacedPair {
    private static long start;

    private PacedPair() {
    }

    public static void main(String[] args) throws Exception {
        int workers = Integer.parseInt(args[0]);
        int rate = Integer.parseInt(args[1]);
        if (workers < 1 || rate < workers || rate > 2_000_000 || rate % workers != 0) {
            throw new IllegalArgumentException("expected a positive rate divisible by workers, up to 2M/s");
        }
        var limiter = RatebraidLimiter.builder().withConservationLedger().withShardCapacity(65_536).build();
        var route = limiter.bindPinned(new LimitPolicy("route", 10_000_000, 100_000_000, 60), 42L);
        var account = limiter.bind(new LimitPolicy("account", 10_000_000, 100_000_000, 60));
        System.out.println("stage,calls,p50ns,p99ns,p999ns,at100us,at500us,at1ms,elapsedNanos");
        for (int phase = 0; phase < 2; phase++) {
            int count = rate * 2;
            int perWorker = count / workers;
            long[] lateness = new long[count];
            long[] call = new long[count];
            long[] completion = new long[count];
            long[] ends = new long[workers];
            var gate = new CyclicBarrier(workers, () -> start = System.nanoTime() + 20_000_000L);
            var threads = new Thread[workers];
            var errors = new Throwable[workers];
            for (int i = 0; i < workers; i++) {
                int w = i;
                long first = ((long) w + 1) << 48 | ((long) phase << 40);
                threads[w] = new Thread(() -> {
                    try {
                        var batch = limiter.newBatch();
                        gate.await(10, TimeUnit.SECONDS);
                        for (int j = 0; j < perWorker; j++) {
                            long due = start + (j * workers + (long) w) * 1_000_000_000L / rate;
                            long begin = System.nanoTime();
                            while (begin - due < 0) {
                                Thread.onSpinWait();
                                begin = System.nanoTime();
                            }
                            batch.add(route, 42);
                            batch.add(account, first + j);
                            long retry = batch.checkNanos(System.nanoTime());
                            long end = System.nanoTime();
                            if (retry != 0) {
                                throw new AssertionError("unexpected denial");
                            }
                            int pos = w * perWorker + j;
                            lateness[pos] = begin - due;
                            call[pos] = end - begin;
                            completion[pos] = end - due;
                            if (j == perWorker - 1) {
                                ends[w] = end - start;
                            }
                        }
                    } catch (Throwable failure) {
                        errors[w] = failure;
                    }
                });
                threads[w].start();
            }
            for (int i = 0; i < workers; i++) {
                threads[i].join();
                if (errors[i] != null) {
                    throw new AssertionError(errors[i]);
                }
            }
            if (phase == 1) {
                long elapsed = Arrays.stream(ends).max().orElseThrow();
                for (int i = 0; i < count; i++) {
                    if (completion[i] != lateness[i] + call[i] || lateness[i] < 0 || call[i] <= 0) {
                        throw new AssertionError("missing or inconsistent interval");
                    }
                }
                report("late", lateness, elapsed);
                report("call", call, elapsed);
                report("scheduled", completion, elapsed);
            }
        }
    }

    private static void report(String stage, long[] data, long elapsed) {
        Arrays.sort(data);
        int count = data.length;
        System.out.println(stage + "," + count + "," + data[(count - 1) / 2] + ","
                + data[count - 1 - count / 100] + "," + data[count - 1 - count / 1000] + ","
                + Arrays.stream(data).filter(x -> x >= 100_000).count() + ","
                + Arrays.stream(data).filter(x -> x >= 500_000).count() + ","
                + Arrays.stream(data).filter(x -> x >= 1_000_000).count() + "," + elapsed);
    }
}
