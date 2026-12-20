package io.ratebraid.core;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static io.ratebraid.core.OwnedAdmissionTest.*;
import static org.junit.jupiter.api.Assertions.*;

class FixedPlacementTest {
    private static final OwnedAdmission.Layout FIXED = OwnedAdmission.Layout.FIXED;
    @Test
    void graceOnlyUsesInclusiveDelayAndSharesTheCanonicalLedger() throws Exception {
        var ledger = new OwnedAdmission(POLICY, N, FIXED, Thread.currentThread());
        seed(ledger);
        assertThrows(IllegalArgumentException.class, () -> ledger.freshGateForRenewalDelay(-1));
        assertThrows(IllegalArgumentException.class, () -> ledger.freshGateForRenewalDelay(Long.MAX_VALUE));
        var ties = ledger.freshGateForRenewalDelay(0);
        var fresh = ledger.freshGateForRenewalDelay(100);
        for (int i = 0; i < 1_500_000; i++) {
            fresh.checkNanos(i, 0);
        }
        int seen = 0;
        for (int i = 1_500_000; i < 1_501_000; i++) {
            if (ties.checkNanos(i, DAY) == 1) {
                assertEquals(101, fresh.checkNanos(i, DAY));
                seen++;
            }
        }
        assertTrue(seen > 0);
        assertEquals(1, fresh.checkNanos(1_500_000, DAY + 100));
        assertEquals(0, fresh.checkNanos(1_500_000, DAY + 101));
        assertEquals(DAY, ledger.checkNanos(1_500_000, DAY + 101));
        assertEquals(0, ledger.checkNanos(1_500_000, 2 * DAY + 101));
        assertEquals(DAY, fresh.checkNanos(1_500_000, 2 * DAY + 101));
    }

    @Test
    void freshAdmissionCannotTakeHeldOverflowOrExpiredRenewalAtTheTie() throws Exception {
        var p = new PackedLedger(16384, 0, U, true, 0, 0, 1, 0, true, false, true);
        var plan = new PackedLedger.Plan();
        Random r = new Random(44);
        Arrays.setAll((long[]) field(p, "salts"), i -> r.nextLong());
        for (int i = 0; i < 26000; i++) {
            long h = PrimitiveHotCache.mix(i);
            p.begin(false);
            p.freshFixed(h, p.fixedAddress(h, 0), p.fixedAddress(h, 1), plan, 100, 1);
        }
        assertEquals(15, p.reserveWrites);
        assertTrue(p.reserveFull > 0);
        for (int i = 26000; i < 28000 && p.reserveWrites < 16; i++) {
            check(p, i, plan);
        }
        assertEquals(16, p.reserveWrites);
        audit(p);
        p.advanceWall(FixedPointQuota.MAX);
        long h = PrimitiveHotCache.mix(30000);
        long first = p.fixedAddress(h, 0), second = p.fixedAddress(h, 1);
        p.begin(false);
        assertEquals(100, p.freshFixed(h, first, second, plan, 100, 1));
        assertEquals(0, check(p, 0, plan));
        p.advanceWall(99);
        p.begin(false);
        assertEquals(1, p.freshFixed(h, first, second, plan, 100, 0));
        p.advanceWall(1);
        p.begin(false);
        assertEquals(1, p.freshFixed(h, first, second, plan, 101, 0));
        p.begin(false);
        assertEquals(0, p.freshFixed(h, first, second, plan, 100, 1));
        assertEquals(FixedPointQuota.MAX, check(p, 30000, plan));
        assertTrue(check(p, 0, plan) > 0);
        audit(p);
    }


    private static long check(PackedLedger p, long id, PackedLedger.Plan plan) {
        p.begin(false);
        long h = PrimitiveHotCache.mix(id);
        return p.ownedFixed(h, p.fixedAddress(h, 0), p.fixedAddress(h, 1), plan);
    }

    private static void audit(PackedLedger p) throws Exception {
        Object reserve = field(p, "reserve");
        long[] rows = (long[]) field(reserve, "rows");
        long[] salts = (long[]) field(p, "salts");
        var lines = (java.nio.ByteBuffer) field(p, "lines");
        boolean[] actual = new boolean[(int) field(p, "groups")];
        for (int g = 0; g < actual.length; g++) {
            actual[g] = lines.getLong(g * 64 + 32) < 0;
        }
        boolean[] rebuilt = new boolean[actual.length];
        for (int i = 0; i < rows.length; i += 2) {
            if (rows[i + 1] != 0) {
                long x = (rows[i] ^ salts[0]) * 0x9e3779b97f4a7c15L;
                long a = x ^ (x >>> 31);
                int group =
                        java.math.BigInteger.valueOf(a)
                                .and(
                                        java.math.BigInteger.ONE
                                                .shiftLeft(64)
                                                .subtract(java.math.BigInteger.ONE))
                                .multiply(java.math.BigInteger.valueOf((int) field(p, "groups")))
                                .shiftRight(64)
                                .intValueExact();
                assertEquals(i / 32, group / 512);
                rebuilt[group] = true;
            }
        }
        assertArrayEquals(rebuilt, actual);
        assertEquals(0, p.moves);
    }

    @Test
    void overflowAndRecoveryCannotResurrectQuota() throws Exception {
        var p = new PackedLedger(16403, 0, U, true, 0, 0, 1, 0, true, false, true);
        var plan = new PackedLedger.Plan();
        long[] salts = (long[]) field(p, "salts");
        Random r = new Random(771);
        Arrays.setAll(salts, i -> r.nextLong());
        long[] paid = new long[20000];
        long period = FixedPointQuota.MAX;
        for (int epoch = 0; epoch < 7; epoch++) {
            int n = 0;
            for (int j = 0; j < paid.length; j++) {
                long k = epoch * 30000L + j;
                long delay = check(p, k, plan);
                if (delay == 0) {
                    paid[n++] = k;
                } else {
                    assertTrue(delay > 0);
                }
            }
            assertTrue(n > 16000 && n <= 16403 + 32);
            audit(p);
            p.advanceWall(period - 1);
            for (int j = 0; j < n; j++) {
                assertTrue(p.contains(paid[j]));
                assertEquals(1, check(p, paid[j], plan));
            }
            p.advanceWall(1);
            audit(p);
        }
        assertTrue(p.reserveFull > 0 && p.reserveWrites > 16 && p.reserveReuses > 0);
        p.begin(true);
        audit(p);
        assertEquals(0, check(p, 0, plan));
    }

    @Test
    void everyWindowMatchesScalarAcrossPressureAndDuplicateKeys() throws Exception {
        var a = new OwnedAdmission(POLICY, N + 765, FIXED, Thread.currentThread());
        var b = new OwnedAdmission(POLICY, N + 765, FIXED, Thread.currentThread());
        seed(a);
        seed(b);
        long[] k = new long[32], t = k.clone(), out = k.clone();
        long now = Long.MAX_VALUE - DAY / 2;
        int index = 0;
        for (int step = 0; step < 145000; step++) {
            int n = 1 + (step & 31);
            for (int j = 0; j < n; j++) {
                k[j] = j != 0 && j % 11 == 0 ? k[j - 1] : PrimitiveHotCache.mix(index++);
                now += DAY / 1260000;
                t[j] = j == 5 ? now - DAY / 5 : now;
            }
            a.checkWindowNanos(k, t, out, n);
            for (int j = 0; j < n; j++) {
                assertEquals(b.checkNanos(k[j], t[j]), out[j]);
            }
        }
        long spills = 0;
        for (Object shard : (Object[]) field(a, "shards")) {
            PackedLedger p = (PackedLedger) field(shard, "packed");
            assertEquals(0, p.moves);
            spills += p.reserveWrites;
        }
        assertTrue(spills > 0);
    }

    @Test
    void validateAllAndSnapshotBeforeCallbacks() {
        var a = new OwnedAdmission(POLICY, N, FIXED, Thread.currentThread(), new Thread());
        long other = 1;
        while (a.ownerIndex(other) == 0) {
            other++;
        }
        long[] k = {0, other, 0}, t = {0, 0, DAY}, ids = {1, 2, 3}, out = {-1, -1, -1};
        assertThrows(IllegalStateException.class, () -> a.checkWindowNanos(k, t, out, 2));
        assertThrows(IndexOutOfBoundsException.class, () -> a.checkWindowNanos(k, t, out, 33));
        k[1] = 0;
        var handler =
                new OwnerDispatch.Handler() {
                    public void execute(long id, long key) {
                        assertEquals(1, id);
                        assertThrows(
                                IllegalStateException.class,
                                () -> a.checkWindowNanos(k, t, out, 1));
                        t[1] = DAY;
                        ids[1] = 999;
                    }

                    public void denied(long id, long key, long wait) {
                        assertEquals(2, id);
                        assertEquals(DAY, wait);
                        throw new UnsupportedOperationException();
                    }
                };
        assertThrows(
                UnsupportedOperationException.class,
                () -> a.dispatchWindowNanos(k, t, ids, out, 3, handler));
        assertArrayEquals(new long[] {0, DAY, -1}, out);
        assertEquals(DAY, a.checkNanos(0, 0));
        a.checkWindowNanos(k, t, k, 3);
        assertArrayEquals(new long[] {DAY, 0, DAY}, k);
    }

    @Test
    void rollingReadAheadPreservesFifoAcrossIndexWrap() throws Exception {
        var a = new OwnedAdmission(POLICY, N, FIXED, Thread.currentThread());
        var b = new OwnedAdmission(POLICY, N, A, Thread.currentThread());
        var ingress = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            Thread sender = ingress.submit(Thread::currentThread).get();
            var queue = new OwnerDispatch(a, sender, 8);
            var lane = ((Object[]) field(queue, "lanes"))[0];
            for (String name : new String[] {"head", "tail"}) {
                var index = lane.getClass().getDeclaredField(name);
                index.setAccessible(true);
                index.setLong(lane, Long.MAX_VALUE - 2);
            }
            ingress.submit(
                            () -> {
                                for (int i = 0; i < 8; i++) {
                                    assertTrue(queue.offer(i, i / 2, 0));
                                }
                                assertFalse(queue.offer(8, 4, 0));
                            })
                    .get();
            int[] order = {0};
            var callback =
                    new OwnerDispatch.Handler() {
                        public void execute(long id, long key) {
                            assertEquals(order[0]++, id);
                            assertEquals(2 * key, id);
                        }

                        public void denied(long id, long key, long delay) {
                            assertEquals(order[0]++, id);
                            assertEquals(2 * key + 1, id);
                            assertEquals(DAY, delay);
                        }
                    };
            assertThrows(IllegalArgumentException.class, () -> queue.drain(0, 1, callback, 1));
            assertThrows(
                    IllegalStateException.class,
                    () -> new OwnerDispatch(b, sender, 8).drain(0, 1, callback, 4));
            assertEquals(3, queue.drain(0, 3, callback, 4));
            assertEquals(5, queue.drain(0, 8, callback, 4));
            assertEquals(8, order[0]);
            assertEquals(0, queue.drain(0, 1, callback, 4));
            assertEquals(0, a.checkNanos(4, 0));
        } finally {
            ingress.shutdownNow();
        }
    }

    @Test
    void fusedRowsPreserveBothNeighboursAtEveryBitOffset() throws Exception {
        int size = 1640625;
        var p = new PackedLedger(size, 6, U, true, 0, 0, RATE, 0, true, false, true);
        var keys = (PackedLedger.Bits) field(p, "keys");
        var times = (PackedLedger.Bits) field(p, "times");
        var lines = (java.nio.ByteBuffer) field(p, "lines");
        assertEquals(34, keys.width);
        assertEquals(47, times.width);
        int suffix = (int) field(p, "suffixBits");
        Object local = field(p, "local");
        var store = local.getClass().getDeclaredMethod("fixedRow", int.class, long.class, long.class);
        store.setAccessible(true);
        var r = new Random(472);
        for (int n = 0; n < 4096; n++) {
            int i = n == 0 ? size - 1 : n - 1;
            int w = i * 81 / 64;
            for (int j = w; j < Math.min(keys.words.length, w + 3); j++) {
                keys.words[j] = r.nextLong();
            }
            long[] before = Arrays.copyOfRange(keys.words, w, w + 3);
            var k = new PackedLedger.Bits(before, 81, i * 81 % 64, 34);
            var t = new PackedLedger.Bits(before, 81, i * 81 % 64 + 34, 47);
            long tag = r.nextLong() & ((1L << (suffix + 3)) - 1);
            long time = (n & 128) == 0 ? times.mask : r.nextLong() & times.mask;
            k.put(0, (tag >>> 9) & keys.mask);
            t.put(0, time);
            store.invoke(local, i, tag, time);
            assertArrayEquals(before, Arrays.copyOfRange(keys.words, w, w + 3));
            int base = (i >>> 5) * 64;
            long tags = lines.getLong(base + ((i & 31) >>> 3) * 8);
            assertEquals(tag & 255, (tags >>> (8 * (i & 7))) & 255);
            long side = lines.getLong(base + 48 + ((i & 16) >>> 1));
            assertEquals(PackedLedger.side(tag, suffix), (side >>> (4 * (i & 15))) & 15);
        }
    }

    @Test
    void clearingOneExpiredReserveRowKeepsItsSiblingVisible() throws Exception {
        var p = new PackedLedger(16403, 0, U, true, 0, 0, 1, 0, true, false, true);
        long[] salts = (long[]) field(p, "salts");
        Arrays.fill(salts, 0);
        Object reserve = field(p, "reserve");
        var insert = reserve.getClass().getDeclaredMethod("insert", long.class, int.class, long.class);
        insert.setAccessible(true);
        int groups = (int) field(p, "groups");
        long[] ids = new long[3];
        int n = 0;
        for (long key = 0; n < 3; key++) {
            long h = PrimitiveHotCache.mix(key);
            long a = p.fixedAddress(h, 0);
            long g = Math.multiplyHigh(a, groups) + ((a >> 63) & groups);
            if (g == (n < 2 ? 0 : 1)) {
                ids[n++] = key;
            }
        }
        long period = FixedPointQuota.MAX;
        insert.invoke(reserve, PrimitiveHotCache.mix(ids[0]), 0, 1L);
        p.advanceWall(period / 2);
        insert.invoke(reserve, PrimitiveHotCache.mix(ids[1]), 0, 1L);
        p.advanceWall(period / 2);
        insert.invoke(reserve, PrimitiveHotCache.mix(ids[2]), 1, 1L);
        audit(p);
        var plan = new PackedLedger.Plan();
        assertEquals(period / 2, check(p, ids[1], plan));
        assertEquals(period, check(p, ids[2], plan));
        assertEquals(0, check(p, ids[0], plan));
        audit(p);
    }

    @Test
    void wrappedDeadlinesMatchIndependentAbsoluteClock() throws Exception {
        // Use one stripe with the same bit widths as the full 100M configuration.
        var p = new PackedLedger(1640625, 6, U, true, 0, 0, RATE, 0, true, false, true);
        var plan = new PackedLedger.Plan();
        Random r = new Random(909);
        Arrays.setAll((long[]) field(p, "salts"), i -> r.nextLong());
        long[] due = new long[120000];
        long now = 0;
        for (int i = 0; i < 1500000; i++) {
            // Interleave idle periods, ordinary requests and stale row renewals.
            long step = i % 23039 == 0 ? 2 * DAY : DAY / 42000;
            now += step;
            p.advanceWall(step);
            int id = i % 7 == 0 ? r.nextInt(1500) : r.nextInt(due.length);
            long mixed = PrimitiveHotCache.mix(id) << 6;
            p.begin(false);
            long actual = p.ownedFixed(mixed, p.fixedAddress(mixed, 0), p.fixedAddress(mixed, 1), plan);
            assertEquals(Math.max(0, due[id] - now), actual);
            if (actual == 0) {
                due[id] = now + DAY;
            }
        }
        assertTrue(now > 100 * DAY);
        assertEquals(0, p.moves);
    }

    @Test
    void denseRenewalsSurviveOriginSlidesAndUnorderedSweeps() throws Exception {
        var p = new PackedLedger(16403, 0, U, true, 0, 0, RATE, 0, true, false, true);
        var plan = new PackedLedger.Plan();
        Random r = new Random(921);
        Arrays.setAll((long[]) field(p, "salts"), i -> r.nextLong());
        long[] due = new long[21870];
        long now = 0;
        int refusals = 0;
        for (int j = 0; j < 80; j++) {
            for (int i = 0; i < due.length; i++) {
                int k = (i * 13 + j * 8731) % due.length;
                long step = (i == 0 && j % 11 == 0) ? 2 * DAY : DAY / 19603;
                p.advanceWall(step);
                now += step;
                long retry = check(p, k, plan);
                if (due[k] > now) {
                    assertEquals(due[k] - now, retry);
                } else if (retry == 0) {
                    due[k] = now + DAY;
                } else {
                    assertTrue(retry > 0);
                    refusals++;
                }
                int probe = r.nextInt(due.length);
                if (due[probe] > now) {
                    assertEquals(due[probe] - now, check(p, probe, plan));
                }
            }
            audit(p);
        }
        assertTrue(refusals > 0 && p.reserveReuses > 0);
    }
}
