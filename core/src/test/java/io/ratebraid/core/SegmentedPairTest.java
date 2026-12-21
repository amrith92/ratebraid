package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SegmentedPairTest {
    private static final long SECOND = 1_000_000_000L;

    private static RatebraidLimiter.Builder builder() {
        return RatebraidLimiter.builder().withPolicies(List.of()).withShardCapacity(16)
                .withSketch(2, 1).withSegmentedExactMemory(4, 4, 4);
    }

    private static long pair(RatebraidLimiter.AdmissionBatch batch, RatebraidLimiter.Budget route,
                             RatebraidLimiter.Budget user, long key, long now) {
        batch.add(user, key);
        batch.add(route, 0);
        return batch.checkNanos(now);
    }

    @Test
    void staticFastRefillReleasesIdlePageEvenWhenAllNewPairsAreRejected() {
        var limiter = builder().build();
        var route = limiter.bindPinned(new LimitPolicy("route", 1, 8, 60), 0);
        var user = limiter.bind(new LimitPolicy("user", 1, 1, 60));
        var batch = limiter.newBatch();
        for (int i = 1; i <= 8; i++) {
            assertEquals(0, pair(batch, route, user, i, 0));
        }
        assertEquals(0, limiter.availableSharedExactPages());
        assertEquals(0, route.checkNanos(0, SECOND));
        for (int i = 0; i < 64; i++) {
            assertTrue(pair(batch, route, user, 42, SECOND + i) > 0);
        }
        assertEquals(1, limiter.availableSharedExactPages());
        assertEquals(0, user.checkNanos(42, SECOND + 64));
    }

    @Test
    void escrowRejectsSpeculativeMaintenanceTimeAndPreservesPackedObservations() {
        var clock = new AtomicLong();
        var limiter = builder().withIncrementalPairEscrow(2).withEscrowClock(clock::get).build();
        var route = limiter.bindPinned(new LimitPolicy("route", 32, 32, 60), 0);
        var user = limiter.bind(new LimitPolicy("user", 0.5, 1, 60));
        var batch = limiter.newBatch(0);
        clock.set(SECOND);
        for (int i = 1; i <= 9; i++) {
            assertEquals(0, pair(batch, route, user, i, Long.MAX_VALUE));
        }
        // The ninth key spilled into a one-cell sketch. Observations share
        // that cell but must never change its deadline or fractional residue.
        assertEquals(9, limiter.sketchEstimate(5));
        assertEquals(4, limiter.liveSharedExactSlots());
        assertEquals(0, limiter.reclaimSharedExactMemory(100 * SECOND, 256));
        for (int i = 1; i <= 9; i++) {
            assertEquals(2 * SECOND, pair(batch, route, user, i, 0));
        }
        clock.set(3 * SECOND - 1);
        assertEquals(0, limiter.reclaimSharedExactMemory(0, 256));
        assertEquals(1, pair(batch, route, user, 5, 0));
        clock.incrementAndGet();
        assertEquals(1, limiter.reclaimSharedExactMemory(0, 256));
        assertEquals(0, pair(batch, route, user, 5, 0));
    }

    @Test
    void noPartialSpendAcrossDonorFallbackAndSingleKeyCompetition() throws Exception {
        var clock = new AtomicLong();
        var limiter = builder().withSketch(4, 1024).withSegmentedExactMemory(16, 4, 4)
                .withIncrementalPairEscrow(4).withEscrowClock(clock::get).build();
        var route = limiter.bindPinned(new LimitPolicy("route", 64, 64, 60), 0);
        var user = limiter.bind(new LimitPolicy("user", 1, 1, 60));
        var spent = new AtomicIntegerArray(33);
        clock.set(SECOND);
        var batch = limiter.newBatch(0);
        for (int i = 1; i <= 20; i++) {
            assertEquals(0, pair(batch, route, user, i, 0));
            spent.incrementAndGet(i);
        }
        assertTrue(limiter.escrowStats().slowAllowed() > 0);
        var executor = Executors.newFixedThreadPool(5);
        int pairs = 20;
        try {
            var tasks = new ArrayList<Future<Integer>>();
            for (int w = 0; w < 5; w++) {
                int worker = w;
                tasks.add(executor.submit(() -> {
                    var local = limiter.newBatch(worker % 4);
                    int grants = 0;
                    for (int i = 0; i < 2000; i++) {
                        int key = 1 + (i + worker) % 32;
                        if (worker == 4) {
                            limiter.reclaimSharedExactMemory(Long.MAX_VALUE, 2);
                            if (user.checkNanos(key, 0) == 0) {
                                assertEquals(1, spent.incrementAndGet(key));
                            }
                        } else if (pair(local, route, user, key, 0) == 0) {
                            assertEquals(1, spent.incrementAndGet(key));
                            grants++;
                        }
                    }
                    return grants;
                }));
            }
            for (var future : tasks) {
                pairs += future.get(15, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }
        int residual = 0;
        while (residual < 65 && route.checkNanos(0, 0) == 0) {
            residual++;
        }
        assertEquals(64, pairs + residual);
        var fresh = limiter.bind(new LimitPolicy("fresh", 1, 1, 60));
        assertTrue(pair(batch, route, fresh, 1234, 0) > 0);
        assertEquals(0, fresh.checkNanos(1234, 0));
    }

    @Test
    void incompatibleModesFailDuringConstruction() {
        assertThrows(IllegalArgumentException.class, () -> builder().withLeasedQuotaShare(1).build());
        assertThrows(IllegalArgumentException.class, () -> builder().withAsyncPairEscrow(2).build());
        assertThrows(IllegalArgumentException.class, () -> builder().withCertifiedPairEscrow(2).build());
    }
}
