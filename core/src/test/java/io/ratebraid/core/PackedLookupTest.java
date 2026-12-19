package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

final class PackedLookupTest {
    static final long S = 1_000_000_000L;

    @Test
    void byteLanesCannotHideAnotherMatchOrCarryIntoIt() {
        Random r = new Random(1387);
        for (int b = 0; b < 256; b++) {
            for (int pos = 0; pos < 64; pos += 8) {
                for (long other : new long[] {0, -1L, 0x0101010101010101L, r.nextLong()}) {
                    long word = (other & ~(255L << pos)) | ((long) b << pos);
                    for (int query = 0; query < 256; query++) {
                        long oracle = 0;
                        for (int i = 0; i < 64; i += 8) {
                            if (((word >>> i) & 255) == query) {
                                oracle |= 128L << i;
                            }
                        }
                        assertEquals(
                                oracle, PackedLedger.zeroLanes(word ^ query * 0x0101010101010101L));
                    }
                }
            }
        }
    }

    @Test
    void sameByteDistinctHighBitsAndPartialGroups() {
        for (int slots :
                new int[] {
                    1, 7, 31, 32, 33, 63, 65, 129, 223, 224, 225, 256, 257, 511, 512, 513, 1025,
                    4097, 17003
                }) {
            var g = RatebraidLimiter.builder().withPackedLedger(slots, 0, false).build();
            var b = g.bind(new LimitPolicy("a", 1, 1, 1));
            long[] keys = new long[slots];
            int n = 0;
            for (int i = 0; i < 2 * slots; i++) {
                long key = ((long) i << 8) ^ Long.MIN_VALUE;
                if (b.checkNanos(key, 0) == 0) {
                    keys[n++] = key;
                }
            }
            assertTrue(n * 10 >= 9 * slots);
            for (int i = 0; i < n; i++) {
                assertTrue(g.isHot(keys[i]));
                assertEquals(S, b.checkNanos(keys[i], 0));
            }
        }
    }

    @Test
    void cyclicReplacementAndOutOfOrderRenewalNeverForgetDebt() {
        var g = RatebraidLimiter.builder().withPackedLedger(32, 0, false).build();
        var b = g.bind(new LimitPolicy("a", 1, 1, 1));
        long now = 0;
        for (int i = 0; i < 32 * 40; i++) {
            assertEquals(0, b.checkNanos(i, now));
            if (i >= 31) {
                assertTrue(b.checkNanos(~i, now) > 0);
            }
            assertEquals(S, b.checkNanos(i, now));
            now += S / 32;
        }
        // Let two identities mature. Renew the second before the head.
        now += S / 32;
        assertEquals(0, b.checkNanos(1249, now));
        assertEquals(0, b.checkNanos(-9000, now));
        for (int i = 1249; i < 1280; i++) {
            assertTrue(b.checkNanos(i, now) > 0);
        }
        assertEquals(S, b.checkNanos(-9000, now));
        assertTrue(b.checkNanos(-9001, now) > 0);
        assertEquals(0, b.checkNanos(-9001, now + S / 32));
    }

    @Test
    void recurringAndFreshKeysAcrossClockTranslationsRespectActualDebits() {
        for (int grace : new int[] {0, 25, 100}) {
            for (int burst : new int[] {1, 3}) {
                var g = RatebraidLimiter.builder().withPackedLedger(2077, 0, grace).build();
                var b = g.bind(new LimitPolicy("a", 1, burst, 1));
                long[] due = new long[16001];
                long now = 0;
                Random r = new Random(1291);
                for (int i = 0; i < 240000; i++) {
                    if (i % 25001 == 0) {
                        now += 9 * S;
                    }
                    now += i % 10000 < 7000 ? 90000 : 900000;
                    int k = r.nextInt(i % 5 == 0 ? 256 : due.length);
                    long next = Math.max(now, due[k]) + S;
                    if (b.checkNanos(PrimitiveHotCache.mix(k), now) == 0) {
                        assertTrue(next <= now + burst * S);
                        due[k] = next;
                    }
                }
                var stats = g.storageStats("a");
                assertTrue(
                        stats.expiredReuses() > 0
                                && stats.deniedMisses() > 0
                                && stats.overflowWrites() > 0);
            }
        }
    }

    @Test
    void primaryShortcutHonorsGrantFloorAbortAndDeeperEntries() {
        var g = RatebraidLimiter.builder().withPackedLedger(2048, 0, true).build();
        var b = g.bind(new LimitPolicy("hourly", 1.0 / 3600, 1, 1));
        var root = g.bindPinned(new LimitPolicy("route", 1, 1, 1), 7);
        assertEquals(0, root.checkNanos(7, 0));
        var batch = g.newBatch();
        for (int i = 0; i < 400; i++) {
            batch.add(b, i);
            batch.add(b, i + 1);
            batch.add(root, 7);
            assertTrue(batch.checkNanos(0) > 0);
        }
        assertEquals(0, g.storageStats("hourly").exactWrites());
        long[] accepted = new long[2048];
        int n = 0;
        for (int k = 0; k < 4096; k++) {
            if (b.checkNanos(k, 0) == 0) {
                accepted[n++] = k;
            }
        }
        assertTrue(n > 1950);
        assertTrue(g.storageStats("hourly").overflowWrites() > 0);
        long delay = b.checkNanos(accepted[0], 0);
        assertTrue(delay >= 3600 * S);
        for (int i = 0; i < n; i++) {
            assertEquals(1, b.checkNanos(accepted[i], delay - 1));
        }
        for (int i = 0; i < n; i++) {
            assertEquals(0, b.checkNanos(accepted[i], delay));
        }
        var empty =
                RatebraidLimiter.builder()
                        .withPackedLedger(2048, 0, false)
                        .withEmptyStart(true)
                        .build()
                        .bind(new LimitPolicy("e", 1.0 / 3600, 1, 1));
        assertEquals(delay, empty.checkNanos(0, 0));
        assertEquals(1, empty.checkNanos(0, delay - 1));
        assertEquals(0, empty.checkNanos(0, delay));
    }
}
