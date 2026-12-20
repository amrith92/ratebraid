package io.ratebraid.core;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Random;

import static io.ratebraid.core.OwnedAdmissionTest.*;
import static org.junit.jupiter.api.Assertions.*;

class WordPlacementTest {
    private static PackedLedger ledger(boolean words) throws Exception {
        return ledger(words, false, false);
    }

    private static PackedLedger ledger(boolean words, boolean colocated, boolean overlap)
            throws Exception {
        return ledger(words, colocated, overlap, false);
    }

    private static PackedLedger ledger(
            boolean words, boolean colocated, boolean overlap, boolean blocked) throws Exception {
        var p =
                new PackedLedger(
                        N + 3, 6, U, true, 0, 0, RATE, 0, true, false, true, words, colocated,
                        overlap, blocked);
        var r = new Random(311);
        Arrays.setAll((long[]) field(p, "salts"), i -> r.nextLong());
        return p;
    }

    private static long check(PackedLedger p, long key, PackedLedger.Plan plan) {
        p.begin(false);
        long h = PrimitiveHotCache.mix(key);
        return p.ownedFixed(h, p.fixedAddress(h, 0), p.fixedAddress(h, 1), plan);
    }

    private static void audit(PackedLedger a, PackedLedger b) throws Exception {
        var old = (ByteBuffer) field(a, "lines");
        var buf = (ByteBuffer) field(b, "lines");
        var keys = (PackedLedger.Bits) field(a, "keys");
        var times = (PackedLedger.Bits) field(a, "times");
        long[] rows = ((PackedLedger.Bits) field(b, "times")).words;
        short[] fragments = (short[]) field(b, "fragments");
        ByteBuffer data = (ByteBuffer) field(b, "payload");
        if (data == null) {
            assertEquals(N + 3, rows.length);
            assertEquals(rows.length, fragments.length);
        } else {
            assertNull(rows);
            assertNull(fragments);
            assertEquals(0, data.alignmentOffset(0, 64));
            assertEquals(320 * ((N + 34) / 32), data.capacity());
        }
        boolean blocked = (boolean) field(b, "blocked");
        int cached = 0;
        for (int g = 0; g < buf.capacity() / 64; g++) {
            int k = g * 64;
            for (int off = 0; off < 64; off += 8) {
                if (off != 40) {
                    assertEquals(old.getLong(k + off), buf.getLong(k + off));
                }
            }
            long state = buf.getLong(k + 32), plane = buf.getLong(k + 40);
            int count = PackedLedger.lengthOf(state), head = PackedLedger.headOf(state);
            if (count == 32 && head < 32) {
                cached++;
                assertEquals(times.get(g * 32 + head) >>> 15, plane >>> 32);
            }
            for (int j = 0; j < count; j++) {
                int i = g * 32 + j;
                long row = data == null ? rows[i] : blocked
                        ? PackedLedger.blockRow(data, i) : data.getLong(PackedLedger.longAt(i));
                short part = data == null ? fragments[i]
                        : data.getShort(blocked ? PackedLedger.blockShort(i) : PackedLedger.shortAt(i));
                long high = ((row >>> 47) << 17) | ((part & 65535L) << 1);
                assertEquals(keys.get(i), high | ((plane >>> j) & 1));
                assertEquals(times.get(i), row & ((1L << 47) - 1));
            }
        }
        assertTrue(cached > 0);
        assertArrayEquals(
                (long[]) field(field(a, "reserve"), "rows"),
                (long[]) field(field(b, "reserve"), "rows"));
    }

    @Test
    void everySuffixBitDistinguishesKeysWithTheSameHome() throws Exception {
        var p = ledger(true);
        var plan = new PackedLedger.Plan();
        ((long[]) field(p, "salts"))[0] = 0;
        // The zero address occupies the first home. Invert the address mixer
        // to produce 43 valid same-group keys with just one differing bit.
        long inverse = 0xf1de83e19937733dL;
        for (int bit = 0; bit < 43; bit++) {
            long target = 1L << bit;
            long other = ((target ^ (target >>> 31)) * inverse) << 6;
            p.begin(true);
            assertEquals(target, p.fixedAddress(other, 0));
            int step = 0;
            for (long key : new long[] {0, other, 0, other}) {
                p.begin(false);
                long delay = p.ownedFixed(key, p.fixedAddress(key, 0), p.fixedAddress(key, 1), plan);
                assertEquals(step++ < 2 ? 0 : DAY, delay);
            }
        }
    }

    @Test
    void exactAtBucketEdgesAcrossExhaustionClockTranslationAndReuse() throws Exception {
        compare(false, false);
    }

    @Test
    void compareEachOptimizationAndTheCombinedPath() throws Exception {
        compare(true, false);
        compare(false, true);
        compare(true, true);
    }

    private static void compare(boolean colocated, boolean overlap) throws Exception {
        compare(colocated, overlap, false);
    }

    @Test
    void blockedMatchesPackedOracleAcrossReuseAndTranslation() throws Exception {
        compare(true, false, true);
    }

    @Test
    void blockedPositionCoverageAndSplitDeadlineRoundTrip() {
        boolean[] used = new boolean[640];
        ByteBuffer data = ByteBuffer.allocate(640).order(java.nio.ByteOrder.nativeOrder());
        var rng = new Random(318);
        long[] rows = new long[64];
        for (int i = 0; i < rows.length; i++) {
            boolean split = (i & 31) >= 30;
            int part = PackedLedger.blockShort(i);
            occupy(used, i, part, 2);
            data.putShort(part, (short) ~i);
            if (split) {
                occupy(used, i, PackedLedger.blockHigh(i), 4);
                occupy(used, i, PackedLedger.blockLow(i), 4);
            } else {
                int pos = PackedLedger.blockLong(i);
                occupy(used, i, pos, 8);
                assertEquals(part / 64, pos / 64);
            }
        }
        for (boolean occupied : used) {
            assertTrue(occupied);
        }
        for (int iteration = 0; iteration < 300; iteration++) {
            for (int i = 0; i < rows.length; i++) {
                long v = iteration < 64 ? 1L << iteration : rng.nextLong();
                rows[i] = v;
                PackedLedger.putBlock(data, i, v);
                if ((i & 31) >= 30) {
                    assertEquals((int) (v >>> 15), data.getInt(PackedLedger.blockHigh(i)));
                }
            }
            for (int i = 0; i < rows.length; i++) {
                assertEquals(rows[i], PackedLedger.blockRow(data, i));
                assertEquals((short) ~i, data.getShort(PackedLedger.blockShort(i)));
            }
        }
    }

    private static void occupy(boolean[] used, int i, int offset, int width) {
        assertEquals(0, offset % width);
        for (int j = offset; j < offset + width; j++) {
            assertEquals(i / 32, j / 320);
            assertFalse(used[j]);
            used[j] = true;
        }
    }

    private static void compare(boolean colocated, boolean overlap, boolean blocked) throws Exception {
        var a = ledger(false);
        var b = ledger(true, colocated, overlap, blocked);
        var plan = new PackedLedger.Plan();
        long boundary = 4 * FixedPointQuota.MAX - DAY / 2;
        while (boundary > 0) {
            long step = Math.min(boundary, 2 * DAY);
            a.advanceWall(step);
            b.advanceWall(step);
            boundary -= step;
        }
        for (int epoch = 0; epoch < 2; epoch++) {
            int paid = -1;
            for (int i = 0; i < N + 30000; i++) {
                if ((i & 255) == 0) {
                    a.advanceWall(13);
                    b.advanceWall(13);
                }
                long key = (long) epoch * 2 * N + i;
                long delay = check(a, key, plan);
                plan.nextIndex = -1;
                plan.nextTime = -1;
                assertEquals(delay, check(b, key, plan));
                if (delay == 0 && paid < 0) {
                    paid = i;
                }
                if (delay == 0 && (i & 127) == 3) {
                    assertEquals(DAY, check(b, key, plan));
                    assertTrue(b.contains(key));
                }
            }
            audit(a, b);
            assertTrue(paid >= 0);
            long elapsed = DAY - ((N + 29999) / 256 - paid / 256) * 13L - 1;
            a.advanceWall(elapsed);
            b.advanceWall(elapsed);
            audit(a, b);
            long first = (long) epoch * 2 * N + paid;
            assertEquals(1, check(a, first, plan));
            assertEquals(1, check(b, first, plan));
            a.advanceWall(1);
            b.advanceWall(1);
            assertEquals(0, check(a, first, plan));
            assertEquals(0, check(b, first, plan));
        }
        assertTrue(b.reserveFull > 0 && b.reserveReuses > 0);
        b.begin(true);
        assertEquals(0, check(b, 2L * N, plan));
    }

    @Test
    void addressTablePartitionsEachBlockWithoutOverlap() {
        boolean[] occupied = new boolean[640];
        int colocated = 0;
        for (int i = 0; i < 64; i++) {
            int wide = PackedLedger.longAt(i), narrow = PackedLedger.shortAt(i);
            assertEquals(0, wide & 7);
            assertEquals(0, narrow & 1);
            if (wide / 64 == narrow / 64) {
                colocated++;
            }
            for (int j = 0; j < 10; j++) {
                int offset = j < 8 ? wide + j : narrow + j - 8;
                assertEquals(i / 32, offset / 320);
                assertFalse(occupied[offset]);
                occupied[offset] = true;
            }
        }
        assertEquals(52, colocated);
        for (boolean used : occupied) {
            assertTrue(used);
        }
    }

    private static long sameHome(PackedLedger p, PackedLedger.Plan plan, int id) {
        long mixed = (id * 0xf1de83e19937733dL) << 6;
        p.begin(false);
        long a = p.fixedAddress(mixed, 0), b = p.fixedAddress(mixed, 1);
        assertEquals(id, a);
        assertEquals(a, b);
        p.hintRow(a);
        return p.ownedFixed(mixed, a, b, plan);
    }

    @Test
    void laterRouteHitOverridesSpeculationAndSweepRefreshesHead() throws Exception {
        var p = ledger(true, true, true);
        var plan = new PackedLedger.Plan();
        Arrays.fill((long[]) field(p, "salts"), 0);
        var buf = (ByteBuffer) field(p, "lines");
        var times = (PackedLedger.Bits) field(p, "times");
        for (int i = 0; i < 32; i++) {
            assertEquals(0, sameHome(p, plan, i));
        }
        p.advanceWall(12345);
        assertEquals(0, sameHome(p, plan, 32));
        int secondary = plan.slot;
        assertTrue(secondary >= 32);
        p.advanceWall(DAY - 12345);
        long state = buf.getLong(32);
        plan.nextIndex = -1;
        assertEquals(12345, sameHome(p, plan, 32));
        assertEquals(1, plan.nextIndex);
        assertEquals(state, buf.getLong(32));
        p.advanceWall(12345);
        assertEquals(0, sameHome(p, plan, 32));
        assertEquals(secondary, plan.slot);
        assertEquals(DAY, sameHome(p, plan, 32));
        p.advanceWall(2 * DAY);
        long old = times.get(1);
        assertEquals(0, sameHome(p, plan, 33));
        assertEquals(0, plan.slot);
        assertEquals(1, plan.nextIndex);
        assertEquals(old, plan.nextTime & times.mask);
        assertNotEquals(old, times.get(1));
        assertEquals(times.get(1) >>> 15, buf.getLong(40) >>> 32);
        // Thirty-one replacements include the wrap from lane 31 to lane zero.
        for (int i = 1; i < 32; i++) {
            assertEquals(0, sameHome(p, plan, 33 + i));
            assertEquals(i, plan.slot);
            assertEquals((i + 1) & 31, plan.nextIndex);
            assertEquals(times.get(plan.nextIndex) >>> 15, buf.getLong(40) >>> 32);
            assertEquals(DAY, sameHome(p, plan, 33 + i));
        }
    }
}
