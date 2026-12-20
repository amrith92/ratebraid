package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Random;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class OwnedAdmissionTest {
    static final long U = FixedPointQuota.ONE,
            RATE = 11574,
            DAY = 1 + (FixedPointQuota.MAX - 1) / RATE;
    static final int N = 1 << 20;
    static final LimitPolicy POLICY = new LimitPolicy("local", 1.0 / 86400, 1, 1);
    static final OwnedAdmission.Layout A = OwnedAdmission.Layout.ALIGNED;

    static Object field(Object o, String k) throws Exception {
        return PackedLocalityTest.field(o, k);
    }

    static void seed(Object parent) throws Exception {
        Random rng = new Random(3511);
        for (Object stripe : (Object[]) field(parent, "shards")) {
            var p = field(stripe, "packed");
            long[] salts = (long[]) field(p, "salts");
            for (int j = 0; j < salts.length; j++) {
                salts[j] = rng.nextLong();
            }
            ByteBuffer b = (ByteBuffer) field(p, "lines");
            if (b != null) {
                assertEquals(0, b.alignmentOffset(0, 64));
                assertEquals(64 * (int) field(p, "groups"), b.capacity());
            }
        }
    }

    @Test
    void compareEveryDelayUnderTurnoverAndPressure() throws Exception {
        var b = RatebraidLimiter.builder().withPackedLedger(N + 987, 0, false).build().bind(POLICY);
        var own = new OwnedAdmission(POLICY, N + 987, A, Thread.currentThread());
        seed(field(b, "ledger"));
        seed(own);
        long now = Long.MAX_VALUE - DAY / 2;
        int denied = 0, grants = 0;
        for (int i = 0; i < 2400000; i++) {
            now += DAY / 1150000;
            long key = PrimitiveHotCache.mix(i);
            long wait = b.checkNanos(key, now);
            assertEquals(wait, own.checkNanos(key, now));
            if (wait != 0) {
                denied++;
            } else {
                grants++;
            }
            if (i % 7 == 0 && wait == 0) {
                assertEquals(DAY, own.checkNanos(key, now - 1));
                assertEquals(DAY, b.checkNanos(key, now - 1));
            }
            if (i > 500000 && i % 31 == 0) {
                long old = PrimitiveHotCache.mix(i - 500000);
                assertEquals(b.checkNanos(old, now), own.checkNanos(old, now));
            }
        }
        assertTrue(denied > 1000 && grants > 2 * N);
    }

    @Test
    void rejectInvalidAndCrossOwnerAccessBeforeTimeMoves() throws Exception {
        var t = Thread.currentThread();
        assertThrows(IllegalArgumentException.class, () -> new OwnedAdmission(POLICY, N, A));
        assertThrows(IllegalArgumentException.class, () -> new OwnedAdmission(POLICY, N, A, t, t));
        assertThrows(
                IllegalArgumentException.class,
                () -> new OwnedAdmission(POLICY, N, A, t, new Thread(), new Thread()));
        assertThrows(
                IllegalArgumentException.class,
                () -> new OwnedAdmission(new LimitPolicy("b", 1, 2, 1), N, A, t));
        assertThrows(
                IllegalArgumentException.class,
                () -> new OwnedAdmission(new LimitPolicy("s", 1, 1, 1), N, A, t));
        for (var layout : OwnedAdmission.Layout.values()) {
            if (layout == OwnedAdmission.Layout.WORDS) {
                assertThrows(
                        IllegalArgumentException.class,
                        () -> new OwnedAdmission(POLICY, N, layout, t, new Thread()));
                continue;
            }
            var b = new OwnedAdmission(POLICY, N, layout, t, new Thread());
            long key = 0;
            assertEquals(0, b.checkNanos(key, 9));
            var f =
                    new FutureTask<Boolean>(
                            () -> {
                                assertThrows(
                                        IllegalStateException.class,
                                        () -> b.checkNanos(key, DAY + 9));
                                return true;
                            });
            new Thread(f).start();
            assertTrue(f.get(5, TimeUnit.SECONDS));
            assertEquals(DAY, b.checkNanos(key, 9));
            assertEquals(1, b.checkNanos(key, DAY + 8));
            assertEquals(0, b.checkNanos(key, DAY + 9));
        }
    }

    @Test
    void handoffIsSingleFlightAndConservesWithDirectChecks() throws Exception {
        var budget = new OwnedAdmission(POLICY, N, A, Thread.currentThread(), new Thread());
        int count = 50000;
        var out = new AdmissionChannel[1];
        var task =
                new FutureTask<Boolean>(
                        () -> {
                            var pipe = out[0];
                            assertThrows(IllegalStateException.class, pipe::serve);
                            long other = 1;
                            while (budget.ownerIndex(other) == 0) {
                                other++;
                            }
                            long wrong = other;
                            assertThrows(
                                    IllegalArgumentException.class, () -> pipe.offer(wrong, 0));
                            for (int i = 0; i < count; i++) {
                                assertTrue(pipe.offer(0, 0));
                                assertFalse(pipe.offer(0, DAY));
                                long delay;
                                while ((delay = pipe.pollNanos()) < 0) {
                                    Thread.onSpinWait();
                                }
                                assertEquals(i == 0 ? 0 : DAY, delay);
                                assertEquals(-1, pipe.pollNanos());
                            }
                            return true;
                        });
        Thread sender = new Thread(task);
        sender.setDaemon(true);
        out[0] = new AdmissionChannel(budget, 0, sender);
        assertThrows(IllegalStateException.class, () -> out[0].offer(0, 0));
        assertThrows(IllegalStateException.class, out[0]::pollNanos);
        assertFalse(out[0].serve());
        sender.start();
        int served = 0;
        long start = System.nanoTime();
        while (!task.isDone() && System.nanoTime() - start < 20_000_000_000L) {
            if (out[0].serve()) {
                served++;
                assertEquals(DAY, budget.checkNanos(0, 0));
            }
        }
        assertTrue(task.get(1, TimeUnit.SECONDS));
        assertEquals(count, served);
    }

    @Test
    void sideFieldAndDeadlineSurviveAllPositionsAndTranslation() throws Exception {
        var p = new PackedLedger(16403, 0, U, true, 0, 0, 1, 0, true);
        var plan = new PackedLedger.Plan();
        long period = FixedPointQuota.MAX;
        p.advanceWall(2 * period);
        p.advanceWall(2 * period - 1);
        for (int i = 0; i < 15000; i++) {
            p.begin(false);
            assertEquals(0, p.prepare(i, 0, 0, 0, U, 1, plan));
            p.commit(i, plan);
        }
        p.advanceWall(2);
        for (int i = 0; i < 15000; i++) {
            p.begin(false);
            assertEquals(period - 2, p.prepare(i, 0, 0, 0, U, 1, plan));
        }
        p.begin(true);
        for (int i = 0; i < 15000; i++) {
            assertFalse(p.contains(i));
        }
        for (int c = 0; c < 8; c++) {
            for (int bit = 0; bit < 2; bit++) {
                assertEquals(
                        2 * c + bit, PackedLedger.side(((long) c << 50) | (bit << 8) | 255, 50));
            }
        }
    }
}
