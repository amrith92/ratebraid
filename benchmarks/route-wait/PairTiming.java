package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Compiled into the standalone diagnostic overlay only. No production observer. */
public final class PairTiming {
    private static final int[] LIMITS = {10_000, 50_000, 100_000, 500_000, 1_000_000};
    private static final ThreadLocal<PairTiming> LOCAL = ThreadLocal.withInitial(PairTiming::new);
    private static volatile boolean stop;
    private static final String[] STAGES = {"call", "routeWait", "stripeTry", "fallback", "bothHeld",
            "routeHeld", "unlock", "outside"};
    private final Histogram[] stages = new Histogram[STAGES.length];
    private final long[][] breaches = new long[LIMITS.length][6];
    private long retries;
    private long start;
    private long wait;
    private long stripe;
    private long fallback;
    private long held;
    private long unlock;
    private boolean retried;
    private boolean seen;

    private PairTiming() {
        for (int i = 0; i < stages.length; i++) {
            stages[i] = new Histogram();
        }
    }

    // Called only after both locks are released. A second acquisition following
    // a failed stripe try is attributed to fallback, never to pure stripe wait.
    static void capture(long begin, long route, long tried, long ready, long leaving, long released,
                        boolean missed) {
        PairTiming t = LOCAL.get();
        t.wait = route - begin;
        t.stripe = tried - route;
        t.fallback = ready - tried;
        t.held = leaving - ready;
        t.unlock = released - leaving;
        t.retried = missed;
        t.seen = true;
    }

    private void record(long end) {
        if (!seen) {
            throw new AssertionError("missing diagnostic overlay or unexpected admission path");
        }
        seen = false;
        long nanos = end - start;
        long outside = nanos - wait - stripe - fallback - held - unlock;
        if (outside < 0) {
            throw new AssertionError("overlapping samples");
        }
        if (retried) {
            retries++;
        }
        stages[0].add(nanos);
        stages[1].add(wait);
        stages[2].add(stripe);
        stages[3].add(fallback);
        stages[4].add(held);
        // Exclude the combined reacquisition interval and the unlock cost.
        stages[5].add(stripe + held);
        stages[6].add(unlock);
        stages[7].add(outside);
        for (int i = 0; i < LIMITS.length && nanos >= LIMITS[i]; i++) {
            long[] count = breaches[i];
            count[0]++;
            count[1] += wait * 2 >= nanos ? 1 : 0;
            count[2] += (stripe + held) * 2 >= nanos ? 1 : 0;
            count[3] += fallback * 2 >= nanos ? 1 : 0;
            count[4] += unlock * 2 >= nanos ? 1 : 0;
            count[5] += outside * 2 >= nanos ? 1 : 0;
        }
    }

    // Exact nanoseconds through 127 ns, then 64 bins per doubling.
    private static final class Histogram {
        final long[] counts = new long[64 * 64];
        long sum;
        long calls;

        void add(long n) {
            if (n < 0) {
                throw new AssertionError("negative interval");
            }
            int shift = Math.max(0, 57 - Long.numberOfLeadingZeros(n));
            int slot = (shift << 6) + (int) (n >>> shift);
            counts[slot]++;
            calls++;
            sum += n;
        }

        long percentile(double p) {
            long target = (long) Math.ceil(calls * p);
            for (int i = 0; i < counts.length; i++) {
                target -= counts[i];
                if (target <= 0) {
                    int shift = Math.max(0, (i >>> 6) - 1);
                    return ((long) (i - (shift << 6))) << shift;
                }
            }
            throw new AssertionError();
        }
    }

    private void merge(PairTiming t) {
        retries += t.retries;
        for (int i = 0; i < stages.length; i++) {
            stages[i].sum += t.stages[i].sum;
            stages[i].calls += t.stages[i].calls;
            for (int j = 0; j < stages[i].counts.length; j++) {
                stages[i].counts[j] += t.stages[i].counts[j];
            }
        }
        for (int i = 0; i < LIMITS.length; i++) {
            for (int j = 0; j < breaches[i].length; j++) {
                breaches[i][j] += t.breaches[i][j];
            }
        }
    }

    private void print(int worker) {
        for (int i = 0; i < stages.length; i++) {
            Histogram h = stages[i];
            System.out.println(worker + ",stage," + STAGES[i] + "," + h.calls + "," + h.sum + ","
                    + h.percentile(.5) + "," + h.percentile(.99) + "," + h.percentile(.999) + "," + retries);
        }
        for (int i = 0; i < LIMITS.length; i++) {
            StringBuilder row = new StringBuilder(worker + ",deadline," + LIMITS[i]);
            for (long value : breaches[i]) {
                row.append(',').append(value);
            }
            System.out.println(row);
        }
    }

    public static void main(String[] args) throws Exception {
        int workers = Integer.parseInt(args[0]);
        boolean background = args.length > 1 && args[1].equals("stripe");
        var limiter = RatebraidLimiter.builder().withConservationLedger().withShardCapacity(65_536).build();
        var route = limiter.bindPinned(new LimitPolicy("route", 10_000_000, 100_000_000, 60), 42L);
        var users = limiter.bind(new LimitPolicy("account", 10_000_000, 100_000_000, 60));
        for (int phase = 0; phase < 2; phase++) {
            int n = workers + (background ? 1 : 0);
            var ready = new CountDownLatch(n);
            var gate = new CountDownLatch(1);
            var threads = new Thread[n];
            var stats = new PairTiming[workers];
            var errors = new Throwable[n];
            stop = false;
            for (int i = 0; i < n; i++) {
                int w = i;
                threads[i] = new Thread(() -> {
                    try {
                        var t = LOCAL.get();
                        var batch = limiter.newBatch();
                        long key = ((long) w + 1) << 48;
                        ready.countDown();
                        gate.await();
                        if (w == workers) {
                            while (!stop) {
                                if (users.checkNanos(7, System.nanoTime()) != 0) {
                                    throw new AssertionError("single denied");
                                }
                            }
                            return;
                        }
                        stats[w] = t;
                        while (!stop) {
                            t.start = System.nanoTime();
                            batch.add(route, 42);
                            batch.add(users, background ? 7 : ++key);
                            long retry = batch.checkNanos(System.nanoTime());
                            t.record(System.nanoTime());
                            if (retry != 0) {
                                throw new AssertionError("unexpected denial");
                            }
                        }
                    } catch (Throwable failure) {
                        errors[w] = failure;
                    }
                });
                threads[i].start();
            }
            if (!ready.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("startup failed");
            }
            gate.countDown();
            Thread.sleep(phase == 0 ? 1500 : 2000);
            stop = true;
            for (int i = 0; i < n; i++) {
                threads[i].join();
                if (errors[i] != null) {
                    throw new AssertionError(errors[i]);
                }
            }
            if (phase == 1) {
                var total = new PairTiming();
                for (int w = 0; w < workers; w++) {
                    if (stats[w].stages[0].calls == 0) {
                        throw new AssertionError("worker made no progress");
                    }
                    total.merge(stats[w]);
                    stats[w].print(w);
                }
                total.print(-1);
            }
        }
    }
}
