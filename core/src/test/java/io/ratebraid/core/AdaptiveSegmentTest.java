package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdaptiveSegmentTest {
    @Test
    void earlierCommitCanMoveThePreparedKeyAndReuseItsOldSlot() {
        var tier = new LifecycleExactTier(4, true, new SharedExactMemory(4, 4, true), 4);
        for (int key = 0; key < 8; key++) {
            assertTrue(tier.commitSegmented(key, tier.starts(key), key == 4 ? 5 : 100, 7, 0, 0));
        }
        long starts = tier.starts(7);
        int position = tier.locate(7, starts, 6, 0);
        assertEquals(7, position);
        long version = tier.version();
        assertTrue(tier.commitSegmented(8, tier.starts(8), 105, 8, 6, 0));
        assertEquals(8, tier.key(position));
        assertTrue(tier.commitPrepared(7, starts, 110, 9, 6, 0, version, position));
        assertEquals(110, tier.deadline(tier.find(7, 6, 0)));
        assertEquals(105, tier.deadline(tier.find(8, 6, 0)));
        assertEquals(8, tier.residue(position));
    }

    @Test
    void staleMissCannotExtendFullChainAndRecoveryReopensIt() {
        var pool = new SharedExactMemory(36, 4, true);
        var tier = new LifecycleExactTier(36, true, pool, 4);
        for (int i = 0; i < 4; i++) {
            assertTrue(tier.commitSegmented(i, tier.starts(i), 100, 0, 0, 0));
        }
        long key = 4;
        for (int depth = 0; depth < 31; depth++) {
            key = collision(tier, key, depth);
            assertTrue(tier.commitSegmented(key, tier.starts(key), 100, 0, 0, 0));
        }
        long pending = collision(tier, key, 31);
        long version = tier.version();
        long tail = collision(tier, pending, 31);
        assertTrue(tier.commitSegmented(tail, tier.starts(tail), 5, 0, 0, 0));
        assertFalse(tier.commitPrepared(pending, tier.starts(pending), 101, 0, 0, 0, version, ~31));
        assertTrue(pool.borrow() >= 0); // Another stripe takes the final page.
        assertEquals(~32, tier.locate(pending, tier.starts(pending), 5, 0));
        assertTrue(tier.commitSegmented(pending, tier.starts(pending), 105, 0, 5, 0));
        assertEquals(32, tier.liveSharedSlots(5, 0));
        assertEquals(105, tier.deadline(tier.find(pending, 5, 0)));
    }

    private static long collision(LifecycleExactTier tier, long after, int depth) {
        for (long key = after + 1; key < after + 4096; key++) {
            if (tier.locate(key, tier.starts(key), 0, 0) == ~depth) {
                return key;
            }
        }
        throw new AssertionError("no key for target chain");
    }

    @Test
    void expiredMatchUsesTheOverflowEstimateAndRefreshesInPlace() {
        var limiter = RatebraidLimiter.builder().withPolicies(List.of()).withShardCapacity(16)
                .withSketch(1, 1).withAdaptiveSegmentedExactMemory(4, 4, 4).build();
        var account = limiter.bind(new LimitPolicy("user", 1, 1, 60));
        for (int i = 0; i < 8; i++) {
            assertEquals(0, account.checkNanos(i, 0));
        }
        assertEquals(0, account.checkNanos(8, 500_000_000L));
        assertEquals(500_000_000L, account.checkNanos(7, 1_000_000_000L));
        assertEquals(0, account.checkNanos(7, 1_500_000_000L));
        assertEquals(1, limiter.liveSharedExactSlots());
        assertEquals(1_000_000_000L, account.checkNanos(7, 1_500_000_000L));
    }

    @Test
    void rebaseAndFractionalBoundaryKeepSweepHintConservative() {
        var pool = new SharedExactMemory(4, 4, true);
        var tier = new LifecycleExactTier(4, true, pool, 4);
        for (int i = 0; i < 5; i++) {
            assertTrue(tier.commitSegmented(i, tier.starts(i), 123, 9, 0, 0));
        }
        assertFalse(tier.reclaimOne(122, 999));
        tier.rebase(120);
        assertFalse(tier.reclaimOne(3, 8));
        assertTrue(tier.reclaimOne(3, 9));
        assertEquals(1, pool.availablePages());
    }

    private static long[] stripe(int index) {
        long[] keys = new long[36];
        int n = 0;
        for (long k = 0; n < keys.length; k++) {
            if ((PrimitiveHotCache.mix(k) & 1) == index) {
                keys[n++] = k;
            }
        }
        return keys;
    }

    @Test
    void pagesFollowDemandWithoutMovingLiveDebtOrAnotherPolicyBudget() {
        var limiter = RatebraidLimiter.builder().withPolicies(List.of()).withMaxPolicies(2)
                .withSketch(4, 256).withShardCapacity(32).withAdaptiveSegmentedExactMemory(64, 8, 4).build();
        var a = limiter.bind(new LimitPolicy("a", 1, 1, 60));
        var b = limiter.bind(new LimitPolicy("b", 1, 1, 60));
        long[] left = stripe(0);
        long[] right = stripe(1);
        for (long key : left) {
            assertEquals(0, a.checkNanos(key, 0));
        }
        assertEquals(8, limiter.availableSharedExactPages());
        for (int i = 0; i < 5; i++) {
            assertEquals(0, a.checkNanos(right[i], 0));
        }
        assertEquals(8, limiter.availableSharedExactPages());
        assertTrue(a.checkNanos(right[4], 0) > 0);
        for (long key : left) {
            assertEquals(0, b.checkNanos(key, 500_000_000L));
        }
        assertEquals(0, limiter.availableSharedExactPages());
        assertEquals(8, limiter.reclaimSharedExactMemory(1_000_000_000L, 128));
        for (long key : right) {
            assertEquals(0, a.checkNanos(key, 1_000_000_000L));
        }
        assertEquals(0, limiter.availableSharedExactPages());
        for (long key : left) {
            assertEquals(500_000_000L, b.checkNanos(key, 1_000_000_000L));
        }
        assertEquals(16, limiter.reclaimSharedExactMemory(2_000_000_000L, 128));
    }

    @Test
    void concurrentStripesCannotOverdrawThePolicyOrEscrowRoute() throws Exception {
        var clock = new AtomicLong();
        var limiter = RatebraidLimiter.builder().withPolicies(List.of()).withMaxPolicies(2)
                .withSketch(4, 128).withShardCapacity(64).withAdaptiveSegmentedExactMemory(128, 16, 4)
                .withIncrementalPairEscrow(4).withEscrowClock(clock::get).build();
        var user = limiter.bind(new LimitPolicy("account", 1, 1, 60));
        var route = limiter.bindPinned(new LimitPolicy("root", 256, 256, 60), 0);
        var workers = Executors.newFixedThreadPool(5);
        try {
            for (int round = 1; round <= 8; round++) {
                clock.addAndGet(1_000_000_000L);
                limiter.reclaimSharedExactMemory(0, 512);
                assertEquals(32, limiter.availableSharedExactPages());
                var hits = new AtomicIntegerArray(512);
                var barrier = new CyclicBarrier(5);
                var futures = new ArrayList<Future<Integer>>();
                for (int w = 0; w < 5; w++) {
                    int id = w;
                    futures.add(workers.submit(() -> {
                        var batch = limiter.newBatch(id % 4);
                        barrier.await();
                        int allowed = 0;
                        for (int i = 0; i < 512; i++) {
                            if (id == 4) {
                                limiter.reclaimSharedExactMemory(Long.MAX_VALUE, 2);
                            } else {
                                int key = (i + id * 97) % 512;
                                batch.add(user, key);
                                batch.add(route, 0);
                                if (batch.checkNanos(0) == 0) {
                                    assertEquals(1, hits.incrementAndGet(key));
                                    allowed++;
                                }
                            }
                        }
                        return allowed;
                    }));
                }
                int granted = 0;
                for (var future : futures) {
                    granted += future.get(15, TimeUnit.SECONDS);
                }
                assertEquals(16, limiter.availableSharedExactPages());
                assertTrue(granted > 0 && granted <= 256);
                while (granted < 257 && route.checkNanos(0, 0) == 0) {
                    granted++;
                }
                assertEquals(256, granted);
            }
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void rejectPartialPageAndResetAdaptiveFlagWhenReconfigured() {
        assertThrows(IllegalArgumentException.class, () -> RatebraidLimiter.builder()
                .withShardCapacity(33).withAdaptiveSegmentedExactMemory(32, 8, 4).build());
        RatebraidLimiter.builder().withShardCapacity(33).withAdaptiveSegmentedExactMemory(32, 8, 4)
                .withSegmentedExactMemory(32, 8, 4).build();
    }
}
