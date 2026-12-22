package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static io.ratebraid.core.FixedPointQuota.ONE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FineOverflowTest {
    private RatebraidLimiter.Builder builder(int slots) {
        return RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4, 32)
                .withShardCapacity(16).withSegmentedExactMemory(4, 4, 4).withFineGrainedOverflow(slots);
    }

    @Test
    void expiryIsIndividualEvenWithANewerSpillAndRejectedComposition() {
        var limiter = builder(2).build();
        var a = limiter.bind(new LimitPolicy("a", .25, 1, 60));
        var b = limiter.bind(new LimitPolicy("b", 1, 2, 60));
        for (int i = 1; i <= 9; i++) {
            assertEquals(0, a.checkNanos(i, 1));
        }
        // Select a distinct tag without depending on a random salt.
        int later = 10;
        while (a.checkNanos(later, 101) != 0) {
            assertTrue(++later < 100);
        }
        var batch = limiter.newBatch();
        batch.add(a, 9);
        batch.add(b, 9);
        assertEquals(1, batch.checkNanos(4 * ONE));
        assertEquals(0, b.checkNanos(9, 4 * ONE));
        assertEquals(0, b.checkNanos(9, 4 * ONE));
        assertEquals(0, a.checkNanos(9, 4 * ONE + 1));
        assertEquals(100, a.checkNanos(later, 4 * ONE + 1));
        assertEquals(0, a.checkNanos(later, 4 * ONE + 101));
    }

    @Test
    void collisionsAndRebaseRetainTheLastFractionAndIsolateOwners() {
        var pool = new FineOverflow.Arena(1);
        var a = new FineOverflow(pool);
        var b = new FineOverflow(pool);
        assertTrue(a.store(1, ONE, 7, 0, 7));
        assertTrue(a.store(1, ONE, 8, 0, 8));
        assertTrue(a.store(1, ONE, 6, 0, 6));
        assertEquals(0, b.find(1));
        a.rebase(ONE);
        for (int i = 0; i < 64; i++) {
            a.sweep(0, 7);
        }
        assertEquals(8, a.residue(a.find(1)));
        assertTrue(!b.store(1, ONE, 0, 0, 0));
        for (int i = 0; i < 64; i++) {
            a.sweep(0, 8);
        }
        assertTrue(b.store(1, ONE, 0, 0, 0));
        assertEquals(0, a.find(1));
        assertEquals(ONE, b.deadline(b.find(1)));
    }

    @Test
    void observationsExpireIndependentlyOfDebt() {
        var limiter = builder(8).withSliceWindow(Duration.ofNanos(10)).build();
        var a = limiter.bind(new LimitPolicy("a", .25, 1, 60));
        assertEquals(0, a.checkNanos(71, 9));
        assertEquals(1, limiter.sketchEstimate(71));
        assertEquals(4 * ONE - 1, a.checkNanos(71, 10));
        assertEquals(0, limiter.sketchEstimate(71));
        assertEquals(0, a.checkNanos(71, 4 * ONE + 9));
        assertEquals(1, limiter.sketchEstimate(71));
        assertThrows(IllegalArgumentException.class, () -> builder(0));
        assertThrows(IllegalArgumentException.class, () -> builder(65536));
        assertThrows(IllegalArgumentException.class, () -> RatebraidLimiter.builder()
                .withFineGrainedOverflow(5).build());
    }

    @Test
    void concurrentOwnersReuseTinyArenaWithoutEarlyRefill() throws Exception {
        runConcurrent(builder(31).build());
        runConcurrent(builder(30).withGroupedOverflow(30).build());
    }

    private void runConcurrent(RatebraidLimiter limiter) throws Exception {
        var workers = Executors.newFixedThreadPool(4);
        var futures = new ArrayList<Future<Integer>>();
        try {
            for (int thread = 0; thread < 4; thread++) {
                int seed = thread;
                var a = limiter.bind(new LimitPolicy("owner" + seed, 2.5, 1, 60));
                futures.add(workers.submit(() -> {
                    var last = new HashMap<Long, Long>();
                    var random = new SplittableRandom(seed);
                    long now = Long.MAX_VALUE - ONE;
                    int accepted = 0;
                    for (int i = 0; i < 100_000; i++) {
                        now += random.nextInt(600_000);
                        long key = random.nextLong(1, 2500);
                        if (a.checkNanos(key, now) == 0) {
                            Long old = last.put(key, now);
                            assertTrue(old == null || now - old >= 400_000_000L);
                            accepted++;
                        }
                    }
                    return accepted;
                }));
            }
            for (var future : futures) {
                assertTrue(future.get() > 1000);
            }
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void groupedExpiryWaitsForTheLastLaneButLookupUsesEachDeadline() {
        var pool = new FineOverflow.Arena(6, true);
        var a = new FineOverflow(pool);
        var b = new FineOverflow(pool);
        for (int tag = 1; tag <= 6; tag++) {
            assertTrue(a.append(tag, ONE, tag, 0, tag));
            assertEquals(tag, a.residue(a.lookup(tag)));
        }
        assertTrue(!a.append(7, 2 * ONE, 2, ONE, 2));
        a.sweep(ONE, 2);
        assertTrue(!b.append(7, ONE, 1, 0, 1));
        assertTrue(a.append(7, 2 * ONE, 3, ONE, 3));
        assertEquals(0, a.lookup(1));
        assertEquals(0, a.lookup(2));
        assertEquals(0, a.lookup(3));
        assertEquals(4, a.residue(a.lookup(4)));
        assertTrue(a.append(8, 2 * ONE, 4, ONE, 4));
        assertTrue(a.append(9, 2 * ONE, 5, ONE, 5));
        a.rebase(ONE);
        for (int i = 0; i < 32; i++) {
            a.sweep(ONE, 4);
        }
        assertTrue(b.append(1, ONE, 2, 0, 2));
        assertEquals(0, b.lookup(5));
        assertEquals(0, b.lookup(6));
        assertEquals(5, a.residue(a.lookup(9)));
        assertEquals(0, a.lookup(4));
    }

    @Test
    void aRepeatedFingerprintAlwaysFindsTheNewestLaneAndPrefixReleaseIsExclusive() {
        for (boolean grouped : new boolean[]{false, true}) {
            var pool = new FineOverflow.Arena(12, grouped);
            var a = new FineOverflow(pool);
            var b = new FineOverflow(pool);
            for (int j = 0; j < 12; j++) {
                int tag = j % 3 == 1 ? 65535 : j + 1;
                assertTrue(a.append(tag, ONE, j, 0, j));
            }
            assertEquals(10, a.residue(a.lookup(65535)));
            a.sweep(ONE, 8);
            assertEquals(10, a.residue(a.lookup(65535)));
            for (int j = 1; j <= 9; j++) {
                assertTrue(b.append(j, ONE, j, 0, j));
            }
            assertTrue(!b.append(10, ONE, 10, 0, 10));
            assertEquals(0, a.lookup(1));
            assertEquals(0, b.lookup(65535));
            assertEquals(11, a.residue(a.lookup(12)));
        }
    }

    @Test
    void groupedRejectDoesNotConsumeTheRemainingConstraint() {
        assertThrows(IllegalArgumentException.class, () -> builder(6).withGroupedOverflow(5));
        var limiter = builder(6).withGroupedOverflow(6).build();
        var a = limiter.bind(new LimitPolicy("grouped", .25, 1, 60));
        var b = limiter.bind(new LimitPolicy("independent", 1, 1, 60));
        for (int i = 1; i <= 9; i++) {
            assertEquals(0, a.checkNanos(i, 1));
        }
        var batch = limiter.newBatch();
        batch.add(b, 99);
        batch.add(a, 9);
        assertEquals(1, batch.checkNanos(4 * ONE));
        assertEquals(0, b.checkNanos(99, 4 * ONE));
        assertEquals(0, a.checkNanos(9, 4 * ONE + 1));
        assertTrue(a.checkNanos(9, 4 * ONE + 1) > 0);
    }
}
