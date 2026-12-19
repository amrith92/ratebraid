package io.ratebraid.core;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

final class PackedLocalityTest {
    static final long U = FixedPointQuota.ONE;
    static final long RATE = 11574;
    static final long DAY = 1 + (FixedPointQuota.MAX - 1) / RATE;

    static Object field(Object p, String name) throws Exception {
        var f = p.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(p);
    }

    static PackedLedger create(int slots, long rate) throws Exception {
        var p = new PackedLedger(slots, 0, U, true, 0, 0, rate, 0);
        assertNotNull(field(p, "local"));
        long[] salts = (long[]) field(p, "salts");
        Random rng = new Random(812);
        for (int i = 0; i < salts.length; i++) {
            salts[i] = rng.nextLong();
        }
        return p;
    }

    @Test
    void divisionIsExactAcrossAllStripeWidthsAndAtDailyCapacity() {
        for (int k = 0; k <= 20; k++) {
            for (int n :
                    new int[] {
                        1 << k,
                        Math.max(1, (1 << k) - 1),
                        Math.min(1 << 20, (1 << k) + 1),
                        51270,
                        51269
                    }) {
                long factor = PackedLedger.reciprocal(n);
                long scale = Integer.highestOneBit(n);
                for (int set = 0; set < n; set++) {
                    assertEquals(set * scale / n, (set * factor) >>> 40);
                }
            }
        }
        assertEquals(0, PackedLedger.reciprocal((1 << 20) + 1));
    }

    @Test
    void adjacentFieldsNeverChangeOneAnother() {
        for (int k = 29; k <= 56; k++) {
            for (int d = 42; d <= 60; d++) {
                int count = 129;
                long[] rows = new long[(count * (k + d) + 63) / 64];
                var keys = new PackedLedger.Bits(rows, k + d, 0, k);
                var times = new PackedLedger.Bits(rows, k + d, k, d);
                for (int i = 0; i < count; i++) {
                    keys.put(i, keys.mask - i);
                    times.put(i, i);
                }
                for (int i = count - 1; i >= 0; i--) {
                    assertEquals(keys.mask - i, keys.get(i));
                    assertEquals(i, times.get(i));
                    times.put(i, times.mask - i);
                }
                for (int i = 0; i < count; i++) {
                    assertEquals(keys.mask - i, keys.get(i));
                    assertEquals(times.mask - i, times.get(i));
                }
            }
        }
    }

    @Test
    void exactDeadlineOracleAcrossReplacementAndMultipleEpochs() throws Exception {
        int size = 16403;
        var p = create(size, RATE);
        var plan = new PackedLedger.Plan();
        long[] deadlines = new long[60000];
        Random r = new Random(811);
        long now = 0;
        int accepted = 0, blocked = 0;
        for (int i = 0; i < 450000; i++) {
            long gap = DAY / (i / 30000 % 2 == 0 ? 24000 : 11200);
            p.advanceWall(gap);
            now += gap;
            int id = r.nextInt(i % 11 == 0 ? 1200 : deadlines.length);
            long key = PrimitiveHotCache.mix(id);
            p.begin(false);
            long wait = p.prepare(key, 0, 0, 0, U, RATE, plan);
            if (now < deadlines[id]) {
                assertEquals(deadlines[id] - now, wait);
                blocked++;
            } else if (wait == 0) {
                p.commit(key, plan);
                deadlines[id] = now + DAY;
                accepted++;
                p.begin(false);
                assertEquals(DAY, p.prepare(key, 0, 0, 0, U, RATE, plan));
            }
        }
        assertTrue(accepted > 100000 && blocked > 50000 && p.overflow > 0 && p.reclaims > 0);
        for (int i = 0; i < deadlines.length; i++) {
            if (deadlines[i] > now) {
                assertTrue(p.contains(PrimitiveHotCache.mix(i)));
            }
        }
        p.begin(true);
        assertTrue(Arrays.stream((long[]) field(p, "lanes")).allMatch(x -> x == 0));
    }

    @Test
    void absoluteClockTranslationPreservesActiveDebtAndAbortIsSilent() throws Exception {
        var p = create(16384, 1);
        long t = FixedPointQuota.MAX;
        var a = new PackedLedger.Plan();
        var b = new PackedLedger.Plan();
        p.advanceWall(2 * t);
        p.advanceWall(2 * t - 1);
        p.begin(false);
        assertEquals(0, p.prepare(1, 0, 0, 0, U, 1, a));
        assertEquals(0, p.prepare(2, 0, 0, 0, U, 1, b));
        p.commit(2, b);
        assertFalse(p.contains(1));
        p.advanceWall(2);
        p.begin(false);
        assertEquals(t - 2, p.prepare(2, 0, 0, 0, U, 1, b));
        p.advanceWall(t - 3);
        assertEquals(1, p.prepare(2, 0, 0, 0, U, 1, b));
        p.advanceWall(1);
        assertEquals(0, p.prepare(2, 0, 0, 0, U, 1, b));
        p.commit(2, b);
        p.begin(false);
        assertEquals(t, p.prepare(2, 0, 0, 0, U, 1, b));
    }

    @Test
    void denseReservationsAndDirectoryMatchIndependentForwardCounts() throws Exception {
        int n = 16911;
        var p = create(n, RATE);
        long[] lane = (long[]) field(p, "lanes");
        long[] salts = (long[]) field(p, "salts");
        int groups = lane.length / 6;
        int[] sources = new int[n], refs = new int[groups * 8], used = new int[groups];
        Arrays.fill(sources, -1);
        var plans = new PackedLedger.Plan[7];
        for (int k = 0; k < plans.length; k++) {
            plans[k] = new PackedLedger.Plan();
        }
        boolean[] ready = new boolean[plans.length];
        for (int i = 0; i < 60000; i++) {
            p.advanceWall(5 * DAY / n);
            p.begin(false);
            long[] saved = i % 701 == 0 ? lane.clone() : null;
            for (int j = 0; j < plans.length; j++) {
                ready[j] = p.prepare(7L * i + j, 0, 0, 0, U, RATE, plans[j]) == 0;
            }
            if (saved != null) {
                assertArrayEquals(saved, lane);
                continue;
            }
            for (int j = 6; j >= 1; j--) {
                if (ready[j]) {
                    long key = 7L * i + j;
                    var q = plans[j];
                    int g = q.slot / 32;
                    int slot = q.replace ? q.slot : g * 32 + used[g]++;
                    if (sources[slot] >= 0) {
                        refs[sources[slot]]--;
                    }
                    int c = (int) (q.tag >>> (64 - (31 - Integer.numberOfLeadingZeros(groups))));
                    assertEquals(q.secondary, c >= 2);
                    long x = (PrimitiveHotCache.mix(key) ^ salts[c & 1]) * 0x9e3779b97f4a7c15L;
                    long addr = x ^ (x >>> 31);
                    int home =
                            (int) Math.multiplyHigh(addr, (long) groups) + (addr < 0 ? groups : 0);
                    int start = Math.min(home / 16 * 16, (groups / 16 - 1) * 16);
                    int len = start == (groups / 16 - 1) * 16 ? groups - start : 16;
                    int[] deltas = {0, 0, 1, 2, 4, 7, 8, 13};
                    assertEquals(start + (home - start + deltas[c]) % len, g);
                    sources[slot] = q.secondary ? home * 8 + c : -1;
                    if (q.secondary) {
                        refs[home * 8 + c]++;
                    }
                    p.commit(key, q);
                    assertTrue(p.contains(key));
                }
            }
            if (i % 59 == 0) {
                for (int g = 0; g < groups; g++) {
                    long w = lane[g * 6 + 4];
                    for (int c = 2; c < 8; c++) {
                        assertEquals(refs[g * 8 + c], PackedLedger.references(w, c));
                    }
                    assertEquals(used[g], PackedLedger.lengthOf(w));
                }
            }
        }
        assertTrue(p.overflow > 0 && p.reclaims > 0);
    }
}
