package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * Standalone regression suite. The same methods run from the JUnit adapter.
 */
public final class QuotientCheck {
    static final long P = 64_000_000_000L;
    static final int GRID = 4_000_000;
    static final LimitPolicy ACCOUNT = new LimitPolicy("account", 1.0 / 64, 1, 60);
    static final int SLOTS = 100000;

    static void require(boolean ok) {
        if (!ok) {
            throw new AssertionError();
        }
    }

    static void invalid(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("expected rejection");
    }

    static RatebraidLimiter limiter() {
        return RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4, 512)
                .withShardCapacity(16384).withSegmentedExactMemory(1024, 1024, 64)
                .withStagedAdmission(4, 1200).build();
    }

    static void policies() {
        var l = limiter();
        invalid(() -> l.bindQuotient(ACCOUNT, 8, GRID));
        invalid(() -> l.bindQuotient(ACCOUNT, SLOTS, 17));
        invalid(() -> l.bindQuotient(new LimitPolicy("bad", 1, 2, 60), SLOTS, 0));
        invalid(() -> RatebraidLimiter.builder().withPolicies(List.of()).build().bindQuotient(ACCOUNT, SLOTS, 0));
        var key = l.bindQuotient(ACCOUNT, SLOTS, GRID);
        invalid(() -> l.bindQuotient(ACCOUNT, SLOTS, GRID));
        require(key.checkNanos(0, 1) == GRID - 1);
        require(key.checkNanos(0, GRID) == 0);
        require(l.checkNanos(0, ACCOUNT, GRID) == P);
        require(l.bind(ACCOUNT).checkNanos(0, P + GRID - 1) == 1);
        require(l.bindPinned(ACCOUNT, 0).checkNanos(0, P + GRID) == 0);
        require(key.checkNanos(0, 1) == P);
        require(l.isHot(0));
        require(!l.isHot(777));
        require(l.sketchEstimate(0) == 0);
    }

    static long[] collide() {
        int m = QuotientLedger.capacity(SLOTS, 64);
        int[] first = new int[64 * m];
        for (int k = 1; ; k++) {
            long v = PrimitiveHotCache.mix(k);
            int at = (int) ((v >>> 6) % m) * 64 + (int) (v & 63);
            if (first[at] != 0) {
                return new long[]{first[at], k};
            }
            first[at] = k;
        }
    }

    static void collisions() {
        var l = limiter();
        var q = l.bindQuotient(ACCOUNT, SLOTS, GRID);
        var root = l.bindPinned(new LimitPolicy("r", 1, 2, 60), 1);
        var b = l.newBatch();
        long[] keys = collide();
        b.add(q, keys[1]);
        b.add(q, keys[0]);
        b.add(q, keys[1]);
        b.add(root, 1);
        require(b.checkNanos(0) == 0);
        for (long k : keys) {
            require(q.checkNanos(k, 0) == P);
        }
        b.add(q, keys[0]);
        b.add(q, 23456789);
        b.add(root, 1);
        require(b.checkNanos(0) > 0);
        require(q.checkNanos(23456789, 0) == 0);
        require(root.checkNanos(1, 0) == 0);
        b.add(q, 999999);
        b.add(root, 1);
        require(b.checkNanos(0) > 0);
        require(q.checkNanos(999999, 0) == 0);

        // Generic path with alternatives and a newer shared root.
        var l2 = limiter();
        var k = l2.bindQuotient(ACCOUNT, SLOTS, 0);
        var r = l2.bindPinned(new LimitPolicy("r", 1, 2, 60), 1);
        var a = l2.newBatch();
        a.addAlternative(k, keys[0], k, keys[1]);
        a.add(r, 1);
        require(a.checkNanos(5) == 0);
        require(k.checkNanos(keys[0], 5) == P);
        require(k.checkNanos(keys[1], 5) == 0);
        require(r.checkNanos(1, P + 3) == 0);
        a.add(k, keys[0]);
        a.add(r, 1);
        require(a.checkNanos(P) == 2);
        a.add(k, keys[0]);
        a.add(r, 1);
        require(a.checkNanos(P + 5) == 0);
        // Re-prepare the key at the newer root time.
        require(r.checkNanos(1, 3 * P) == 0);
        a.add(k, keys[0]);
        a.add(r, 1);
        require(a.checkNanos(P + 6) == 0);
        require(k.checkNanos(keys[0], 3 * P) == P);
    }

    static void clocks() {
        for (int grid : new int[]{0, GRID}) {
            var l = limiter();
            var q = l.bindQuotient(ACCOUNT, SLOTS, grid);
            var rand = new SplittableRandom(624);
            long time = Long.MAX_VALUE - P / 2;
            if (grid != 0) {
                time -= Math.floorMod(time, grid);
            }
            long[] ids = {0, -1, Long.MIN_VALUE, Long.MAX_VALUE, 1, 2, 3, 4};
            for (int j = 0; j < 32; j++) {
                for (long id : ids) {
                    require(q.checkNanos(id, time) == 0);
                }
                for (long id : ids) {
                    require(q.checkNanos(id, time + P - 1) == 1);
                }
                time += P;
            }
            if (grid == 0) {
                for (int i = 0; i < 3000; i++) {
                    time += rand.nextLong(1000000L);
                    long id = rand.nextLong();
                    require(q.checkNanos(id, time) == 0);
                    require(q.checkNanos(id, time + P - 1) == 1);
                    require(q.checkNanos(id, time + P) == 0);
                    time += 2 * P;
                }
            }
        }
        var l = limiter();
        var q = l.bindQuotient(ACCOUNT, SLOTS, 0);
        // A saturated stripe must retain its live keys across page slides.
        var winners = new ArrayList<Long>();
        for (long i = 0; i < 500000; i++) {
            if ((PrimitiveHotCache.mix(i) & 63) == 0 && q.checkNanos(i, 0) == 0) {
                winners.add(i);
            }
        }
        require(winners.size() > 1000 && winners.size() <= SLOTS / 64);
        for (int t = 1; t <= 9; t++) {
            for (long k : winners) {
                require(q.checkNanos(k, t * P - 1) == 1);
            }
            for (long k : winners) {
                require(q.checkNanos(k, t * P) == 0);
            }
        }
        System.out.println("retained on saturated stripe " + winners.size());
    }

    static void race(int capacity) throws Exception {
        var l = limiter();
        var key = l.bindQuotient(ACCOUNT, capacity, GRID);
        var root = l.bindPinned(new LimitPolicy("root", 1, 30000, 60), -1);
        var seen = new AtomicIntegerArray(40000);
        ExecutorService exec = Executors.newFixedThreadPool(4);
        var ready = new CyclicBarrier(4);
        List<Future<Integer>> jobs = new ArrayList<>();
        try {
            for (int k = 0; k < 4; k++) {
                int offset = 10000 * k;
                jobs.add(exec.submit(() -> {
                    var b = l.newBatch();
                    int yes = 0;
                    ready.await();
                    for (int i = 0; i < 40000; i++) {
                        int id = (i + offset) % 40000;
                        b.add(key, id);
                        b.add(root, -1);
                        if (b.checkNanos(0) == 0) {
                            require(seen.incrementAndGet(id) == 1);
                            yes++;
                        }
                    }
                    return yes;
                }));
            }
            int paid = 0;
            for (var j : jobs) {
                paid += j.get(90, TimeUnit.SECONDS);
            }
            require(paid == 30000);
            int placement = 0;
            for (int i = 0; i < 40000; i++) {
                require(l.isHot(i) == (seen.get(i) == 1));
                boolean accepted = key.checkNanos(i, 0) == 0;
                if (seen.get(i) == 1) {
                    require(!accepted);
                }
                if (seen.get(i) == 0 && !accepted) {
                    require(!l.isHot(i));
                    placement++;
                }
            }
            System.out.println("slots " + capacity + " root " + paid + " unpaid placements " + placement);
            if (capacity >= 1000000) {
                require(placement == 0);
            }
        } finally {
            exec.shutdownNow();
        }
    }

    public static void main(String[] args) throws Exception {
        policies();
        collisions();
        clocks();
        race(200000);
        race(1000000);
        System.out.println("passed");
    }
}
