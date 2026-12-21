package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class SharedPairTest {
    private static RatebraidLimiter limiter(boolean empty) {
        return RatebraidLimiter.builder().withPolicies(List.of()).withConservationLedger()
                .withEmptyStart(empty).withPinnedRejection().withShardCapacity(4).withSketch(2, 1).build();
    }

    @Test
    void integralShortcutMatchesGeneralRefillAndObservationWindows() {
        for (long rate : new long[]{0, 1, 80_000, 1_000_000_000}) {
            for (boolean pinned : new boolean[]{false, true}) {
                var window = Duration.ofNanos(17);
                var actual = pinned ? new PermitLedger(window, 0, true, false)
                        : new PermitLedger(4, 2, 1, window, true, false);
                var reference = pinned ? new PermitLedger(window, 0, true, false)
                        : new PermitLedger(4, 2, 1, window, true, false);
                var grant = new FixedPointQuota.Grant(rate * FixedPointQuota.ONE, 3 * FixedPointQuota.ONE, -1);
                long now = Long.MAX_VALUE - 3000;
                actual.advanceFixed(now, grant, grant.cap());
                reference.advanceFixed(now, grant, grant.cap());
                long[] gaps = {0, 1, 16, 17, 999_999_999, 1_000_000_000, 1_000_000_001, 10_000_000_000L};
                for (int i = 0; i < 4096; i++) {
                    now += gaps[i % gaps.length];
                    reference.advanceFixed(now, grant, 0);
                    actual.advanceStatic(now, actual.epochAt(now), grant);
                    for (int k = 0; k < 5; k++) {
                        assertEquals(debit(reference), debit(actual));
                        assertEquals(reference.observations(7), actual.observations(7));
                    }
                }
            }
        }
    }

    private static long debit(PermitLedger ledger) {
        var probe = new PermitLedger.Probe();
        long retry = ledger.prepare(7, 0, 0, probe);
        if (retry == 0) {
            ledger.commit(7, probe);
        }
        return retry;
    }

    @Test
    void laterRouteClockOverridesSampledAccountEpoch() {
        var core = RatebraidLimiter.builder().withConservationLedger().withPolicies(List.of())
                .withSliceWindow(Duration.ofNanos(10)).build();
        var route = core.bindPinned(new LimitPolicy("r", 1, 10, 1), 0);
        var account = core.bind(new LimitPolicy("a", 1, 10, 1));
        assertEquals(0, account.checkNanos(7, 1));
        assertEquals(0, route.checkNanos(0, 12));
        var pair = core.newBatch();
        pair.add(route, 0);
        pair.add(account, 7);
        assertEquals(0, pair.checkNanos(5));
        assertEquals(1, core.sketchEstimate(7));
        assertEquals(0, account.checkNanos(7, 15));
        assertEquals(2, core.sketchEstimate(7));
    }

    @Test
    void compareRetryAndDebitAcrossRebasesAndHotEviction() {
        // One cell and one four-way set remove salt-dependent placement.
        for (boolean empty : new boolean[]{false, true}) {
            var left = limiter(empty);
            var right = limiter(empty);
            var route = new LimitPolicy("route", 750_000_000.25, 7, 1);
            var key = new LimitPolicy("key", 999_999_999.875, 5, 1);
            var r = left.bindPinned(route, 0);
            var refR = right.bindPinned(route, 0);
            var a = left.bind(key);
            var refA = right.bind(key);
            var pair = left.newBatch();
            var generic = right.newBatch();
            var random = new SplittableRandom(2901);
            long now = Long.MAX_VALUE - 1000;
            for (int i = 0; i < 80_000; i++) {
                // Run one key long enough to promote it, then force rebases.
                long id = (i / 24) % 9;
                now += i % 157 == 0 ? 1_500_000_001L : random.nextInt(-1, 3);
                if (i % 11 == 0) {
                    assertEquals(refR.checkNanos(0, now + 2), r.checkNanos(0, now + 2));
                } else if (i % 13 == 0) {
                    assertEquals(refA.checkNanos(id, now), a.checkNanos(id, now));
                } else {
                    pair.add(a, id);
                    pair.add(r, 0);
                    generic.add(refR, 0);
                    generic.add(refA, id);
                    generic.add(refR, 0);
                    assertEquals(generic.checkNanos(now), pair.checkNanos(now));
                }
            }
        }
    }

    @Test
    void singlesPairsAndTriplesShareOneLockOrderAndOneDebitHistory() throws Exception {
        var core = limiter(false);
        var route = core.bindPinned(new LimitPolicy("route", 1, 6000, 1), 1);
        var account = core.bind(new LimitPolicy("account", 1, 5000, 1));
        var peer = core.bindPinned(new LimitPolicy("peer", 1, 700, 1), 2);
        var barrier = new CyclicBarrier(8);
        var pool = Executors.newFixedThreadPool(8);
        var results = new ArrayList<Future<Integer>>();
        try {
            for (int i = 0; i < 8; i++) {
                int w = i;
                results.add(pool.submit(() -> {
                    var batch = core.newBatch();
                    int grants = 0;
                    barrier.await(10, TimeUnit.SECONDS);
                    for (int j = 0; j < 3000; j++) {
                        if (w == 0) {
                            grants += route.checkNanos(1, 0) == 0 ? 1 : 0;
                        } else if (w == 1) {
                            grants += account.checkNanos(7, 0) == 0 ? 1 : 0;
                        } else {
                            if (w >= 5) {
                                batch.add(peer, 2);
                            }
                            batch.add(account, 7);
                            batch.add(route, 1);
                            grants += batch.checkNanos(0) == 0 ? 1 : 0;
                        }
                    }
                    return grants;
                }));
            }
            int routes = 0;
            int accounts = 0;
            int peers = 0;
            for (int w = 0; w < 8; w++) {
                int n = results.get(w).get(15, TimeUnit.SECONDS);
                routes += w == 1 ? 0 : n;
                accounts += w == 0 ? 0 : n;
                peers += w >= 5 ? n : 0;
            }
            drain(route, 1, 6000 - routes);
            drain(account, 7, 5000 - accounts);
            drain(peer, 2, 700 - peers);
        } finally {
            pool.shutdownNow();
        }
    }

    private static void drain(RatebraidLimiter.Budget budget, long key, int remaining) {
        for (int i = 0; i < remaining; i++) {
            assertEquals(0, budget.checkNanos(key, 0));
        }
        assertEquals(1_000_000_000L, budget.checkNanos(key, 0));
        assertEquals(Math.max(0, remaining), remaining);
    }
}
