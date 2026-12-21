package io.ratebraid.core;

import io.ratebraid.core.observability.RatebraidStats;
import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PinnedDenialTest {
    private static final long SECOND = 1_000_000_000L;
    private static final LimitPolicy ROUTE = new LimitPolicy("route", 1, 1, 1);

    private static RatebraidLimiter.Builder builder() {
        return RatebraidLimiter.builder().withPolicies(List.of()).withPinnedRejection()
                .withShardCapacity(16).withSketch(2, 128);
    }

    private static PermitLedger pinned(RatebraidLimiter.Budget budget) throws ReflectiveOperationException {
        var field = budget.getClass().getDeclaredField("ledger");
        field.setAccessible(true);
        var policy = field.get(budget);
        var pin = policy.getClass().getDeclaredField("pinned");
        pin.setAccessible(true);
        return (PermitLedger) pin.get(policy);
    }

    @Test
    void stillRejectsWhileAnotherThreadHoldsTheLedgerLock() throws Exception {
        var stats = new RatebraidStats();
        var gate = builder().withStats(stats).withSliceWindow(Duration.ofNanos(100)).build();
        var route = gate.bindPinned(ROUTE, 1);
        assertEquals(0, route.checkNanos(1, 0));
        assertEquals(SECOND, route.checkNanos(1, 0));
        var ledger = pinned(route);
        var old = ledger.denial;
        assertNotNull(old);
        var other = Executors.newSingleThreadExecutor();
        ledger.lock.lock();
        try {
            assertEquals(SECOND - 100, other.submit(() -> route.checkNanos(1, 100)).get(5, TimeUnit.SECONDS));
        } finally {
            ledger.lock.unlock();
            other.shutdownNow();
        }
        assertEquals(0, gate.sketchEstimate(1));
        assertEquals(SECOND - 100, gate.checkNanos(1, ROUTE, 23));
        assertEquals(1, route.checkNanos(1, SECOND - 1));
        assertEquals(0, route.checkNanos(1, SECOND));
        assertEquals(0, old.retry(1));
        assertNull(ledger.denial);
        assertEquals(6, stats.totalRequests());
        assertEquals(4, stats.blockedRequests());
        assertEquals(1, gate.sketchEstimate(1));
    }

    @Test
    void retryParityAtWrapRebaseSaturationAndRegressingClocks() {
        var rng = new Random(7801);
        for (double rate : new double[]{0, 1e-9, 0.125, 1.5, 37.123456789, 999999999.5, 1e9}) {
            for (boolean empty : new boolean[]{false, true}) {
                var policy = new LimitPolicy("p", rate, 3, 1);
                var fast = builder().withEmptyStart(empty).build().bindPinned(policy, 7);
                var baseline = RatebraidLimiter.builder().withConservationLedger().withPolicies(List.of())
                        .withEmptyStart(empty).build().bindPinned(policy, 7);
                long now = Long.MAX_VALUE - 97;
                long wait = 0;
                for (int i = 0; i < 20000; i++) {
                    long step = switch (i % 29) {
                        case 0 -> Long.MAX_VALUE;
                        case 1, 2, 3, 4 -> 0;
                        case 6 -> Math.max(0, wait - 1);
                        case 7 -> 1;
                        default -> rng.nextInt(1_000_000);
                    };
                    now += step;
                    wait = baseline.checkNanos(7, now);
                    assertEquals(wait, fast.checkNanos(7, now));
                    if (i % 5 == 0) {
                        assertEquals(baseline.checkNanos(7, now - 123), fast.checkNanos(7, now - 123));
                    }
                }
            }
        }
    }

    @Test
    void batchesDrainTheClockAndNeverPartiallyDebit() throws Exception {
        var gate = builder().build();
        var route = gate.bindPinned(ROUTE, 1);
        var peer = gate.bindPinned(new LimitPolicy("peer", 1, 1, 1), 2);
        var batch = gate.newBatch();
        assertEquals(0, route.checkNanos(1, 0));
        assertEquals(SECOND, route.checkNanos(1, 0));
        assertEquals(1, route.checkNanos(1, SECOND - 1));
        var old = pinned(route).denial;
        batch.add(route, 1);
        batch.add(peer, 2);
        assertEquals(1, batch.checkNanos(0));
        assertEquals(0, old.retry(3));
        assertEquals(0, peer.checkNanos(2, 0));
        assertEquals(SECOND - 1, peer.checkNanos(2, SECOND));
        assertEquals(0, route.checkNanos(1, SECOND));
        assertEquals(SECOND, route.checkNanos(1, SECOND));
        assertEquals(0, route.checkNanos(9, SECOND));
        assertEquals(0, old.retry(42));
    }

    @Test
    void leaseReplacementAndDisabledBudgetsBypassCertificates() throws Exception {
        var gate = builder().withLeasedQuotaShare(1).build();
        var route = gate.bindPinned(new LimitPolicy("leased", 4, 4, 1), 1);
        gate.installQuotaLease(0.25, 1, Duration.ofSeconds(5), 0);
        assertEquals(SECOND, route.checkNanos(1, 0));
        assertNull(pinned(route).denial);
        gate.installQuotaLease(1, 2, Duration.ofSeconds(5), 10);
        assertEquals(SECOND / 4, route.checkNanos(1, 10));
        assertEquals(0, route.checkNanos(1, 10 + SECOND / 4));
        assertEquals(Long.MAX_VALUE, route.checkNanos(1, 10 + 5 * SECOND));
        var disabled = builder().build().bindPinned(new LimitPolicy("off", 0, 1, 1), 7);
        assertEquals(Long.MAX_VALUE, disabled.checkNanos(7, 0));
        assertNull(pinned(disabled).denial);
    }

    @Test
    void exactlyOneGrantAtEachContendedRefill() throws Exception {
        int threads = 8;
        var stats = new RatebraidStats();
        var gate = builder().withStats(stats).build();
        var route = gate.bindPinned(ROUTE, 1);
        var workers = Executors.newFixedThreadPool(threads);
        var barrier = new CyclicBarrier(threads);
        List<Future<Integer>> results = new ArrayList<>();
        int rounds = 200;
        try {
            for (int i = 0; i < threads; i++) {
                results.add(workers.submit(() -> {
                    int allowed = 0;
                    for (int t = 0; t < rounds; t++) {
                        barrier.await(10, TimeUnit.SECONDS);
                        long now = t * SECOND;
                        long wait = route.checkNanos(1, now);
                        assertTrue(wait == 0 || wait == SECOND);
                        if (wait == 0) {
                            allowed++;
                        }
                        barrier.await(10, TimeUnit.SECONDS);
                        for (int j = 1; j <= 100; j++) {
                            long retry = route.checkNanos(1, now + j);
                            assertTrue(retry >= SECOND - 100 && retry <= SECOND - j);
                        }
                    }
                    return allowed;
                }));
            }
            int total = 0;
            for (var f : results) {
                total += f.get(30, TimeUnit.SECONDS);
            }
            assertEquals(rounds, total);
            assertEquals(threads * rounds * 101L, stats.totalRequests());
            assertEquals(stats.totalRequests() - rounds, stats.blockedRequests());
        } finally {
            workers.shutdownNow();
        }
    }
}
