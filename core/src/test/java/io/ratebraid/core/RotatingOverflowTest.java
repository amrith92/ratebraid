package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.SplittableRandom;

import static io.ratebraid.core.FixedPointQuota.ONE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RotatingOverflowTest {
    @Test
    void rotationRetainsPreviousUntilLastFractionalDeadline() {
        var filters = new RotatingOverflow(1, 1, true);
        filters.spill(1, 0, 5);
        filters.spill(2, ONE - 1, 9);
        filters.spill(3, ONE, 5);
        assertNotNull(filters.match(1, ONE, 6));
        assertNotNull(filters.match(2, 2 * ONE - 1, 8));
        assertNotNull(filters.match(3, 2 * ONE, 4));
        assertNull(filters.match(3, 2 * ONE, 5));
        filters.spill(4, 2 * ONE, 5);
        assertNotNull(filters.match(4, 3 * ONE, 4));
    }

    @Test
    void translatingWholeOriginDoesNotEraseResidue() {
        var filters = new RotatingOverflow(4, 32, true);
        long origin = FixedPointQuota.MAX;
        filters.spill(7, origin - ONE, 17);
        filters.rebase(origin);
        assertNotNull(filters.match(7, 0, 16));
        assertNull(filters.match(7, 0, 17));
        filters.spill(8, 0, 19);
        filters.rebase(ONE + 1);
        assertNull(filters.match(8, 0, 0));
    }

    private RatebraidLimiter.Builder builder() {
        return RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4, 32)
                .withShardCapacity(16).withSegmentedExactMemory(4, 4, 4).withRotatingOverflow();
    }

    @Test
    void spilledGrantSurvivesRejectedBatchAndRecoversAtExactBoundary() {
        var limiter = builder().build();
        var a = limiter.bind(new LimitPolicy("a", .25, 1, 60));
        var b = limiter.bind(new LimitPolicy("b", .25, 1, 60));
        for (int i = 1; i <= 9; i++) {
            assertEquals(0, a.checkNanos(i, 1));
        }
        // Exactly four private and four shared slots, then the first spill.
        var batch = limiter.newBatch();
        batch.add(a, 9);
        batch.add(b, 9);
        assertEquals(1, batch.checkNanos(4 * ONE));
        assertEquals(0, b.checkNanos(9, 4 * ONE));
        assertEquals(1, a.checkNanos(9, 3 * ONE));
        assertEquals(0, a.checkNanos(9, 4 * ONE + 1));
        assertEquals(4 * ONE, a.checkNanos(9, 4 * ONE + 1));
    }

    @Test
    void underChurnEveryGrantIsLegalEvenAcrossIdleGaps() {
        var limiter = builder().build();
        var a = limiter.bind(new LimitPolicy("a", 2.5, 1, 60));
        var random = new SplittableRandom(813);
        var last = new HashMap<Long, Long>();
        long now = 1;
        int grants = 0;
        for (int i = 0; i < 200_000; i++) {
            now += random.nextInt(150_000);
            if (i % 12_000 == 0) {
                now += ONE;
                limiter.reclaimSharedExactMemory(now, 64);
            }
            long key = random.nextLong(1, 5000);
            if (a.checkNanos(key, now) == 0) {
                Long old = last.put(key, now);
                assertTrue(old == null || now - old >= 400_000_000L);
                grants++;
            }
        }
        assertTrue(grants > 10_000);
    }

    @Test
    void unsupportedConfigurationAndEmptyStartAndLargerBurst() {
        assertThrows(IllegalArgumentException.class, () -> RatebraidLimiter.builder().withRotatingOverflow().build());
        var limiter = builder().withEmptyStart(true).build();
        var a = limiter.bind(new LimitPolicy("a", 1, 1, 60));
        assertEquals(ONE, a.checkNanos(1, 1));
        assertEquals(1, a.checkNanos(9, ONE));
        assertEquals(0, a.checkNanos(9, ONE + 1));
        var b = limiter.bind(new LimitPolicy("b", .5, 2, 60));
        for (int i = 1; i <= 9; i++) {
            assertEquals(0, b.checkNanos(i, 4 * ONE + 1));
            assertEquals(0, b.checkNanos(i, 4 * ONE + 1));
            assertEquals(2 * ONE, b.checkNanos(i, 4 * ONE + 1));
        }
    }
}
