package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicIntegerArray;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SharedExactMemoryTest {
    @Test
    void noCrossPolicyAliasAndNoReleaseOfFractionalDebt() {
        for (int pageSize : new int[]{4, 8, 16, 32, 64}) {
            var arena = new SharedExactMemory(pageSize, pageSize);
            var a = new LifecycleExactTier(pageSize, true, arena, 4);
            var b = new LifecycleExactTier(pageSize, true, arena, 4);
            int slotA = (int) a.starts(17);
            int slotB = (int) b.starts(17);
            assertTrue(a.put(slotA, 17, 5, 100));
            assertEquals(0, arena.availablePages());
            long other = 18;
            while ((int) a.starts(other) != slotA) {
                other++;
            }
            assertTrue(a.put(slotA + 1, other, 6, 0));
            assertFalse(b.put(slotB, 17, 7, 0));
            assertFalse(a.reclaimOne(5, 99));
            assertEquals(slotA, a.find(17, 5, 99));
            assertEquals(-1, b.find(17, 5, 99));
            // The first entry is recovered but a different entry is still live.
            assertFalse(a.reclaimOne(5, 100));
            assertTrue(a.reclaimOne(6, 0));
            assertEquals(1, arena.availablePages());
            assertTrue(b.put(slotB, 17, 7, 0));
            assertEquals(-1, a.find(17, 5, 100));
            assertEquals(slotB, b.find(17, 5, 100));
            assertEquals(7, b.deadline(slotB));
            assertEquals(0, b.residue(slotB));
        }
    }

    @Test
    void reserveIndependentEvenWhenPoolExhausted() {
        var arena = new SharedExactMemory(64);
        var a = new LifecycleExactTier(64, false, arena, 4);
        var b = new LifecycleExactTier(64, false, arena, 4);
        assertTrue(a.put((int) a.starts(8), 8, 99, 0));
        assertTrue(b.put(0, 8, 5, 0));
        assertFalse(a.reclaimOne(5, 0));
        assertEquals(0, b.find(8, 1, 0));
        assertEquals(99, a.deadline((int) a.starts(8)));
    }

    @Test
    void concurrentOwnersAndMaintenanceConserveAtomicBudgets() throws Exception {
        concurrentOwners(false, false);
        concurrentOwners(true, false);
        concurrentOwners(true, true);
    }

    private void concurrentOwners(boolean segmented, boolean rotating) throws Exception {
        var builder = RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4, 64).withShardCapacity(16);
        if (rotating) {
            builder.withRotatingOverflow();
        }
        var limiter = (segmented ? builder.withSegmentedExactMemory(64, 4, 64)
                : builder.withSharedExactMemory(64, 4)).build();
        var one = new LimitPolicy("one", 1, 1, 1);
        var two = new LimitPolicy("two", 1, 1, 1);
        var a = limiter.bind(one);
        var b = limiter.bind(two);
        long now = 1_000_000_000L;
        ExecutorService workers = Executors.newFixedThreadPool(4);
        try {
            var successes = new AtomicIntegerArray(1001);
            var futures = new ArrayList<Future<Integer>>();
            for (int i = 0; i < 4; i++) {
                futures.add(workers.submit(() -> {
                    var batch = limiter.newBatch();
                    int grants = 0;
                    for (int j = 1; j <= 1000; j++) {
                        batch.add(a, j);
                        batch.add(b, j);
                        if (batch.checkNanos(now) == 0) {
                            assertEquals(1, successes.incrementAndGet(j));
                            grants++;
                        }
                        limiter.reclaimSharedExactMemory(now, 2);
                    }
                    return grants;
                }));
            }
            int total = 0;
            for (Future<Integer> future : futures) {
                total += future.get();
            }
            assertTrue(total > 0 && total <= 1000);
        } finally {
            workers.shutdownNow();
        }
        // Explicit maintenance advances only in the admission clock domain.
        limiter.reclaimSharedExactMemory(now + 2_000_000_000L, 4096);
        assertEquals(1, limiter.availableSharedExactPages());
        assertEquals(0, a.checkNanos(20_000, now + 2_000_000_000L));
        // A denied composed check must not consume the other budget.
        var batch = limiter.newBatch();
        batch.add(a, 20_000);
        batch.add(b, 20_000);
        assertTrue(batch.checkNanos(now + 2_000_000_000L) > 0);
        assertEquals(0, b.checkNanos(20_000, now + 2_000_000_000L));
    }
    private record Credit(long units, long now) {
    }

    private static final class Oracle {
        final long cap;
        final long rate;
        final HashMap<Long, Credit> state = new HashMap<>();

        Oracle(int burst, int rateQuarter) {
            cap = burst * 4_000_000_000L;
            rate = rateQuarter;
        }

        void debit(long key, long now) {
            Credit c = state.get(key);
            long available = c == null ? cap : Math.min(cap, c.units + (now - c.now) * rate);
            assertTrue(available >= 4_000_000_000L, "unsafe exact-credit debit");
            state.put(key, new Credit(available - 4_000_000_000L, now));
        }
    }

    @Test
    void fractionalRandomizedMigrationAndIdleReclamation() {
        for (int pageSize : new int[]{4, 16, 64}) {
            migration(pageSize, false);
            migration(pageSize, true);
        }
    }

    private void migration(int pageSize, boolean segmented) {
        var builder = RatebraidLimiter.builder().withPolicies(List.of()).withSketch(2, 8)
                .withShardCapacity(64);
        var limiter = (segmented ? builder.withSegmentedExactMemory(64, 16, pageSize)
                : builder.withSharedExactMemory(64, 16, pageSize)).build();
        var a = limiter.bind(new LimitPolicy("a", .25, 3, 60));
        var b = limiter.bind(new LimitPolicy("b", 2.5, 2, 60));
        var oa = new Oracle(3, 1);
        var ob = new Oracle(2, 10);
        var random = new SplittableRandom(701 + pageSize);
        var batch = limiter.newBatch();
        long now = 1_000_000_000L;
        int accepted = 0;
        for (int i = 0; i < 100_000; i++) {
            now += random.nextInt(100_000_000);
            if (i % 1000 == 0) {
                now += 20_000_000_000L;
                limiter.reclaimSharedExactMemory(now, 32 * 64 / pageSize);
            }
            long k = random.nextInt(120) - 60L;
            long q = random.nextInt(120) - 60L;
            batch.add(a, k);
            batch.add(b, q);
            if (i % 3 == 0) {
                batch.add(a, k);
            }
            if (batch.checkNanos(now) == 0) {
                oa.debit(k, now);
                ob.debit(q, now);
                accepted++;
            }
        }
        assertTrue(accepted > 0);
    }

    @Test
    void aHoleOnTheFirstPageEvacuatesTheTailWithFractionalDebt() {
        for (int page : new int[]{4, 8, 16, 32, 64}) {
            var pool = new SharedExactMemory(page * 2, page, true);
            var a = new LifecycleExactTier(page * 2, true, pool, 4);
            var b = new LifecycleExactTier(page * 2, true, pool, 4);
            for (int i = 0; i <= page + 4; i++) {
                assertTrue(a.commitSegmented(i, a.starts(i), i == 5 ? 5 : 9, i, 0, 0));
            }
            assertEquals(0, pool.availablePages());
            assertFalse(a.reclaimOne(5, 4));
            assertEquals(page + 1, a.liveSharedSlots(5, 4));
            for (int i = 0; i < 3 && pool.availablePages() == 0; i++) {
                a.reclaimOne(5, 5);
            }
            assertEquals(1, pool.availablePages());
            assertEquals(-1, a.find(5, 5, 5));
            int moved = a.find(page + 4, 5, 5);
            assertEquals(5, moved);
            assertEquals(9, a.deadline(moved));
            assertEquals(page + 4, a.residue(moved));
            for (int i = 0; i <= 4; i++) {
                assertTrue(b.commitSegmented(i, b.starts(i), 30, 0, 0, 0));
            }
            assertEquals(-1, b.find(page + 4, 0, 0));
            a.rebase(8);
            assertEquals(1, a.deadline(moved));
            assertEquals(page + 4, a.residue(moved));
            assertTrue(a.reclaimOne(2, 0));
            assertEquals(30, b.deadline(b.find(4, 0, 0)));
            assertEquals(1, pool.availablePages());
        }
    }

    @Test
    void packedIndexSurvivesRepeatedInteriorRemovalsAndPageReuse() {
        var pool = new SharedExactMemory(128, 8, true);
        var tier = new LifecycleExactTier(127, true, pool, 4);
        var rng = new SplittableRandom(2007);
        var deadlines = new HashMap<Long, Long>();
        for (long now = 0; now < 2000; now++) {
            for (int i = 0; i < 20; i++) {
                long key = rng.nextInt(250) - 125L;
                long deadline = now + 1 + rng.nextInt(18);
                if (tier.commitSegmented(key, tier.starts(key), deadline, 1, now, 0)) {
                    deadlines.put(key, deadline);
                }
            }
            for (int i = 0; i < 4; i++) {
                tier.reclaimOne(now, 0);
            }
            for (var entry : deadlines.entrySet()) {
                int slot = tier.find(entry.getKey(), now, 0);
                if (entry.getValue() >= now) {
                    assertTrue(slot >= 0);
                    assertEquals(entry.getValue().longValue(), tier.deadline(slot));
                    assertEquals(1, tier.residue(slot));
                } else {
                    assertEquals(-1, slot);
                }
            }
        }
        for (int i = 0; i < 16; i++) {
            tier.reclaimOne(3000, 0);
        }
        assertEquals(16, pool.availablePages());
    }

    @Test
    void unsupportedModesRejectedBeforeUse() {
        assertThrows(IllegalArgumentException.class, () -> RatebraidLimiter.builder()
                .withShardCapacity(65536 * 64).withSegmentedExactMemory(64, 256, 16).build());
        assertThrows(IllegalArgumentException.class, () -> RatebraidLimiter.builder()
                .withSharedExactMemory(64, 256).withLeasedQuotaShare(1).build());
        assertThrows(IllegalArgumentException.class, () -> RatebraidLimiter.builder()
                .withSharedExactMemory(64, 256).withLocalEscrow(2, 0, false).build());
        assertThrows(IllegalArgumentException.class, () -> RatebraidLimiter.builder()
                .withSharedExactMemory(64, 256, 12).build());
    }

}
