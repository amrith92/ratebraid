package io.ratebraid.core;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.concurrent.FutureTask;

import static io.ratebraid.core.OwnedAdmissionTest.*;
import static org.junit.jupiter.api.Assertions.*;

class ThreeAdmissionTest {
    private static OwnedAdmission ledger() throws Exception {
        var a = new OwnedAdmission(POLICY, N + 77, OwnedAdmission.Layout.FIXED, Thread.currentThread());
        seed(a);
        return a;
    }

    private static long key(int stripe, long start) {
        while ((PrimitiveHotCache.mix(start) & 63) != stripe) {
            start++;
        }
        return start;
    }

    private static final long X = key(63, 1), Y = key(0, 1), Z = key(1, 1);

    @Test
    void exactDelaysAcrossPressureMissDuplicatesClockWrapAndRecovery() throws Exception {
        var a = ledger();
        var b = ledger();
        long now = Long.MAX_VALUE - DAY / 3;
        long[] keys = new long[5], time = keys.clone(), retries = {7, 0, 0, 0, 9};
        for (int i = 0; i < 850000; i++) {
            for (int j = 1; j <= 3; j++) {
                now += DAY / 1260000;
                keys[j] = j == 3 && i % 11 == 0 ? keys[1] : PrimitiveHotCache.mix(i * 3L + j);
                time[j] = j == 2 && i % 7 == 0 ? now - DAY / 9 : now;
            }
            a.checkThreeNanos(keys, time, retries, 1);
            for (int j = 1; j <= 3; j++) {
                assertEquals(b.checkNanos(keys[j], time[j]), retries[j]);
            }
        }
        assertEquals(7, retries[0]);
        assertEquals(9, retries[4]);
        long spills = 0, full = 0;
        for (Object stripe : (Object[]) field(a, "shards")) {
            var p = (PackedLedger) field(stripe, "packed");
            spills += p.reserveWrites;
            full += p.reserveFull;
        }
        assertTrue(spills > 0 && full > 0);
        Arrays.fill(time, now + 2 * DAY);
        a.checkThreeNanos(new long[] {X, Y, Z}, time, time, 0);
        assertArrayEquals(new long[3], Arrays.copyOf(time, 3));
    }

    @Test
    void scalarCallbackInvalidatesFollowingHeadersAndArraysAreSnapshotted() throws Exception {
        var a = ledger();
        long[] keys = {X, Y, Z}, times = {0, 1, 2}, ids = {1, 2, 3};
        int[] n = {0};
        a.dispatchThreeNanos(keys, times, ids, keys, 0, new OwnerDispatch.Handler() {
            public void execute(long id, long k) {
                assertEquals(1, ++n[0]);
                assertEquals(X, k);
                assertEquals(0, a.checkNanos(Y, 1));
                Arrays.fill(ids, -1);
                Arrays.fill(keys, -1);
                Arrays.fill(times, DAY);
                assertThrows(IllegalStateException.class, () -> a.checkThreeNanos(keys, times, ids, 0));
                assertThrows(IllegalStateException.class, () -> a.checkStagedNanos(keys, times, ids, 3));
            }

            public void denied(long id, long k, long wait) {
                assertEquals(++n[0], id);
                assertEquals(id == 2 ? Y : Z, k);
                assertEquals(DAY, wait);
                if (id == 2) {
                    assertEquals(0, a.checkNanos(Z, 2));
                }
            }
        });
        assertEquals(3, n[0]);
        assertArrayEquals(new long[] {-1, DAY, DAY}, keys);
    }

    @Test
    void validationAndThrowLeaveSuffixUncharged() throws Exception {
        var a = new OwnedAdmission(
                POLICY, N, OwnedAdmission.Layout.FIXED, Thread.currentThread(), new Thread());
        long[] keys = {Y, Y, X}, t = new long[3];
        assertThrows(IllegalStateException.class, () -> a.checkThreeNanos(keys, t, t, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> a.checkThreeNanos(keys, t, t, 1));
        assertEquals(0, a.checkNanos(Y, 0));

        var b = ledger();
        assertEquals(0, b.checkNanos(Y, 0));
        long[] k = {X, Y, Z}, times = {0, DAY, DAY}, out = {7, 7, 7};
        assertThrows(ArithmeticException.class, () -> b.dispatchThreeNanos(
                k, times, k, out, 0, new OwnerDispatch.Handler() {
                    public void execute(long id, long hash) {
                        throw new ArithmeticException();
                    }

                    public void denied(long id, long hash, long wait) {
                        fail();
                    }
                }));
        assertArrayEquals(new long[] {0, 7, 7}, out);
        b.checkThreeNanos(k, new long[3], out, 0);
        assertArrayEquals(new long[] {DAY, DAY, 0}, out);
    }

    @Test
    void partialRingAndThrowOnDenialReleaseOnlyDecidedPrefix() throws Exception {
        var a = ledger();
        var box = new OwnerDispatch[1];
        long[] keys = {X, Y, Z, X, Y, Z};
        var producer = new FutureTask<Void>(() -> {
            for (int i = 0; i < keys.length; i++) {
                assertTrue(box[0].offer(i, keys[i], 0));
            }
            return null;
        });
        var thread = new Thread(producer);
        var q = box[0] = new OwnerDispatch(a, thread, 8);
        Object lane = ((Object[]) field(q, "lanes"))[0];
        for (String name : new String[] {"head", "tail"}) {
            var f = lane.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.setLong(lane, Long.MAX_VALUE - 1);
        }
        thread.start();
        producer.get();
        int[] seen = {0};
        var cb = new OwnerDispatch.Handler() {
            public void execute(long id, long hash) {
                assertEquals(seen[0]++, id);
                assertTrue(id < 3);
                assertEquals(keys[(int) id], hash);
            }

            public void denied(long id, long hash, long wait) {
                assertEquals(seen[0]++, id);
                assertEquals(keys[(int) id], hash);
                assertEquals(DAY, wait);
                if (id == 3) {
                    assertThrows(IllegalStateException.class, () -> q.drainThree(0, 1, this));
                    throw new ArithmeticException();
                }
            }
        };
        assertThrows(ArithmeticException.class, () -> q.drainThree(0, 6, cb));
        assertNull(field(lane, "target"));
        assertEquals(0, q.drainThree(0, 0, cb));
        assertEquals(1, q.drainThree(0, 1, cb));
        assertEquals(1, q.drainThree(0, 7, cb));
        assertEquals(6, seen[0]);
    }

    @Test
    void translatingStripeReloadsItsRebasedDescriptor() throws Exception {
        var a = ledger();
        Object s = ((Object[]) field(a, "shards"))[0];
        var p = (PackedLedger) field(s, "packed");
        for (long left = 4 * FixedPointQuota.MAX - DAY / 2; left > 0; ) {
            long step = Math.min(left, 2 * DAY);
            p.advanceWall(step);
            left -= step;
        }
        assertTrue(p.mayTranslate());
        assertEquals(0, a.checkNanos(Y, 0));
        long[] out = new long[3];
        a.checkThreeNanos(new long[] {X, Y, Z}, new long[] {0, DAY / 2, 0}, out, 0);
        assertArrayEquals(new long[] {0, DAY - DAY / 2, 0}, out);
        assertFalse(p.mayTranslate());
    }

    @Test
    void everyCollisionAndNonFixedFallbackUseScalarOrder() {
        for (var layout : new OwnedAdmission.Layout[] {OwnedAdmission.Layout.FIXED, A}) {
            var b = new OwnedAdmission(POLICY, N, layout, Thread.currentThread());
            long[][] patterns = {{X, X, Z}, {Y, Z, Z}, {Z, Y, Z}, {X, X, X}, {X, Y, Z}};
            long t = 0;
            for (long[] k : patterns) {
                long[] times = {t, t, t};
                long[] expected = {0, k[1] == k[0] ? DAY : 0, k[2] == k[0] || k[2] == k[1] ? DAY : 0};
                b.checkThreeNanos(k, times, k, 0);
                assertArrayEquals(expected, k);
                t += DAY;
            }
        }
    }
}
