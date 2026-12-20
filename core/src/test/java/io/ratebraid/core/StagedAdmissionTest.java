package io.ratebraid.core;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.concurrent.FutureTask;

import static io.ratebraid.core.OwnedAdmissionTest.*;
import static org.junit.jupiter.api.Assertions.*;

class StagedAdmissionTest {
    private static OwnedAdmission ledger() throws Exception {
        var b = new OwnedAdmission(POLICY, N + 77, OwnedAdmission.Layout.FIXED, Thread.currentThread());
        seed(b);
        return b;
    }

    private static long key(int stripe, long start) {
        while ((PrimitiveHotCache.mix(start) & 63) != stripe) {
            start++;
        }
        return start;
    }

    private abstract static class Grants implements OwnerDispatch.Handler {
        @Override
        public void denied(long id, long k, long wait) {
            fail("unexpected denial");
        }
    }

    @Test
    void pressureMixedWidthsDuplicateKeysAndClockWrapMatchEveryScalarDelay() throws Exception {
        var a = ledger();
        var b = ledger();
        long[] keys = new long[32], times = keys.clone(), result = keys.clone();
        long now = Long.MAX_VALUE - DAY / 3;
        int issued = 0, denied = 0;
        for (int step = 0; step < 155000; step++) {
            int n = 1 + (step & 31);
            for (int j = 0; j < n; j++) {
                now += DAY / 1260000;
                times[j] = j % 7 == 5 ? now - DAY / 8 : now;
                keys[j] = j != 0 && j % 11 == 0 ? keys[j - 1] : PrimitiveHotCache.mix(issued++);
            }
            a.checkStagedNanos(keys, times, result, n);
            for (int j = 0; j < n; j++) {
                assertEquals(b.checkNanos(keys[j], times[j]), result[j]);
                if (result[j] != 0) {
                    denied++;
                }
            }
        }
        assertTrue(denied > 100000);
        long spills = 0, full = 0;
        for (Object shard : (Object[]) field(a, "shards")) {
            var p = (PackedLedger) field(shard, "packed");
            spills += p.reserveWrites;
            full += p.reserveFull;
        }
        assertTrue(spills > 0 && full > 0);
    }

    @Test
    void callbackInvalidatesBothAnIndependentHeadAndASameStripeSuccessor() throws Exception {
        var a = ledger();
        long x = key(63, 1), y = key(0, 1), z = key(63, x + 1);
        long[] k = {x, y, z}, t = {1, 2, 3}, ids = {1, 2, 3};
        int[] seen = {0};
        a.dispatchStagedNanos(
                k, t, ids, k, 3,
                new OwnerDispatch.Handler() {
                    public void execute(long id, long hash) {
                        assertEquals(1, id);
                        assertEquals(x, hash);
                        seen[0]++;
                        assertEquals(0, a.checkNanos(y, 2));
                        assertEquals(0, a.checkNanos(z, 3));
                        Arrays.fill(k, -1);
                        Arrays.fill(ids, -1);
                        Arrays.fill(t, DAY);
                        assertThrows(
                                IllegalStateException.class,
                                () -> a.checkStagedNanos(k, t, t, 1));
                    }

                    public void denied(long id, long hash, long delay) {
                        assertEquals(++seen[0], id);
                        assertEquals(id == 2 ? y : z, hash);
                        assertEquals(DAY, delay);
                    }
                });
        assertEquals(3, seen[0]);
        assertEquals(DAY, k[1]);
        assertEquals(DAY, k[2]);
    }

    @Test
    void throwLeavesFutureClocksAndDebtsUntouched() throws Exception {
        var b = ledger();
        long x = key(0, 1), y = key(1, 1);
        assertEquals(0, b.checkNanos(y, 0));
        long[] keys = {x, y, x}, times = {0, DAY, DAY};
        assertThrows(
                ArithmeticException.class,
                () -> b.dispatchStagedNanos(
                        keys, times, keys, new long[3], 3,
                        new Grants() {
                            public void execute(long id, long hash) {
                                throw new ArithmeticException();
                            }
                        }));
        b.checkStagedNanos(keys, new long[3], keys, 3);
        assertArrayEquals(new long[] {DAY, DAY, DAY}, keys);
    }

    @Test
    void validationHappensBeforeClockOrQuotaMutation() {
        var a = new OwnedAdmission(
                POLICY, N, OwnedAdmission.Layout.FIXED, Thread.currentThread(), new Thread());
        long x = key(0, 1), y = key(1, 1);
        long[] keys = {x, y, x}, t = new long[3];
        assertThrows(IllegalStateException.class, () -> a.checkStagedNanos(keys, t, t, 3));
        assertThrows(IndexOutOfBoundsException.class, () -> a.checkStagedNanos(keys, t, t, 33));
        assertEquals(0, a.checkNanos(x, 0));
        a.checkStagedNanos(t, t, t, 0);
    }

    @Test
    void wrappedQueueReleasesOnlyTheDecidedPrefixOnHandlerFailure() throws Exception {
        var a = ledger();
        long[] keys = {1, 2, 3, 4, 5, 6};
        var holder = new OwnerDispatch[1];
        var producer = new FutureTask<Void>(() -> {
            for (int i = 0; i < keys.length; i++) {
                assertTrue(holder[0].offer(i, keys[i], 0));
            }
            return null;
        });
        var thread = new Thread(producer);
        var q = holder[0] = new OwnerDispatch(a, thread, 8);
        Object lane = ((Object[]) field(q, "lanes"))[0];
        for (String name : new String[] {"head", "tail"}) {
            var f = lane.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.setLong(lane, Long.MAX_VALUE - 1);
        }
        thread.start();
        producer.get();
        int[] delivered = {0};
        var cb = new Grants() {
            public void execute(long id, long hash) {
                assertEquals(delivered[0]++, id);
                assertEquals(keys[(int) id], hash);
                if (id == 2) {
                    assertThrows(IllegalStateException.class, () -> q.drainStaged(0, 1, this, 1));
                    throw new ArithmeticException();
                }
            }
        };
        assertThrows(ArithmeticException.class, () -> q.drainStaged(0, 7, cb, 32));
        assertEquals(DAY, a.checkNanos(3, 0));
        assertEquals(1, q.drainStaged(0, 1, cb, 32));
        assertEquals(2, q.drainStaged(0, 10, cb, 1));
        assertEquals(0, q.drainStaged(0, 10, cb, 2));
        assertEquals(6, delivered[0]);
        assertNull(field(lane, "target"));
    }

    @Test
    void translationIsDeferredUntilCommitAndPreservesRemainingDebt() throws Exception {
        var p = new PackedLedger(N + 3, 6, U, true, 0, 0, RATE, 0, true, false, true, true);
        var random = new java.util.Random(311);
        Arrays.setAll((long[]) field(p, "salts"), i -> random.nextLong());
        long boundary = 4 * FixedPointQuota.MAX - DAY / 2;
        for (long left = boundary; left > 0; ) {
            long step = Math.min(left, 2 * DAY);
            p.advanceWall(step);
            left -= step;
        }
        var plan = new PackedLedger.Plan();
        long h = PrimitiveHotCache.mix(42), a = p.fixedAddress(h, 0), b = p.fixedAddress(h, 1);
        p.begin(false);
        assertEquals(0, p.ownedFixed(h, a, b, plan));
        long x = p.descriptor(a), y = p.descriptor(b);
        assertEquals(DAY - 1, p.stage(a, b, x, y, 1, plan));
        assertEquals(-1, p.stage(a, b, x, y, DAY / 2, plan));
        assertEquals(boundary, field(p, "clock"));
        p.advanceWall(DAY / 2);
        p.begin(false);
        assertEquals(DAY - DAY / 2, p.ownedFixed(h, a, b, plan));
    }
}
