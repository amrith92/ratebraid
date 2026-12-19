package io.ratebraid.core;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

final class PackedRoutingTest {
    private static final long U = 1_000_000_000L;
    private static final BigInteger MASK = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);

    // Independent, forward-only oracle. Never calls oldHome or restore.
    private static Object field(PackedLedger p, String name) throws Exception {
        var f = PackedLedger.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(p);
    }

    private static int home(long key, long salt, int shift, int groups) {
        long h = ((PrimitiveHotCache.mix(key) >>> shift) ^ salt) * 0x9e3779b97f4a7c15L;
        h &= -1L >>> shift;
        return BigInteger.valueOf(h ^ (h >>> 31))
                .and(MASK)
                .multiply(BigInteger.valueOf(groups))
                .shiftRight(64 - shift)
                .intValueExact();
    }

    @Test
    void independentCountsSurviveRecyclingAcrossWidths() throws Exception {
        Random r = new Random(970);
        for (int slots :
                new int[] {97, 193, 255, 257, 288, 511, 512, 513, 1025, 1750, 8193, 51269}) {
            int shift = slots >= 1025 ? 6 : 0;
            var p = new PackedLedger(slots, shift, U, false, 0, 0, U, 0);
            int[] words = (int[]) field(p, "directory");
            long salt = ((long[]) field(p, "salts"))[0];
            int[] refs = new int[words.length], used = new int[words.length];
            int[] source = new int[slots];
            long[] residents = new long[slots];
            Arrays.fill(source, -1);
            var plan = new PackedLedger.Plan();
            int overflow = 0, removed = 0;
            long now = 0;
            for (int j = 0; j < slots * 12; j++) {
                long key = r.nextLong();
                // Only keys belonging to this stripe may enter the table.
                if (shift != 0) {
                    while ((PrimitiveHotCache.mix(key) & ((1L << shift) - 1)) != 0) {
                        key = r.nextLong();
                    }
                }
                now += U * 3 / (4 * slots);
                p.begin(false);
                if (p.prepare(key, now, 0, 0, U, U, plan) != 0) {
                    continue;
                }
                int i = plan.slot;
                assertTrue(plan.insert);
                if (source[i] >= 0) {
                    refs[source[i]]--;
                    removed++;
                }
                source[i] = plan.secondary ? home(key, salt, shift, words.length) : -1;
                if (source[i] >= 0) {
                    refs[source[i]]++;
                    overflow++;
                }
                if (!plan.replace) {
                    used[i / 32]++;
                }
                residents[i] = key;
                p.commit(key, plan);
                if (j % 101 == 0) {
                    for (int g = 0; g < words.length; g++) {
                        assertEquals(refs[g], words[g] & PackedLedger.ROUTES);
                        assertEquals(used[g], words[g] >>> 26);
                    }
                }
                p.begin(false);
                assertEquals(U, p.prepare(key, now, 0, 0, U, U, plan));
            }
            assertTrue(overflow > 0 && removed > 0);
            for (int g = 0; g < words.length; g++) {
                assertEquals(refs[g], words[g] & PackedLedger.ROUTES);
                for (int i = 0; i < used[g]; i++) {
                    assertTrue(p.contains(residents[g * 32 + i]));
                }
            }
            p.rebase(now + 6 * U);
            for (int word : words) {
                assertEquals(0, word);
            }
        }
    }

    @Test
    void skippedReservationsLeaveNoHoleOrPhantomRoute() throws Exception {
        var p = new PackedLedger(32, 0, U, false, 0, 0, U, 0);
        int[] words = (int[]) field(p, "directory");
        var skip = new PackedLedger.Plan();
        var keep = new PackedLedger.Plan();
        p.begin(false);
        assertEquals(0, p.prepare(1, 0, 0, 0, U, U, skip));
        assertEquals(0, p.prepare(2, 0, 0, 0, U, U, keep));
        assertEquals(0, words[0]);
        p.commit(2, keep);
        assertFalse(p.contains(1));
        assertTrue(p.contains(2));
        assertEquals(PackedLedger.ONE_SLOT, words[0]);
        p.begin(false);
        assertEquals(U, p.prepare(2, 0, 0, 0, U, U, keep));
        p.begin(true);
        assertEquals(0, words[0]);
    }

    @Test
    void overflowRenewalIsCountNeutralAndGrantResetClearsEveryRoute() throws Exception {
        var p = new PackedLedger(1024, 0, 3 * U, false, 0, 0, U, 0);
        int[] words = (int[]) field(p, "directory");
        var q = new PackedLedger.Plan();
        int found = 0;
        for (int k = 0; k < 3000; k++) {
            p.begin(false);
            if (p.prepare(k, 0, 0, 0, 3 * U, U, q) != 0) {
                continue;
            }
            p.commit(k, q);
            if (!q.secondary) {
                continue;
            }
            found++;
            int[] before = words.clone();
            for (int i = 1; i <= 2; i++) {
                p.begin(false);
                assertEquals(0, p.prepare(k, 0, 0, 0, 3 * U, U, q));
                assertFalse(q.insert);
                p.commit(k, q);
                assertArrayEquals(before, words);
            }
            p.begin(false);
            assertEquals(U, p.prepare(k, 0, 0, 0, 3 * U, U, q));
        }
        assertTrue(found > 0);
        assertEquals(found, Arrays.stream(words).map(x -> x & PackedLedger.ROUTES).sum());
        p.begin(true);
        for (int word : words) {
            assertEquals(0, word);
        }
    }
}
