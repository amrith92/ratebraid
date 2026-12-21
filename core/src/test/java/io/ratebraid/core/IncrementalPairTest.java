package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IncrementalPairTest {
    private static final long SECOND = 1_000_000_000L;

    private static RatebraidLimiter.Builder builder(AtomicLong clock) {
        return RatebraidLimiter.builder().withPolicies(List.of()).withEscrowClock(clock::get)
                .withShardCapacity(1024).withSketch(4, 65536);
    }

    private static long pair(RatebraidLimiter.AdmissionBatch batch, RatebraidLimiter.Budget route,
                             RatebraidLimiter.Budget user, long key, boolean reverse) {
        if (reverse) {
            batch.add(user, key);
            batch.add(route, 42);
        } else {
            batch.add(route, 42);
            batch.add(user, key);
        }
        return batch.checkNanos(Long.MAX_VALUE);
    }

    @Test
    void matchesGenericRetriesBalancesAndStatsWithReclaimAndWrap() {
        var clock = new AtomicLong(Long.MAX_VALUE - SECOND);
        var a = builder(clock).withIncrementalPairEscrow(4).withSketch(1, 1).withEmptyStart(true).build();
        var b = builder(clock).withIncrementalEscrow(4).withSketch(1, 1).withEmptyStart(true)
                .withConservationLedger().build();
        var root = new LimitPolicy("route", 1000.75, 96, 60);
        var child = new LimitPolicy("user", 850.25, 64, 60);
        var ar = a.bindPinned(root, 42);
        var br = b.bindPinned(root, 42);
        var au = a.bind(child);
        var bu = b.bind(child);
        var ab = new RatebraidLimiter.AdmissionBatch[4];
        var bb = new RatebraidLimiter.AdmissionBatch[4];
        for (int w = 0; w < 4; w++) {
            ab[w] = a.newBatch(w);
            bb[w] = b.newBatch(w);
        }
        var random = new SplittableRandom(715);
        for (int i = 0; i < 30000; i++) {
            clock.addAndGet(i % 250 == 0 ? SECOND / 10 : random.nextLong(950000));
            int w = i % 10 == 0 ? random.nextInt(4) : 0;
            long key = random.nextInt(5);
            if (i % 41 == 0) {
                assertEquals(bu.checkNanos(key, 0), au.checkNanos(key, 0));
            } else if (i % 13 == 0) {
                ab[w].add(ar, 42);
                bb[w].add(br, 42);
                assertEquals(bb[w].checkNanos(0), ab[w].checkNanos(0));
            } else {
                assertEquals(pair(bb[w], br, bu, key, i % 2 == 0), pair(ab[w], ar, au, key, i % 2 == 0));
            }
            if (i % 100 == 0) {
                assertArrayEquals(b.escrowBalances(), a.escrowBalances());
            }
        }
        assertEquals(b.escrowStats(), a.escrowStats());
        assertArrayEquals(b.escrowBalances(), a.escrowBalances());
        assertTrue(a.escrowStats().slowAllowed() > 0);
        assertTrue(a.escrowStats().denied() > 0);
    }

    @Test
    void exhaustedKeyAvoidsBorrowingAndExhaustedRoutePreservesKey() {
        var clock = new AtomicLong();
        var limiter = builder(clock).withIncrementalPairEscrow(4).build();
        var route = limiter.bindPinned(new LimitPolicy("route", 32, 32, 60), 42);
        var user = limiter.bind(new LimitPolicy("user", 1, 8, 60));
        var batch = limiter.newBatch(0);
        assertTrue(route.isEscrowed(42));
        clock.set(SECOND);
        for (int i = 0; i < 8; i++) {
            assertEquals(0, pair(batch, route, user, 1, true));
        }
        long visits = limiter.escrowWorkerVisits();
        assertEquals(SECOND, pair(batch, route, user, 1, false));
        assertEquals(visits, limiter.escrowWorkerVisits());
        for (int i = 0; i < 24; i++) {
            assertEquals(0, pair(batch, route, user, 2 + i / 8, true));
        }
        assertTrue(limiter.escrowStats().slowAllowed() > 0);
        assertTrue(pair(batch, route, user, 5, false) > 0);
        for (int i = 0; i < 8; i++) {
            assertEquals(0, user.checkNanos(5, 0));
        }
        assertEquals(SECOND, user.checkNanos(5, 0));
    }

    @Test
    void exhaustedRouteCanRejectWhileKeyedStripeIsHeld() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var armed = new AtomicBoolean();
        var limiter = builder(new AtomicLong()).withCertifiedPairEscrow(4).withEscrowClock(() -> {
            if (armed.compareAndSet(true, false)) {
                entered.countDown();
                try {
                    if (!release.await(15, TimeUnit.SECONDS)) {
                        throw new AssertionError("timed out holding stripe");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(ex);
                }
            }
            return 0;
        }).build();
        var route = limiter.bindPinned(new LimitPolicy("route", 1, 32, 60), 42);
        var user = limiter.bind(new LimitPolicy("user", 1, 1, 60));
        var pool = Executors.newFixedThreadPool(2);
        try {
            armed.set(true);
            var owner = pool.submit(() -> user.checkNanos(7, 0));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var denial = pool.submit(() -> pair(limiter.newBatch(0), route, user, 7, false));
            assertEquals(SECOND, denial.get(5, TimeUnit.SECONDS).longValue());
            assertFalse(owner.isDone());
            release.countDown();
            assertEquals(0, owner.get(5, TimeUnit.SECONDS).longValue());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void fullGrantPublishesUntilExclusiveBoundaryAcrossWrap() {
        var clock = new AtomicLong(Long.MAX_VALUE - SECOND / 3);
        var limiter = builder(clock).withCertifiedPairEscrow(4).build();
        var route = limiter.bindPinned(new LimitPolicy("route", 4, 32, 60), 42);
        var user = limiter.bind(new LimitPolicy("user", 1, 1, 60));
        var batch = limiter.newBatch(0);
        assertEquals(SECOND / 4, pair(batch, route, user, 1, false));
        assertEquals(0, limiter.escrowWorkerVisits());
        clock.addAndGet(SECOND / 4);
        assertEquals(0, pair(batch, route, user, 1, true));
        long visits = limiter.escrowWorkerVisits();
        assertTrue(visits > 0);
        var balances = limiter.escrowBalances();
        clock.addAndGet(SECOND / 4 - 1);
        for (int i = 0; i < 1000; i++) {
            assertEquals(1, pair(batch, route, user, 2, i % 2 == 0));
        }
        assertEquals(visits, limiter.escrowWorkerVisits());
        assertArrayEquals(balances, limiter.escrowBalances());
        assertEquals(1001, limiter.escrowStats().cachedDenied());
        clock.incrementAndGet();
        assertEquals(0, pair(batch, route, user, 2, false));
        assertTrue(user.checkNanos(2, 0) > 0);
    }

    @Test
    void projectionIncludesFractionalRefillAndEveryUnborrowedDonor() {
        var clock = new AtomicLong();
        var limiter = builder(clock).withCertifiedPairEscrow(5).withMaxPolicies(2).build();
        var route = limiter.bindPinned(new LimitPolicy("route", 53.375, 80, 60), 42);
        var user = limiter.bind(new LimitPolicy("user", 100000, 100000, 60));
        var random = new SplittableRandom(440);
        int grants = 0;
        int rejects = 0;
        for (int i = 0; i < 6000; i++) {
            long now = clock.addAndGet(i % 300 == 0 ? SECOND : random.nextLong(20_000_000));
            long available = 0;
            for (var cell : limiter.escrowBalances()) {
                long earned = FixedPointQuota.earned(now - cell.last(), cell.rate(), cell.remainder(),
                        cell.cap() - cell.credit());
                available += cell.credit() + earned;
            }
            var batch = limiter.newBatch(i % 7 == 0 ? random.nextInt(5) : 0);
            boolean accepted = pair(batch, route, user, 1, i % 2 == 0) == 0;
            assertEquals(available >= SECOND, accepted);
            if (accepted) {
                grants++;
            } else {
                rejects++;
            }
        }
        assertTrue(grants > 1000 && rejects > 1000);
    }

    @Test
    void mandatoryShortCircuitDoesNotConsumeSiblingsOrMaskAnAlternative() {
        var clock = new AtomicLong();
        var limiter = builder(clock).withCertifiedPairEscrow(4).build();
        var empty = limiter.bindPinned(new LimitPolicy("empty", 1, 32, 60), 42);
        var full = limiter.bindPinned(new LimitPolicy("full", 8, 32, 60), 42);
        var keyed = limiter.bind(new LimitPolicy("keyed", 1, 1, 60));
        clock.set(SECOND / 8);
        var batch = limiter.newBatch(1);
        batch.add(full, 42);
        batch.add(keyed, 7);
        batch.add(empty, 42);
        assertTrue(batch.checkNanos(Long.MAX_VALUE) > 0);
        assertEquals(0, limiter.escrowWorkerVisits());
        batch.add(keyed, 7);
        batch.addAlternative(empty, 42, full, 42);
        assertEquals(0, batch.checkNanos(0));
        assertTrue(keyed.checkNanos(7, 0) > 0);
        assertTrue(full.checkNanos(42, 0) > 0);
    }

    @Test
    void contendedAliasedWorkersDebitExactlyOnce() throws Exception {
        var clock = new AtomicLong();
        verifyContended(clock, builder(clock).withIncrementalPairEscrow(4).build());
        clock.set(0);
        verifyContended(clock, builder(clock).withCertifiedPairEscrow(4).build());
    }

    private void verifyContended(AtomicLong clock, RatebraidLimiter limiter) throws Exception {
        var route = limiter.bindPinned(new LimitPolicy("route", 2000, 2000, 60), 42);
        var user = limiter.bind(new LimitPolicy("user", 1, 1024, 60));
        var barrier = new CyclicBarrier(8);
        var pool = Executors.newFixedThreadPool(8);
        var futures = new ArrayList<Future<int[]>>();
        clock.set(SECOND);
        try {
            for (int i = 0; i < 8; i++) {
                int worker = i;
                futures.add(pool.submit(() -> {
                    var batch = limiter.newBatch(worker % 2);
                    var accepted = new int[4];
                    barrier.await(10, TimeUnit.SECONDS);
                    for (int j = 0; j < 1500; j++) {
                        int key = (j + worker) % 4;
                        if (pair(batch, route, user, key, worker % 2 == 0) == 0) {
                            accepted[key]++;
                        }
                    }
                    return accepted;
                }));
            }
            int[] perKey = new int[4];
            for (var future : futures) {
                var accepted = future.get(20, TimeUnit.SECONDS);
                for (int key = 0; key < 4; key++) {
                    perKey[key] += accepted[key];
                }
            }
            int total = 0;
            for (int key = 0; key < 4; key++) {
                total += perKey[key];
                for (int j = perKey[key]; j < 1024; j++) {
                    assertEquals(0, user.checkNanos(key, 0));
                }
                assertTrue(user.checkNanos(key, 0) > 0);
            }
            assertEquals(2000, total);
            assertTrue(route.checkNanos(42, 0) > 0);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void leasedGenerationAndTinyBurstRetainFallbacks() {
        var clock = new AtomicLong();
        verifyLease(clock, builder(clock).withIncrementalPairEscrow(4).withLeasedQuotaShare(1).build());
        clock.set(0);
        verifyLease(clock, builder(clock).withCertifiedPairEscrow(4).withLeasedQuotaShare(1).build());
    }

    private void verifyLease(AtomicLong clock, RatebraidLimiter limiter) {
        var route = limiter.bindPinned(new LimitPolicy("route", 64, 64, 60), 42);
        var user = limiter.bind(new LimitPolicy("user", 100, 100, 60));
        var tiny = limiter.bindPinned(new LimitPolicy("tiny", 10, 2, 60), 42);
        assertFalse(tiny.isEscrowed(42));
        var batch = limiter.newBatch(0);
        limiter.installQuotaLease(1, 1, Duration.ofSeconds(3), 0);
        // Initialize both lazy generations. A denied account alone can
        // short-circuit reclaim before the route sees the new lease.
        assertTrue(route.checkNanos(42, 0) > 0);
        assertTrue(pair(batch, route, user, 9, false) > 0);
        clock.set(SECOND);
        assertEquals(0, pair(batch, route, user, 9, true));
        limiter.installQuotaLease(1, 2, Duration.ofSeconds(3), SECOND);
        assertTrue(pair(batch, route, user, 9, false) > 0);
    }
}
