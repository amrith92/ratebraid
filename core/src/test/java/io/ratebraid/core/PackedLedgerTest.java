package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.time.Duration;
import java.util.Random;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class PackedLedgerTest {
    static final long S = FixedPointQuota.ONE;
    static final long U = FixedPointQuota.MAX;

    @Test
    void crossWordWritesPreserveNeighboursAtEveryWidth() {
        Random r = new Random(675);
        for (int bits = 1; bits <= 64; bits++) {
            long[] expected = new long[139];
            var b = new PackedLedger.Bits(expected.length, bits);
            for (int k = 0; k < 1000; k++) {
                int i = r.nextInt(expected.length);
                expected[i] = r.nextLong() & (-1L >>> (64 - bits));
                b.put(i, expected[i]);
                assertEquals(expected[i], b.get(i));
            }
            for (int i = 0; i < expected.length; i++) {
                assertEquals(expected[i], b.get(i));
            }
        }
    }

    @Test
    void exactClockMatchesIndependentIntegerOracleAtAllScales() {
        for (double rate : new double[] {1.0 / 86400, 0.125, 1, 3.5, 7, 999999.01, 1e9}) {
            for (int burst : new int[] {1, 2, 6, 7, 30}) {
                var gate = RatebraidLimiter.builder().withPackedLedger(2048, 0, false).build();
                var policy = new LimitPolicy("test", rate, burst, 1);
                var b = gate.bind(policy);
                long perNano = FixedPointQuota.grant(policy, 1, -1).rate();
                BigInteger r = BigInteger.valueOf(perNano), unit = BigInteger.valueOf(U);
                BigInteger capacity = unit.multiply(BigInteger.valueOf(burst));
                BigInteger due = BigInteger.ZERO;
                long t = 0;
                Random random = new Random(281);
                for (int i = 0; i < 2500; i++) {
                    long period = (U - 1) / perNano + 1;
                    t += i % 5 == 0 ? random.nextInt(4) * period : random.nextInt(3);
                    BigInteger now = r.multiply(BigInteger.valueOf(t));
                    BigInteger next = due.max(now).add(unit);
                    BigInteger excess = next.subtract(now).subtract(capacity);
                    long wait =
                            excess.signum() <= 0
                                    ? 0
                                    : excess.subtract(BigInteger.ONE).divide(r).longValueExact()
                                            + 1;
                    long observed = b.checkNanos(Long.MIN_VALUE, t);
                    assertEquals(wait, observed, () -> "rate " + rate + " burst " + burst);
                    if (observed == 0) {
                        due = next;
                    }
                }
            }
        }
    }

    @Test
    void collidingIdentitiesAndQuantizationFollowTheAcceptedHistory() {
        BigInteger unit = BigInteger.valueOf(U);
        for (int ticks : new int[] {0, 1, 10, 1000, 1000000000}) {
            for (int burst : new int[] {1, 3, 8}) {
                var policy = new LimitPolicy("x", 3.125, burst, 1);
                var gate = RatebraidLimiter.builder().withPackedLedger(131, ticks, true).build();
                var b = gate.bind(policy);
                var rate = BigInteger.valueOf(FixedPointQuota.grant(policy, 1, -1).rate());
                BigInteger[] due = new BigInteger[311];
                Random random = new Random(782);
                long t = 0;
                for (int i = 0; i < 25000; i++) {
                    int k = random.nextInt(due.length);
                    t += (i % 731 == 0) ? 7 * S : random.nextInt(1000000);
                    BigInteger now = rate.multiply(BigInteger.valueOf(t));
                    BigInteger next = (due[k] == null ? now : due[k].max(now)).add(unit);
                    if (b.checkNanos(k, t) == 0) {
                        assertTrue(
                                next.compareTo(now.add(unit.multiply(BigInteger.valueOf(burst))))
                                        <= 0);
                        due[k] = next;
                    }
                }
                assertTrue(gate.storageStats("x").deniedMisses() > 0);
            }
        }
    }

    @Test
    void coldEmptyAndLeasedGrantsCannotMintAnInitialBurst() {
        for (int ticks : new int[] {0, 1, 1000}) {
            var g =
                    RatebraidLimiter.builder()
                            .withPackedLedger(3, ticks, true)
                            .withLeasedQuotaShare(1)
                            .build();
            var b = g.bind(new LimitPolicy("x", 2, 4, 1));
            g.installQuotaLease(1, 1, Duration.ofSeconds(30), 0);
            assertEquals(S / 2, b.checkNanos(7, 0));
            assertEquals(0, b.checkNanos(7, S / 2));
            assertTrue(b.checkNanos(7, S / 2) > 0);
            g.installQuotaLease(0.5, 2, Duration.ofSeconds(30), S);
            for (long k : new long[] {7, Long.MAX_VALUE, Long.MIN_VALUE}) {
                assertEquals(S, b.checkNanos(k, S));
            }
            for (long k : new long[] {7, Long.MAX_VALUE, Long.MIN_VALUE}) {
                assertEquals(0, b.checkNanos(k, 2 * S));
                assertTrue(b.checkNanos(k, 2 * S) > 0);
            }
            assertEquals(Long.MAX_VALUE, b.checkNanos(7, 32 * S));
            var empty =
                    RatebraidLimiter.builder()
                            .withPackedLedger(3, ticks, false)
                            .withEmptyStart(true)
                            .build()
                            .bind(new LimitPolicy("y", 0.125, 1, 1));
            assertEquals(8 * S, empty.checkNanos(1, 0));
            assertEquals(1, empty.checkNanos(1, 8 * S - 1));
            assertEquals(0, empty.checkNanos(1, 8 * S));
        }
    }

    @Test
    void siblingReservationsDoNotPartiallyCommitOrEvict() {
        var g = RatebraidLimiter.builder().withPackedLedger(2, 0, true).build();
        var b = g.bind(new LimitPolicy("x", 1, 1, 1));
        var root = g.bindPinned(new LimitPolicy("root", 1, 1, 1), 0);
        var q = g.newBatch();
        for (int k = 0; k < 3; k++) {
            q.add(b, k);
        }
        q.add(root, 0);
        assertTrue(q.checkNanos(0) > 0);
        assertEquals(0, g.storageStats("x").exactWrites());
        q.add(root, 0);
        q.add(b, 1);
        q.add(b, 1);
        q.add(b, 2);
        assertEquals(0, q.checkNanos(0));
        assertEquals(S, b.checkNanos(1, 0));
        assertEquals(S, b.checkNanos(2, 0));
        assertEquals(S, root.checkNanos(0, 0));
        assertTrue(b.checkNanos(3, 0) > 0);
        assertEquals(0, b.checkNanos(3, S));
    }

    @Test
    void returnGraceProtectsOnlyRenewedKeysAndThenEnds() {
        var g = RatebraidLimiter.builder().withPackedLedger(1, 0, true).build();
        var b = g.bind(new LimitPolicy("x", 1, 1, 1));
        assertEquals(0, b.checkNanos(1, 0));
        assertEquals(0, b.checkNanos(1, S));
        assertTrue(b.checkNanos(2, 2 * S) > 0);
        assertEquals(0, b.checkNanos(1, 2 * S));
        assertTrue(b.checkNanos(2, 3 * S + S / 4 - 1) > 0);
        assertEquals(0, b.checkNanos(2, 3 * S + S / 4));
    }

    @Test
    void recoveryBoundAndRoundingAtAWorstCaseAnchor() {
        for (int q : new int[] {1, 10, 1000, 100000}) {
            var g = RatebraidLimiter.builder().withPackedLedger(2, q, false).build();
            var b = g.bind(new LimitPolicy("x", 1, 3, 1));
            assertEquals(0, b.checkNanos(0, 0));
            for (int j = 0; j < 3; j++) {
                assertEquals(0, b.checkNanos(1, 1));
            }
            assertEquals(S + S / q - 1, b.checkNanos(1, 1));
            assertEquals(1, b.checkNanos(1, S + S / q - 1));
            assertEquals(0, b.checkNanos(1, S + S / q));
            assertEquals(0, b.checkNanos(2, 4 * S + S / q));
        }
    }

    @Test
    void concurrentQuotaUnderSaturation() throws Exception {
        var g = RatebraidLimiter.builder().withPackedLedger(1, 100, true).build();
        var b = g.bind(new LimitPolicy("x", 1, 16, 1));
        var pool = Executors.newFixedThreadPool(8);
        AtomicInteger accepted = new AtomicInteger();
        try {
            var jobs = new java.util.ArrayList<Future<?>>();
            for (int j = 0; j < 8; j++) {
                jobs.add(
                        pool.submit(
                                () -> {
                                    for (int i = 0; i < 2000; i++) {
                                        if (b.checkNanos(i % 3, 0) == 0) {
                                            accepted.incrementAndGet();
                                        }
                                    }
                                }));
            }
            for (var job : jobs) {
                job.get(60, TimeUnit.SECONDS);
            }
            assertEquals(16, accepted.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void argumentValidation() {
        assertThrows(
                IllegalArgumentException.class,
                () -> RatebraidLimiter.builder().withPackedLedger(1, 3, true));
        assertThrows(
                IllegalArgumentException.class,
                () -> RatebraidLimiter.builder().withPackedLedger(0, 0, true));
    }

    @Test
    void wallClockSurvivesTranslationAndMonotoneWrap() {
        var g = RatebraidLimiter.builder().withPackedLedger(2, 0, true).build();
        var b = g.bind(new LimitPolicy("x", 1e-9, 1, 1));
        assertEquals(0, b.checkNanos(0, 0));
        for (long t = U; t <= 8 * U; t += U) {
            assertEquals(1, b.checkNanos(0, t - 1));
            assertEquals(0, b.checkNanos(0, t));
        }
        long t = Long.MAX_VALUE - U / 10;
        assertEquals(0, b.checkNanos(1, t));
        assertEquals(1, b.checkNanos(1, t + U - 1));
        assertEquals(0, b.checkNanos(1, t + U));
    }

    @Test
    void nearFullQuotientTablesFindEveryPreviouslyAdmittedKey() {
        var g = RatebraidLimiter.builder().withPackedLedger(70001, 0, false).build();
        var b = g.bind(new LimitPolicy("x", 0.5, 1, 1));
        var accepted = new long[70001];
        int successes = 0;
        for (long k = 0; k < 80000; k++) {
            long key = PrimitiveHotCache.mix(k);
            if (b.checkNanos(key, 0) == 0) {
                accepted[successes++] = key;
            }
        }
        assertTrue(successes > 65000);
        assertTrue(g.storageStats("x").overflowWrites() > 0);
        for (int i = 0; i < successes; i++) {
            assertTrue(g.isHot(accepted[i]));
            assertEquals(2 * S, b.checkNanos(accepted[i], 0));
        }
    }

    @Test
    void maximumGraceEndsAfterOnePermitAndReducesCapacityUntilThen() {
        var b =
                RatebraidLimiter.builder()
                        .withPackedLedger(1, 0, 100)
                        .build()
                        .bind(new LimitPolicy("x", 0.5, 1, 1));
        assertEquals(0, b.checkNanos(5, 0));
        assertEquals(0, b.checkNanos(5, 2 * S));
        assertTrue(b.checkNanos(6, 6 * S - 1) > 0);
        assertEquals(0, b.checkNanos(6, 6 * S));
        assertThrows(
                IllegalArgumentException.class,
                () -> RatebraidLimiter.builder().withPackedLedger(1, 0, 101));
    }

    @Test
    void historySaturationDoesNotAuthorizeAQuotaBypass() {
        assertThrows(
                IllegalArgumentException.class,
                () -> RatebraidLimiter.builder().withPackedLedger(2, 0, 0, 8));
        // One bit per slot per epoch forces heavy aliasing. Every granted
        // single-token key must still be blocked until its own deadline.
        var gate = RatebraidLimiter.builder().withPackedLedger(67, 1000, 50, 1).build();
        var b = gate.bind(new LimitPolicy("history", 1, 1, 1));
        int accepted = 0;
        for (int epoch = 0; epoch < 32; epoch++) {
            long start = epoch * S;
            for (int i = 0; i < 173; i++) {
                int k = (i + epoch * 7) % 173;
                if (b.checkNanos(k, start) == 0) {
                    accepted++;
                    assertTrue(b.checkNanos(k, start) > 0);
                }
            }
        }
        assertTrue(accepted > 500);
        assertTrue(gate.storageStats("history").deniedMisses() > 0);
        assertEquals(0, b.checkNanos(-1, 34 * S));
    }
}
