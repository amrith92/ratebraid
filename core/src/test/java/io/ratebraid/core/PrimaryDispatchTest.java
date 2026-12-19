package io.ratebraid.core;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;

import static io.ratebraid.core.OwnedAdmissionTest.*;
import static org.junit.jupiter.api.Assertions.*;

class PrimaryDispatchTest {
    // Rebuild the entire physical directory independently, including stale entries.
    private void audit(PackedLedger p) throws Exception {
        var buf = (ByteBuffer) field(p, "lines");
        int groups = (int) field(p, "groups");
        int[] offsets = (int[]) field(p, "offsets"), count = new int[groups * 32];
        var times = (PackedLedger.Bits) field(p, "times");
        for (int g = 0; g < groups; g++) {
            long descriptor = buf.getLong(g * 64 + 32);
            int head = PackedLedger.headOf(descriptor);
            assertTrue(head < 32);
            int n = PackedLedger.lengthOf(buf.getLong(g * 64 + 32));
            if (n == 32) {
                assertEquals(
                        (descriptor & -(1L << 40)) + times.get(32 * g + head),
                        buf.getLong(g * 64 + 40));
            }
            for (int i = 1; i < n; i++) {
                long prev = times.get(32 * g + ((head + i - 1) & 31));
                assertTrue(prev <= times.get(32 * g + ((head + i) & 31)));
            }
            for (int i = 0; i < n; i++) {
                int c = (int) (buf.getLong(g * 64 + 48) >>> (2 * i)) & 3;
                int b = (int) (buf.getLong(g * 64 + 8 * (i / 8)) >>> (8 * (i % 8))) & 31;
                if (c != 0) {
                    count[32 * Math.floorMod(g - offsets[b * 4 + c], groups) + b]++;
                }
            }
        }
        for (int g = 0; g < groups; g++) {
            for (int b = 0; b < 32; b++) {
                long w = buf.getLong(g * 64 + (b < 16 ? 32 : 56));
                assertEquals(Math.min(3, count[32 * g + b]), (int) (w >>> (2 * b)) & 3);
            }
        }
    }

    @Test
    void exactAcrossReconstructionAndSaturation() throws Exception {
        var p = new PackedLedger(16403, 0, U, true, 0, 0, RATE, 0, true, true);
        var plan = new PackedLedger.Plan();
        var random = new Random(537);
        long[] salts = (long[]) field(p, "salts");
        for (int i = 0; i < salts.length; i++) {
            salts[i] = random.nextLong();
        }
        long[] expires = new long[65536];
        long now = 0;
        int granted = 0, denied = 0;
        for (int i = 0; i < 350000; i++) {
            int id = random.nextInt(expires.length);
            long key = PrimitiveHotCache.mix(id);
            p.begin(false);
            p.advanceWall(DAY / 22000);
            now += DAY / 22000;
            long wait = p.ownedPrimary(PrimitiveHotCache.mix(key), plan);
            if (expires[id] > now) {
                assertEquals(expires[id] - now, wait);
            } else if (wait == 0) {
                expires[id] = now + DAY;
                granted++;
            } else {
                denied++;
            }
            if (i % 10000 == 9999) {
                audit(p);
                for (int j = 0; j < expires.length; j++) {
                    if (expires[j] > now) {
                        p.begin(false);
                        long old = PrimitiveHotCache.mix(j);
                        assertTrue(p.contains(old));
                        assertEquals(expires[j] - now, p.prepare(old, 0, 0, 0, U, RATE, plan));
                    }
                }
            }
        }
        assertTrue(granted > 200000 && denied > 0 && p.moves > 0 && p.repairs > 0);
        p.begin(true);
        audit(p);
        for (int j = 0; j < expires.length; j++) {
            assertFalse(p.contains(PrimitiveHotCache.mix(j)));
        }
    }

    @Test
    void shiftedRowsSurviveClockTranslation() throws Exception {
        var p = new PackedLedger(16403, 0, U, true, 0, 0, 1, 0, true, true);
        var plan = new PackedLedger.Plan();
        long step = FixedPointQuota.MAX / 16000;
        for (int i = 0; i < 112000; i++) {
            p.begin(false);
            p.advanceWall(step);
            long key = PrimitiveHotCache.mix(i);
            long wait = p.ownedPrimary(PrimitiveHotCache.mix(key), plan);
            if (wait == 0) {
                p.begin(false);
                assertEquals(FixedPointQuota.MAX, p.prepare(key, 0, 0, 0, U, 1, plan));
            }
            if (i % 4000 == 3999) {
                audit(p);
            }
        }
        assertTrue(p.moves > 0);
    }

    @Test
    void offerIsNotAGrantAndCallbacksCannotRefund() throws Exception {
        var owner = Thread.currentThread();
        var b = new OwnedAdmission(POLICY, N, OwnedAdmission.Layout.PRIMARY, owner);
        var executor = Executors.newSingleThreadExecutor();
        try {
            Thread sender = executor.submit(Thread::currentThread).get();
            assertThrows(IllegalArgumentException.class, () -> new OwnerDispatch(b, owner, 2));
            assertThrows(IllegalArgumentException.class, () -> new OwnerDispatch(b, sender, 3));
            var q = new OwnerDispatch(b, sender, 2);
            Object lane = ((Object[]) field(q, "lanes"))[0];
            for (String name : List.of("head", "tail")) {
                var f = lane.getClass().getDeclaredField(name);
                f.setAccessible(true);
                f.setLong(lane, Long.MAX_VALUE - 1);
            }
            var history = new ArrayList<Long>();
            var h =
                    new OwnerDispatch.Handler() {
                        public void execute(long id, long key) {
                            assertSame(owner, Thread.currentThread());
                            assertEquals(DAY, b.checkNanos(key, 0));
                            assertThrows(IllegalStateException.class, () -> q.drain(0, 1, this));
                            history.add(id);
                            if (id == 4) {
                                throw new UnsupportedOperationException();
                            }
                        }

                        public void denied(long id, long key, long retry) {
                            assertEquals(DAY, retry);
                            history.add(-id);
                        }
                    };
            assertThrows(IllegalStateException.class, () -> q.offer(0, 0, 0));
            executor.submit(
                            () -> {
                                assertThrows(IllegalStateException.class, () -> q.drain(0, 1, h));
                                assertTrue(q.offer(1, 7, 0));
                                assertTrue(q.offer(2, 7, 0));
                                assertFalse(q.offer(3, 9, DAY));
                            })
                    .get();
            assertTrue(history.isEmpty());
            assertEquals(1, q.drain(0, 1, h));
            assertTrue(executor.submit(() -> q.offer(4, 9, 0)).get());
            assertThrows(UnsupportedOperationException.class, () -> q.drain(0, 3, h));
            assertEquals(0, q.drain(0, 3, h));
            assertEquals(List.of(1L, -2L, 4L), history);
            assertEquals(DAY, b.checkNanos(9, 0));
        } finally {
            executor.shutdownNow();
        }
    }
}
