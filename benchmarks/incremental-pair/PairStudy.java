package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;

import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongSupplier;

/** Standalone JVM, same clock source and trace parameters for all engines. */
public final class PairStudy {
    static final int N = 8;
    static final long SECOND = 1_000_000_000L;
    static final int RATE = Integer.getInteger("study.rate", 80_000);
    static final int BURST = 800;
    private final RatebraidLimiter limiter;
    private final RatebraidLimiter.Budget route;
    private final RatebraidLimiter.Budget account;
    private final boolean shared;
    private final boolean async;
    private final boolean skewed;
    private final boolean bursty;
    private final boolean attack;
    private final boolean rotating;
    private long start;

    PairStudy(String engine, String shape, boolean constrained, LongSupplier clock) {
        skewed = shape.equals("skewed");
        bursty = shape.equals("bursty");
        rotating = shape.equals("rotating");
        attack = shape.equals("adversarial") || rotating;
        if (!skewed && !bursty && !attack && !shape.equals("balanced")) throw new AssertionError(shape);
        var b = RatebraidLimiter.builder().withConservationLedger().withPolicies(List.of())
                .withEscrowClock(clock).withShardCapacity(65_536);
        shared = engine.equals("shared");
        async = engine.equals("async");
        switch (engine) {
            case "shared" -> { }
            case "async" -> b.withAsyncPairEscrow(N);
            case "generic" -> b.withIncrementalEscrow(N);
            case "certified" -> b.withCertifiedPairEscrow(N);
            case "pair" -> b.withIncrementalPairEscrow(N);
            default -> throw new AssertionError(engine);
        }
        limiter = b.build();
        route = limiter.bindPinned(new LimitPolicy("route", constrained ? RATE : SECOND,
                constrained ? BURST : 100_000_000, 60), 42);
        account = limiter.bind(new LimitPolicy("account", attack ? 1000 : 10_000_000,
                attack ? 1000 : 100_000_000, 60));
        if (route.isEscrowed(42) == shared) throw new AssertionError("unexpected route implementation");
    }

    private RatebraidLimiter.AdmissionBatch[] batches() {
        var result = new RatebraidLimiter.AdmissionBatch[N];
        for (int i = 0; i < N; i++) result[i] = shared ? limiter.newBatch() : limiter.newBatch(i);
        return result;
    }

    private int owner(int worker, long seq) {
        if (!skewed) return worker;
        return seq % 10 != 0 ? 0 : 1 + (int) ((seq / 10 + worker) % (N - 1));
    }

    private long check(RatebraidLimiter.AdmissionBatch batch, long key, long now) {
        batch.add(route, 42);
        batch.add(account, key);
        return batch.checkNanos(now);
    }

    private static final class Counts {
        final long[] bins = new long[4096];
        long calls, grants, over100, over500;

        void add(long nanos, boolean grant) {
            if (nanos < 0) throw new AssertionError();
            int shift = Math.max(0, 57 - Long.numberOfLeadingZeros(nanos));
            bins[(shift << 6) + (int) (nanos >>> shift)]++;
            calls++;
            if (grant) grants++;
            if (nanos >= 100_000) over100++;
            if (nanos >= 500_000) over500++;
        }

        long quantile(int perThousand) {
            long want = (calls * perThousand + 999) / 1000;
            for (int i = 0; i < bins.length; i++) {
                want -= bins[i];
                if (want <= 0) {
                    int shift = Math.max(0, (i >>> 6) - 1);
                    return (long) (i - (shift << 6)) << shift;
                }
            }
            throw new AssertionError();
        }

        void merge(Counts other) {
            for (int i = 0; i < bins.length; i++) bins[i] += other.bins[i];
            calls += other.calls;
            grants += other.grants;
            over100 += other.over100;
            over500 += other.over500;
        }

        String fields() {
            return calls + "," + grants + "," + quantile(500) + "," + quantile(990) + "," + quantile(999)
                    + "," + over100 + "," + over500;
        }
    }

    private void run(int phase, boolean constrained) throws Exception {
        long duration = phase == 0 ? SECOND : 2 * SECOND;
        var gate = new CyclicBarrier(N, () -> start = System.nanoTime() + 20_000_000);
        var threads = new Thread[N];
        var all = new Counts[N];
        var good = new Counts[N];
        var success = new Counts[N];
        long startVisits = shared ? 0 : limiter.escrowWorkerVisits();
        var times = new long[N];
        var errors = new Throwable[N];
        var before = shared ? null : limiter.escrowStats();
        var scheduler = async ? Executors.newSingleThreadScheduledExecutor(r -> {
            var thread = new Thread(r, "ownership");
            thread.setDaemon(true);
            return thread;
        }) : null;
        var maintenance = async ? scheduler.scheduleWithFixedDelay(limiter::rebalancePairEscrow,
                1, 1, TimeUnit.MILLISECONDS) : null;
        for (int i = 0; i < N; i++) {
            int w = i;
            threads[i] = new Thread(() -> {
                try {
                    var batch = batches();
                    var accepted = success[w] = new Counts();
                    var total = all[w] = new Counts();
                    var legitimate = good[w] = new Counts();
                    long key = ((w + 1L) << 48) | ((long) phase << 44);
                    gate.await(10, TimeUnit.SECONDS);
                    long seq = 0;
                    while (true) {
                        long elapsed = System.nanoTime() - start;
                        if (elapsed < 0) {
                            Thread.onSpinWait();
                            continue;
                        }
                        if (elapsed >= duration) break;
                        if (bursty && elapsed % 20_000_000 >= 4_000_000) {
                            LockSupport.parkNanos(20_000_000 - elapsed % 20_000_000);
                            continue;
                        }
                        boolean abusive = attack && (seq & 7) != 7;
                        long id = abusive && !rotating ? 1 : ++key;
                        var b = batch[owner(w, seq++)];
                        long begin = System.nanoTime();
                        boolean grant = check(b, id, begin) == 0;
                        long end = System.nanoTime();
                        total.add(end - begin, grant);
                        if (grant) accepted.add(end - begin, true);
                        if (!abusive) legitimate.add(end - begin, grant);
                        times[w] = end - start;
                    }
                } catch (Throwable t) {
                    errors[w] = t;
                }
            });
            threads[i].start();
        }
        var total = new Counts();
        var legitimate = new Counts();
        var accepted = new Counts();
        long elapsed = duration;
        for (int i = 0; i < N; i++) {
            threads[i].join();
            if (errors[i] != null) throw new AssertionError(errors[i]);
            if (good[i].calls == 0) throw new AssertionError("no progress");
            total.merge(all[i]);
            accepted.merge(success[i]);
            legitimate.merge(good[i]);
            elapsed = Math.max(elapsed, times[i]);
        }
        if (async) {
            scheduler.shutdown();
            if (!scheduler.awaitTermination(10, TimeUnit.SECONDS)) throw new AssertionError("controller stuck");
            if (!maintenance.isCancelled()) maintenance.get();
        }
        if (!constrained && legitimate.grants != legitimate.calls) throw new AssertionError("unexpected denial");
        if (constrained && total.grants > BURST + RATE * elapsed / SECOND) throw new AssertionError("overspend");
        long visits = shared ? 0 : limiter.escrowWorkerVisits() - startVisits;
        long cached = 0;
        long slow = -1;
        if (!shared) {
            var after = limiter.escrowStats();
            if (async && (after.slowAllowed() != 0 || visits == 0)) throw new AssertionError("ownership path");
            cached = after.cachedDenied() - before.cachedDenied();
            slow = after.slowAllowed() - before.slowAllowed();
            if (slow + after.fastAllowed() - before.fastAllowed() != total.grants
                    || after.denied() - before.denied() != total.calls - total.grants) throw new AssertionError();
        }
        if (phase == 1) {
            System.out.println("elapsed,calls,grants,p50,p99,p999,over100,over500,goodCalls,goodGrants,"
                    + "goodP50,goodP99,goodP999,good100,good500,slow,visits,cached,grant99,grant999");
            System.out.println(elapsed + "," + total.fields() + "," + legitimate.fields() + "," + slow
                    + "," + visits + "," + cached + "," + accepted.quantile(990) + "," + accepted.quantile(999));
        }
    }

    public static void main(String[] args) throws Exception {
        boolean constrained = args[2].equals("limited");
        if (!constrained && !args[2].equals("funded")) throw new AssertionError();
        var study = new PairStudy(args[0], args[1], constrained, System::nanoTime);
        study.run(0, constrained);
        study.run(1, constrained);
    }
}
