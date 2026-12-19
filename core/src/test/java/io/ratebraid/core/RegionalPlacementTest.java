package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

final class RegionalPlacementTest {
    @Test
    void everyTailSizeIsAPermutationAndBounded() {
        for (int groups :
                new int[] {
                    512, 513, 514, 515, 516, 517, 518, 519, 520, 521, 522, 523, 524, 525, 526, 527,
                    51270, 1048576
                }) {
            for (int g = 0; g < groups; g++) {
                int seen = 0;
                for (int c = 2; c < 8; c++) {
                    int n = PackedLedger.neighbour(g, c, groups, false);
                    assertTrue(n >= 0 && n < groups && n != g && Math.abs(n - g) < 31);
                    assertEquals(g, PackedLedger.neighbour(n, c, groups, true));
                    int bit = 1 << (n % 31);
                    assertEquals(0, seen & bit);
                    seen |= bit;
                }
            }
        }
    }

    @Test
    void fullDigitsDoNotCarryAndHeadStateSurvivesEveryUpdate() {
        long epoch = 581919L << 40;
        for (int n = 0; n <= 32; n++) {
            for (int head = 0; head <= 64; head++) {
                if (head != 64 && (head >= 32 || (n < 32 && head != 0))) {
                    continue;
                }
                long initial = epoch | PackedLedger.stateOf(n, head);
                long word = initial;
                for (int c = 2; c < 8; c++) {
                    for (int j = 1; j <= 32; j++) {
                        word += PackedLedger.linkUnit(c);
                        for (int d = 2; d < 8; d++) {
                            assertEquals(
                                    d < c ? 32 : d == c ? j : 0, PackedLedger.references(word, d));
                        }
                        assertEquals(n, PackedLedger.lengthOf(word));
                        assertEquals(head, PackedLedger.headOf(word));
                        assertEquals(epoch, word & (-1L << 40));
                    }
                }
                for (int c = 2; c < 8; c++) {
                    word -= 32 * PackedLedger.linkUnit(c);
                }
                assertEquals(initial, word);
            }
        }
    }

    static RatebraidLimiter.Budget daily() throws Exception {
        var g = RatebraidLimiter.builder().withPackedLedger(1048576, 0, false).build();
        var b = g.bind(new LimitPolicy("day", 1.0 / 86400, 1, 1));
        Object policy = PackedLocalityTest.field(b, "ledger");
        Random r = new Random(144);
        for (Object stripe : (Object[]) PackedLocalityTest.field(policy, "shards")) {
            PackedLedger p = (PackedLedger) PackedLocalityTest.field(stripe, "packed");
            assertTrue(p.clustered());
            long[] salts = (long[]) PackedLocalityTest.field(p, "salts");
            for (int i = 0; i < salts.length; i++) {
                salts[i] = r.nextLong();
            }
        }
        return b;
    }

    @Test
    void everyDelayMatchesScalarAcrossDenialsTimeJumpsAndRepeatedKeys() throws Exception {
        var a = daily();
        var b = daily();
        int width = 129;
        long[] keys = new long[width], times = new long[width], out = new long[width];
        long period = PackedLocalityTest.DAY;
        Random r = new Random(32);
        long now = 0;
        for (int i = 0; i < 22000; i++) {
            int n = i < 10000 ? 129 : r.nextInt(width + 1);
            if (i == 18000) {
                now += period;
            }
            for (int j = 0; j < n; j++) {
                keys[j] = j % 17 == 0 && j > 0 ? keys[j - 1] : r.nextInt(5000000);
                times[j] = now + (j % 29 == 0 ? -1 : 0);
                now += period / 1250000;
            }
            b.checkWindowNanos(keys, times, out, n);
            for (int j = 0; j < n; j++) {
                assertEquals(a.checkNanos(keys[j], times[j]), out[j]);
            }
        }
    }

    @Test
    void malformedWindowCannotSpendAndPinnedFallbackPreservesOrder() {
        var b =
                RatebraidLimiter.builder()
                        .withPackedLedger(112000, 0, false)
                        .build()
                        .bindPinned(new LimitPolicy("one", 1, 1, 1), 9);
        long[] keys = new long[20], times = new long[20], out = new long[20];
        Arrays.fill(keys, 9);
        assertThrows(
                IndexOutOfBoundsException.class, () -> b.checkWindowNanos(keys, times, out, 21));
        assertThrows(
                IllegalArgumentException.class, () -> b.checkWindowNanos(keys, times, keys, 12));
        assertThrows(
                IndexOutOfBoundsException.class, () -> b.checkWindowNanos(keys, times, out, -1));
        b.checkWindowNanos(keys, times, out, 20);
        assertEquals(0, out[0]);
        for (int i = 1; i < 20; i++) {
            assertEquals(1000000000L, out[i]);
        }
    }

    @Test
    void racingWarmReadsCannotGiveTwoWorkersTheSamePermit() throws Exception {
        var b = daily();
        var pool = Executors.newFixedThreadPool(4);
        var barrier = new CyclicBarrier(4);
        int[] count = new int[4];
        try {
            var jobs = new Future<?>[4];
            for (int w = 0; w < 4; w++) {
                int id = w;
                jobs[w] =
                        pool.submit(
                                () -> {
                                    long[] keys = new long[64],
                                            ts = new long[64],
                                            out = new long[64];
                                    barrier.await(10, TimeUnit.SECONDS);
                                    for (int block = 0; block < 2048; block++) {
                                        for (int i = 0; i < 64; i++) {
                                            keys[i] = 64L * block + ((i + id) & 63);
                                        }
                                        b.checkWindowNanos(keys, ts, out, 64);
                                        for (long x : out) {
                                            if (x == 0) {
                                                count[id]++;
                                            } else {
                                                assertEquals(PackedLocalityTest.DAY, x);
                                            }
                                        }
                                    }
                                    return null;
                                });
            }
            for (var task : jobs) {
                task.get(30, TimeUnit.SECONDS);
            }
            assertEquals(2048 * 64, Arrays.stream(count).sum());
        } finally {
            pool.shutdownNow();
        }
    }
}
