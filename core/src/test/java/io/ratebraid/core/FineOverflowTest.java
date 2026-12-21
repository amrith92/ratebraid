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
        var limiter = builder(31).build();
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
}
