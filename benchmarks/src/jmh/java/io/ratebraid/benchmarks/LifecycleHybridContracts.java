package io.ratebraid.benchmarks;

import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;

import java.util.HashMap;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;

/** Focused migration/reclamation and independent exact-credit checks. */
public final class LifecycleHybridContracts {
    static final long SECOND = 1_000_000_000L;
    static void check(boolean ok, String reason) {
         if (!ok) {
        throw new AssertionError(reason);
    }
        }
    static RatebraidLimiter limiter(int cap, int width) {
        return RatebraidLimiter.builder().withPolicies(List.of()).withLifecycleAwareLedger()
                .withSketch(2, width).withShardCapacity(cap).build();
    }
    static void migration() {
        var l = limiter(1, 1);
        var b = l.bind(new LimitPolicy("key", 1, 1, 60));
        long t = SECOND;
        check(b.checkNanos(0, t) == 0, "initial exact key zero");
        check(b.checkNanos(-1, t + 1) == 0, "replace live earlier deadline");
        check(b.checkNanos(0, t + 2) != 0, "old victim debt preserved");
        check(b.checkNanos(-1, t + 2) != 0, "new exact debt preserved");
        check(b.checkNanos(0, t + SECOND) == 0, "expired overflow can become exact");
        check(b.checkNanos(-1, t + SECOND) != 0, "migrated debt preserved until expiry");
        check(b.checkNanos(-1, t + 2 * SECOND) == 0, "reclaim after gap");
        // Equal deadlines take direct overflow rather than moving a live victim.
        var equal = limiter(1, 1).bind(new LimitPolicy("equal", 1, 1, 60));
        check(equal.checkNanos(1, t) == 0, "equal first");
        check(equal.checkNanos(2, t) == 0, "direct overflow");
        check(equal.checkNanos(1, t) != 0 && equal.checkNanos(2, t) != 0, "two authorities intact");
    }
    static void composition() {
        var l = limiter(1, 1);
        var a = l.bind(new LimitPolicy("a", 1, 2, 60));
        var root = l.bindPinned(new LimitPolicy("root", 1, 2, 60), 1);
        var batch = l.newBatch();
        long t = SECOND;
        check(a.checkNanos(20, t) == 0, "seed exact");
        batch.add(a, 10); batch.add(a, 20); batch.add(a, 20); batch.add(root, 1);
        check(batch.checkNanos(t + SECOND / 2) == 0, "one batch with victim prepared before later commit");
        check(a.checkNanos(20, t + SECOND / 2) != 0, "prepared victim cannot spend again");
        batch.add(a, 20); batch.add(root, 1);
        check(batch.checkNanos(t + SECOND / 2) != 0, "rejected composite");
        check(root.checkNanos(1, t + SECOND / 2) == 0, "rejection must not debit root");
        // No partial debit when a pinned guard is exhausted.
        batch.add(root, 1); batch.add(a, 40);
        check(batch.checkNanos(t + SECOND / 2) != 0, "blocked by root");
        check(a.checkNanos(40, t + 3 * SECOND) == 0, "new identity available after recovery");
        // Rebase while a live exact deadline spans the origin.
        var rebase = limiter(1, 1).bind(new LimitPolicy("rebase", 1_000_000_000d, 3, 60));
        check(rebase.checkNanos(1, t) == 0, "initialize");
        long r = t + SECOND - 1;
        check(rebase.checkNanos(2, r) == 0 && rebase.checkNanos(2, r) == 0 && rebase.checkNanos(2, r) == 0,
            "burst before rebase");
        check(rebase.checkNanos(2, r + 1) == 0, "one refill after rebase");
        check(rebase.checkNanos(2, r + 1) != 0, "no extra capacity through origin change");
        try {
            RatebraidLimiter.builder().withLifecycleAwareLedger().withLeasedQuotaShare(1).build();
            throw new AssertionError("unsupported leased mode accepted");
        } catch (IllegalArgumentException expected) { /* explicit fence */ }
    }
    record Credit(long credit, long time) { }
    static final class Truth {
        final HashMap<Long, Credit> keys = new HashMap<>();
        final long cap, rate;
        Truth(int burst, int rateQuarter) {
             cap = burst * 4L * SECOND; rate = rateQuarter; }
        long available(long key, long now) {
            Credit c = keys.get(key);
            return c == null ? cap : Math.min(cap, c.credit + (now - c.time) * rate);
        }
        boolean can(long key, long now) {
             return available(key, now) >= 4 * SECOND; }
        void debit(long key, long now) {
             check(can(key, now), "unsafe oracle debit"); keys.put(key, new Credit(available(key,
                 now) - 4 * SECOND, now)); }
    }
    static void randomized() {
        long attempts = 0, grants = 0;
        for (int run = 0; run < 10; run++) {
            var r = new SplittableRandom(991 + run);
            var l = limiter(16 + run, 4);
            var a = l.bind(new LimitPolicy("a", .25, 3, 60));
            var b = l.bind(new LimitPolicy("b", 2.5, 2, 60));
            Truth ta = new Truth(3, 1), tb = new Truth(2, 10);
            var batch = l.newBatch();
            long now = SECOND;
            for (int j = 0; j < 100000; j++) {
                now += r.nextInt(100_000_000);
                if (j % 1000 == 0) {
                    now += 20 * SECOND;
                }
                long k = r.nextInt(80) - 40, q = r.nextInt(40) - 20;
                batch.add(a, k); batch.add(b, q);
                if (j % 3 == 0) {
                    batch.add(a, k);
                }
                if (batch.checkNanos(now) == 0) {
                     ta.debit(k, now); tb.debit(q, now); grants++;
                     }
                attempts++;
            }
        }
        System.out.println("fractional/randomized attempts=" + attempts + " grants=" + grants + " unsafe=0");
    }
    static void concurrent() throws Exception {
        var l = limiter(8, 2);
        var a = l.bind(new LimitPolicy("a", 1, 4, 60));
        var b = l.bind(new LimitPolicy("b", 1, 7, 60));
        var root = l.bindPinned(new LimitPolicy("root", 1, 1000, 60), 1);
        var identities = new AtomicIntegerArray(257);
        var resources = new AtomicIntegerArray(31);
        var sum = new java.util.concurrent.atomic.AtomicInteger();
        var start = new CountDownLatch(1);
        var failed = new AtomicReference<Throwable>();
        Thread[] threads = new Thread[4];
        for (int w = 0; w < threads.length; w++) {
            int worker = w;
            threads[w] = new Thread(() -> {
                try {
                    var batch = l.newBatch(); start.await();
                    for (int j = 0; j < 10000; j++) {
                        int id = (j * 37 + worker * 43) % 257, resource = id % 31;
                        batch.add(root, 1); batch.add(a, id); batch.add(b, resource);
                        if (batch.checkNanos(SECOND) == 0) {
                            identities.incrementAndGet(id); resources.incrementAndGet(resource); sum.incrementAndGet();
                        }
                    }
                } catch (Throwable t) {
                     failed.compareAndSet(null, t);
                     }
            });
            threads[w].start();
        }
        start.countDown(); for (Thread t:threads) {
            t.join();
        }
        if (failed.get() != null) {
            throw new AssertionError(failed.get());
        }
        check(sum.get() > 0 && sum.get() <= 1000, "concurrent root");
        for (int i = 0; i < 257; i++) {
            check(identities.get(i) <= 4, "concurrent identity");
        }
        for (int i = 0; i < 31; i++) {
            check(resources.get(i) <= 7, "concurrent resource");
        }
        System.out.println("concurrent attempts=40000 grants=" + sum.get() + " unsafe=0");
    }
    public static void main(String[] args) throws Exception {
        migration(); composition(); randomized(); concurrent();
        System.out.println("Lifecycle hybrid migration, expiry, atomicity, rebase and configuration contracts passed");
    }
}
