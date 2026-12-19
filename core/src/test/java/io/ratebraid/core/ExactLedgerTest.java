package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.time.Duration;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class ExactLedgerTest {
    private static final long S = 1_000_000_000L;

    private static RatebraidLimiter.Builder tiny() {
        return RatebraidLimiter.builder().withExactLedger(1).withSketch(1, 1);
    }

    @Test
    void promotionCarriesDebtAndOnlyFullyRepaidSlotsCanBeReused() {
        var gate = tiny().build();
        var b = gate.bind(new LimitPolicy("x", 1, 2, 60));
        assertEquals(0, b.checkNanos(0, 0));
        assertEquals(0, b.checkNanos(-1, S / 2));
        assertTrue(gate.isHot(0));
        assertFalse(gate.isHot(-1));
        assertEquals(0, b.checkNanos(-1, S));
        assertTrue(gate.isHot(-1));
        assertEquals(S / 2, b.checkNanos(-1, S));
        assertEquals(0, b.checkNanos(0, S));
        assertEquals(S / 2, b.checkNanos(-1, S));
        assertEquals(1, gate.storageStats("x").expiredReuses());
        assertEquals(2, gate.storageStats("x").overflowWrites());
    }

    @Test
    void fractionalExpiryAndTimeRebase() {
        var gate = tiny().build();
        var b = gate.bind(new LimitPolicy("x", 0.125, 1, 60));
        long at = 8 * FixedPointQuota.MAX - 1;
        assertEquals(0, b.checkNanos(9, 0));
        assertEquals(0, b.checkNanos(0, at));
        assertEquals(0, b.checkNanos(Long.MIN_VALUE, at + 1));
        assertEquals(1, b.checkNanos(0, at + 8 * S - 1));
        assertEquals(2, b.checkNanos(Long.MIN_VALUE, at + 8 * S - 1));
        assertEquals(1, b.checkNanos(Long.MIN_VALUE, at + 8 * S));
        assertEquals(0, b.checkNanos(Long.MIN_VALUE, at + 8 * S + 1));
        assertTrue(gate.isHot(Long.MIN_VALUE));
    }

    @Test
    void simultaneousVacancyPlansCannotDisplaceASiblingOrLeakABudget() {
        var gate = tiny().build();
        var b = gate.bind(new LimitPolicy("x", 1, 1, 60));
        var root = gate.bindPinned(new LimitPolicy("root", 1, 2, 60), 5);
        var batch = gate.newBatch();
        for (long key : new long[] {0, 1, 2, 2}) {
            batch.add(b, key);
        }
        batch.add(root, 5);
        assertEquals(0, batch.checkNanos(0));
        assertEquals(1, gate.storageStats("x").exactWrites());
        assertEquals(2, gate.storageStats("x").overflowWrites());
        for (long key = 0; key < 3; key++) {
            assertEquals(S, b.checkNanos(key, 0));
        }
        batch.add(root, 5);
        batch.add(b, 1);
        assertEquals(S, batch.checkNanos(0));
        assertEquals(0, root.checkNanos(5, 0));
        assertEquals(S, root.checkNanos(5, 0));
    }

    @Test
    void lostExpiredHitSpillsInsteadOfOverwritingTheWinner() {
        var gate = tiny().build();
        var b = gate.bind(new LimitPolicy("x", 1, 1, 60));
        assertEquals(0, b.checkNanos(15, 0));
        var batch = gate.newBatch();
        batch.add(b, 15);
        batch.add(b, 0);
        assertEquals(0, batch.checkNanos(S));
        assertEquals(S, b.checkNanos(15, S));
        assertEquals(S, b.checkNanos(0, S));
        assertEquals(1, gate.storageStats("x").overflowWrites());
    }

    @Test
    void grantResetIsSharedAcrossExactAndNonresidentKeys() {
        var gate = tiny().withLeasedQuotaShare(1).build();
        var b = gate.bind(new LimitPolicy("x", 1, 8, 60));
        gate.installQuotaLease(1, 1, Duration.ofSeconds(30), 0);
        assertEquals(S, b.checkNanos(0, 0));
        for (long k : new long[] {0, 1}) {
            assertEquals(0, b.checkNanos(k, S));
        }
        gate.installQuotaLease(0.125, 2, Duration.ofSeconds(30), S);
        for (long k : new long[] {0, 1}) {
            assertEquals(8 * S, b.checkNanos(k, S));
        }
        for (long k : new long[] {0, 1}) {
            assertEquals(1, b.checkNanos(k, 9 * S - 1));
        }
        assertEquals(0, b.checkNanos(1, 9 * S));
        assertEquals(8 * S, b.checkNanos(1, 9 * S));
        assertEquals(Long.MAX_VALUE, b.checkNanos(1, 32 * S));
    }

    @Test
    void adversarialChurnAgainstActualHistory() {
        BigInteger unit = BigInteger.valueOf(S).pow(2);
        for (double rate : new double[] {0.125, 3.5, 1000000000}) {
            var policy = new LimitPolicy("churn", rate, 3, 60);
            var gate = RatebraidLimiter.builder().withExactLedger(67).withSketch(2, 13).build();
            var b = gate.bind(policy);
            var r = new Random(123);
            var due = new BigInteger[173];
            var perNano = BigInteger.valueOf(FixedPointQuota.grant(policy, 1, -1).rate());
            long t = 0;
            for (int i = 0; i < 100000; i++) {
                int k = r.nextInt(due.length);
                t += i % 511 == 0 ? 3 * S : r.nextInt(1500000);
                BigInteger now = perNano.multiply(BigInteger.valueOf(t));
                var next = (due[k] == null ? now : due[k].max(now)).add(unit);
                if (b.checkNanos(k, t) == 0) {
                    assertTrue(next.compareTo(now.add(unit.multiply(BigInteger.valueOf(3)))) <= 0);
                    due[k] = next;
                }
            }
            // Continuous saturation need not leave any free resident.
            // Drain all outstanding debt and deliberately force reuse.
            for (int k = 0; k < 173; k++) {
                assertEquals(0, b.checkNanos(10000L + k, t + (k + 1L) * 32 * S));
            }
            assertTrue(gate.storageStats("churn").expiredReuses() > 0);
            if (rate < 1e9) {
                assertTrue(gate.storageStats("churn").overflowWrites() > 0);
            }
        }
    }

    @Test
    void concurrentUpdatesAndIndependentBudgets() throws Exception {
        var gate = tiny().build();
        var b = gate.bind(new LimitPolicy("x", 1, 99, 60));
        var root = gate.bindPinned(new LimitPolicy("root", 1, 198, 60), 0);
        var pool = Executors.newFixedThreadPool(8);
        var begin = new CountDownLatch(1);
        var count = new AtomicInteger[2];
        var jobs = new java.util.ArrayList<java.util.concurrent.Future<?>>();
        for (int j = 0; j < 2; j++) {
            count[j] = new AtomicInteger();
        }
        try {
            for (int w = 0; w < 8; w++) {
                int worker = w;
                jobs.add(
                        pool.submit(
                                () -> {
                                    var q = gate.newBatch();
                                    begin.await();
                                    for (int i = 0; i < 1000; i++) {
                                        int k = (worker + i) % 2;
                                        q.add(b, k);
                                        q.add(root, 0);
                                        if (q.checkNanos(0) == 0) {
                                            count[k].incrementAndGet();
                                        }
                                    }
                                    return null;
                                }));
            }
            begin.countDown();
            for (var job : jobs) {
                job.get(30, TimeUnit.SECONDS);
            }
            for (var counter : count) {
                assertEquals(99, counter.get());
            }
            assertTrue(root.checkNanos(0, 0) > 0);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void invalidCapacity() {
        assertThrows(IllegalArgumentException.class, () -> tiny().withExactLedger(0));
    }
}
