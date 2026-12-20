package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.concurrent.FutureTask;

import static org.junit.jupiter.api.Assertions.*;

class ReadyAdmissionTest {
    @Test
    void exhaustiveAgainstEnumeratedFeasibleAllocations() {
        var rng = new Random(125);
        int checked = 0;
        for (int p = 0; p <= 4; p++) {
            for (int s = 0; s <= 4; s++) {
                if (p + s == 0) {
                    continue;
                }
                for (int f = 0; f <= 5; f++) {
                    for (int v = 0; v <= 8; v++) {
                        for (int a = 0; a <= 8; a++) {
                            check(p, s, f, v, a, rng);
                            checked++;
                        }
                    }
                }
            }
        }
        assertEquals(11664, checked);
    }

    private void check(int p, int s, int f, int v, int a, Random rng) {
        int n = v + a + 4;
        var gate = new ReadyAdmission((k, t) -> k < 0 ? 1 : 0, p, s, 10, f, n, rng);
        var labels = new boolean[n];
        var keys = new long[n];
        var result = new byte[n];
        for (int i = 0; i < n; i++) {
            labels[i] = i < v + 2;
            keys[i] = (i < 2 || i == v + 2 || i == v + 3) ? -1 : i;
        }
        int ok = gate.admit(keys, labels, result, n, 0);
        int verified = 0, open = 0;
        for (int i = 0; i < n; i++) {
            if (result[i] == ReadyAdmission.GRANTED) {
                assertTrue(keys[i] >= 0);
                if (labels[i]) {
                    verified++;
                } else {
                    open++;
                }
            }
        }
        assertEquals(ok, verified + open);
        int floor = Math.min(f, Math.min(a, s));
        assertTrue(open >= floor && open <= s && ok <= p + s);
        for (int x = 0; x <= v; x++) {
            for (int y = floor; y <= Math.min(s, a); y++) {
                if (x + y <= p + s) {
                    assertTrue(verified >= x && ok >= x + y);
                }
            }
        }
    }

    @Test
    void wrapFractionalRefillAndRegressingClock() {
        var gate = new ReadyAdmission((k, t) -> 0, 0, 2, 7, 0, 3);
        long[] keys = {1, 2, 3};
        byte[] out = new byte[3];
        long t = Long.MAX_VALUE - 1;
        assertEquals(2, gate.admit(keys, null, out, 3, t));
        assertEquals(0, gate.admit(keys, null, out, 3, t + 3));
        assertEquals(0, gate.admit(keys, null, out, 3, t - 1));
        assertEquals(1, gate.admit(keys, null, out, 3, t + 4));
        assertEquals(1, gate.admit(keys, null, out, 3, t + 7));
        assertEquals(2, gate.admit(keys, null, out, 3, t + 100));
    }

    @Test
    void duplicateAndNoPhantomDebt() {
        var budget = RatebraidLimiter.builder().withPackedLedger(10000, 0, false)
                .build().bind(new LimitPolicy("demo", 1, 1, 1));
        var gate = new ReadyAdmission(budget::checkNanos, 1, 1, 10, 0, 4);
        long[] keys = {7, 7, 8, 9};
        var out = new byte[4];
        assertEquals(2, gate.admit(keys, new boolean[]{true, true, true, true}, out, 4, 0));
        assertArrayEquals(new byte[]{1, 2, 1, 0}, out);
        assertEquals(0, gate.admit(keys, null, out, 4, 0));
        assertArrayEquals(new byte[4], out);
        assertEquals(1, gate.admit(new long[]{9}, null, out, 1, 10));
        assertTrue(budget.checkNanos(9, 10) > 0);
    }

    @Test
    void rejectInvalidInputAndForeignOwner() throws Exception {
        ReadyAdmission.KeyGate ok = (k, t) -> 0;
        assertThrows(IllegalArgumentException.class,
                () -> new ReadyAdmission(ok, 1, 1, Long.MAX_VALUE, 0, 1));
        var gate = new ReadyAdmission(ok, 1, 0, Long.MAX_VALUE, 0, 1);
        long[] key = {1};
        byte[] out = {0};
        assertThrows(IndexOutOfBoundsException.class, () -> gate.admit(key, null, out, 2, 0));
        FutureTask<Boolean> call = new FutureTask<>(() -> {
            assertThrows(IllegalStateException.class, () -> gate.admit(key, null, out, 1, 0));
            return true;
        });
        new Thread(call).start();
        assertTrue(call.get());
        assertEquals(0, gate.admit(key, null, out, 1, 0));
        assertEquals(1, gate.admit(key, new boolean[]{true}, out, 1, 0));
        assertEquals(0, gate.admit(key, new boolean[]{true}, out, 1, Long.MAX_VALUE - 1));
        assertEquals(1, gate.admit(key, new boolean[]{true}, out, 1, Long.MAX_VALUE));
    }

    @Test
    void dependencyFailurePreservesCommittedPrefix() {
        ReadyAdmission[] guard = new ReadyAdmission[1];
        var keys = new long[]{1, 2};
        var labels = new boolean[]{true, true};
        var result = new byte[2];
        guard[0] = new ReadyAdmission((k, t) -> {
            if (k == 2) {
                return guard[0].admit(keys, labels, result, 1, t);
            }
            return 0;
        }, 1, 1, 10, 0, 2);
        assertThrows(IllegalStateException.class, () -> guard[0].admit(keys, labels, result, 2, 0));
        assertArrayEquals(new byte[]{1, 0}, result);
        assertEquals(1, guard[0].admit(keys, labels, result, 2, 0));
        assertArrayEquals(new byte[]{1, 0}, result);
    }

    @Test
    void capCountsCommittedOpenGrantsAndClipsFloor() {
        var cap = new ReadyAdmission.OpenLimit(2, 64);
        var g = new ReadyAdmission((k, t) -> k == 0 ? 1 : 0, 1, 3, 1, 3, 7, new Random(5), cap);
        long[] keys = {1, 2, 3, 4, 0, 6, 7};
        boolean[] verified = {true, true, true, true, false, false, false};
        byte[] out = new byte[7];
        assertEquals(4, g.admit(keys, verified, out, 7, 0));
        assertEquals(1, out[5]);
        assertEquals(1, out[6]);
        assertEquals(4, g.admit(keys, verified, out, 7, 64));
        assertArrayEquals(new byte[]{1, 1, 1, 1, 0, 0, 0}, out);
        assertEquals(4, g.admit(keys, verified, out, 7, 65));
        assertEquals(1, out[5]);
        assertEquals(1, out[6]);
    }

    @Test
    void ringMatchesUnboundedEpochHistoryAcrossWrapAndIdleGaps() {
        var random = new Random(241);
        var cap = new ReadyAdmission.OpenLimit(17, 1025);
        var g = new ReadyAdmission((k, t) -> 0, 0, 6, 1, 0, 6, random, cap);
        var history = new java.util.ArrayDeque<Long>();
        long start = Long.MAX_VALUE - 500, elapsed = 0;
        long[] keys = {1, 2, 3, 4, 5, 6};
        var result = new byte[6];
        // Align epoch zero with the independent reference before the first large gap.
        g.admit(keys, null, result, 0, start);
        for (int step = 0; step < 50000; step++) {
            elapsed += step % 241 == 0 ? 10000 : 1 + random.nextInt(165);
            long epoch = elapsed / 17;
            while (!history.isEmpty() && epoch - history.getFirst() > 64) {
                history.removeFirst();
            }
            int offered = random.nextInt(7);
            int accepted = g.admit(keys, null, result, offered, start + elapsed);
            assertEquals(Math.min(offered, 17 - history.size()), accepted);
            for (int i = 0; i < accepted; i++) {
                history.addLast(epoch);
            }
        }
    }

    @Test
    void permutationUsesAllPositions() {
        var g = new ReadyAdmission((k, t) -> 0, 0, 1, 1, 0, 4, new Random(87));
        var keys = new long[]{1, 2, 3, 4};
        var result = new byte[4];
        var wins = new int[4];
        for (int i = 0; i < 40000; i++) {
            assertEquals(1, g.admit(keys, null, result, 4, i));
            for (int j = 0; j < 4; j++) {
                wins[j] += result[j];
            }
        }
        for (int win : wins) {
            assertTrue(win > 9400 && win < 10600);
        }
    }
}
