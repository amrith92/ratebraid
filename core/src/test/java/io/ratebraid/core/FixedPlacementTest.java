package io.ratebraid.core;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static io.ratebraid.core.OwnedAdmissionTest.*;
import static org.junit.jupiter.api.Assertions.*;

class FixedPlacementTest {
    private static final OwnedAdmission.Layout FIXED = OwnedAdmission.Layout.FIXED;

    private static long check(PackedLedger p, long id, PackedLedger.Plan plan) {
        p.begin(false);
        long h = PrimitiveHotCache.mix(id);
        return p.ownedFixed(h, p.fixedAddress(h, 0), p.fixedAddress(h, 1), plan);
    }

    private static void audit(PackedLedger p) throws Exception {
        Object reserve = field(p, "reserve");
        long[] rows = (long[]) field(reserve, "rows");
        long[] salts = (long[]) field(p, "salts");
        byte[] actual = (byte[]) field(reserve, "counts");
        byte[] rebuilt = new byte[actual.length];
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
                rebuilt[group / 4]++;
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
}
