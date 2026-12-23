package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.SplittableRandom;

import static io.ratebraid.core.FixedPointQuota.ONE;
import static org.junit.jupiter.api.Assertions.*;

class SizedOverflowTest {
    @Test void directoryFitsAndKeepsLegacyMode() {
        assertEquals(32, IndexedOverflow.directorySize(16384, 0));
        assertEquals(8, IndexedOverflow.directorySize(16384, 64));
        assertEquals(1, IndexedOverflow.directorySize(16, 64));
        for (int s = 1; s <= 64; s *= 2) {
            for (int slots = 16; slots <= 1 << 29; slots *= 2) {
                int n = IndexedOverflow.directorySize(slots, s);
                assertEquals(1, Integer.bitCount(n));
                assertTrue(n <= 65536 && (n == 1 || slots >= 32 * n * s));
            }
        }
        for (int v : new int[]{-1, 0, 3, 16}) {
            assertThrows(IllegalArgumentException.class, () -> RatebraidLimiter.builder().withSizedOverflow(v));
        }
        assertThrows(IllegalArgumentException.class, () -> RatebraidLimiter.builder().withSizedOverflow(2).build());
    }

    @Test void retainsLiveBitsAcrossWrapFractionalTiesAndRebase() {
        for (int s : new int[]{1, 2, 4, 8}) {
            var banks = new RotatingOverflow(1, 1, true, s);
            long width = ONE / s;
            for (int i = 0; i < 64; ++i) {
                long t = i * width;
                banks.spill(2L * i, t, 9);
                banks.spill(2L * i + 1, t + width, 8);
                // All live grants must have a matching deadline at least their own.
                for (int j = Math.max(0, i - s + 1); j <= i; j++) {
                    var hit = banks.match(2L * j, t + width, 8);
                    assertNotNull(hit);
                    assertFalse(LifecycleExactTier.less(hit.deadline(), hit.residue(), j * width + ONE, 9));
                }
            }
            banks.rebase(64 * width + ONE);
            assertNotNull(banks.match(127, 0, 7));
            assertNull(banks.match(127, 0, 8));
            banks.spill(128, 0, 9);
            assertNotNull(banks.match(128, ONE, 8));
            assertNull(banks.match(128, ONE, 9));
        }
    }

    @Test void earlierGroupStopsAccumulatingLaterDeadlines() {
        var banks = new RotatingOverflow(4, 64, false, 4);
        banks.spill(1, 0, 0);
        banks.spill(2, ONE / 4 - 1, 0);
        // Observe the old bank directly. A real lookup may also match the new one by alias.
        var old = banks.match(1, ONE / 4 - 1, 0);
        banks.spill(3, ONE / 4, 0);
        assertEquals(ONE + ONE / 4 - 1, old.deadline());
        assertEquals(ONE + ONE / 4, banks.match(3, ONE, 0).deadline());
    }

    @Test void jointGrantsRespectAllBudgetsEvenWhenAlmostEverythingSpills() {
        for (int mode = 0; mode < 3; mode++) {
            var builder = RatebraidLimiter.builder().withPolicies(List.of()).withMaxPolicies(3)
                    .withSketch(4, 32).withShardCapacity(16).withSegmentedExactMemory(4, 4, 4)
                    .withStagedAdmission(1, 1000).withSizedOverflow(4);
            if (mode == 0) {
                builder.withCompactingTagIndex(16, false);
            }
            if (mode == 1) {
                builder.withRetryAwareTagIndex(16, 8);
            }
            if (mode == 2) {
                builder.withOptimizedRetryAwareTagIndex(16, 8);
            }
            var limiter = builder.build();
            var root = limiter.bindPinned(new LimitPolicy("root", 500, 20, 60), 1);
            var tenant = limiter.bind(new LimitPolicy("tenant", 10, 1, 60));
            var account = limiter.bind(new LimitPolicy("account", 2.5, 1, 60));
            var batch = limiter.newBatch();
            var rand = new SplittableRandom(24);
            long[] a = new long[4096], u = new long[128];
            long service = 0, now = 0;
            int grants = 0;
            for (int j = 0; j < 100000; j++) {
                now += rand.nextInt(500000);
                int x = rand.nextInt(a.length), y = rand.nextInt(u.length);
                batch.add(root, 1);
                batch.add(tenant, y + 1);
                batch.add(account, x + 1);
                if (batch.checkNanos(now) == 0) {
                    assertTrue(now >= a[x] && now >= u[y] && now + 19 * 2000000L >= service);
                    service = Math.max(now, service) + 2000000;
                    a[x] = now + 400000000;
                    u[y] = now + 100000000;
                    grants++;
                }
            }
            assertTrue(grants > 100);
        }
    }
}
