package io.ratebraid.core;

import io.ratebraid.core.observability.RatebraidMetrics;
import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class CombiningTest {
    private static final class Telemetry implements RatebraidMetrics {
        final ThreadLocal<int[]> counters = ThreadLocal.withInitial(() -> new int[2]);

        @Override
        public void recordAllowed() {
            counters.get()[0]++;
        }

        @Override
        public void recordBlocked() {
            counters.get()[1]++;
        }
    }

    @Test
    void reusableBatchesAcrossTwoRoutesWithIndependentWriters() throws Exception {
        var metrics = new Telemetry();
        var owner = RatebraidLimiter.builder().withPolicies(List.of()).withConservationLedger()
                .withPinnedRejection().withMetrics(metrics).build();
        var roots = new RatebraidLimiter.Budget[]{
                owner.bindPinned(new LimitPolicy("first", 1, 29001, 1), 0),
                owner.bindPinned(new LimitPolicy("second", 1, 43001, 1), 1)
        };
        var account = owner.bind(new LimitPolicy("account", 1, 51001, 1));
        int n = 12;
        int loops = 15000;
        var gate = new CyclicBarrier(n);
        var pool = Executors.newFixedThreadPool(n);
        var results = new ArrayList<Future<int[]>>();
        try {
            for (int j = 0; j < n; j++) {
                int w = j;
                results.add(pool.submit(() -> {
                    var batch = owner.newBatch();
                    var grants = new int[5];
                    gate.await(15, TimeUnit.SECONDS);
                    for (int i = 0; i < loops; i++) {
                        int route = (i / 16 + w) & 1;
                        int key = 2 + ((i + w) & 1);
                        long retry;
                        if (w == 0) {
                            retry = account.checkNanos(key, 0);
                        } else if (w == 1) {
                            retry = roots[route].checkNanos(route, 0);
                        } else {
                            batch.add(account, key);
                            batch.add(roots[route], route);
                            if (w == 2) {
                                batch.add(account, key);
                            }
                            retry = batch.checkNanos(0);
                        }
                        if (retry == 0) {
                            grants[4]++;
                            if (w != 0) {
                                grants[route]++;
                            }
                            if (w != 1) {
                                grants[key]++;
                            }
                        } else {
                            assertEquals(1_000_000_000L, retry);
                        }
                    }
                    assertEquals(grants[4], metrics.counters.get()[0]);
                    assertEquals(loops - grants[4], metrics.counters.get()[1]);
                    return grants;
                }));
            }
            int[] total = new int[5];
            for (var result : results) {
                int[] row = result.get(30, TimeUnit.SECONDS);
                for (int k = 0; k < total.length; k++) {
                    total[k] += row[k];
                }
            }
            assertEquals(n * loops, owner.stats().totalRequests());
            assertEquals(n * loops - total[4], owner.stats().blockedRequests());
            reconcile(roots[0], 0, 29001, total[0]);
            reconcile(roots[1], 1, 43001, total[1]);
            reconcile(account, 2, 51001, total[2]);
            reconcile(account, 3, 51001, total[3]);
        } finally {
            pool.shutdownNow();
        }
    }

    private static void reconcile(RatebraidLimiter.Budget budget, long key, int cap, int spent) {
        int observed = 0;
        while (observed <= cap && budget.checkNanos(key, 0) == 0) {
            observed++;
        }
        assertEquals(cap, spent + observed);
    }
}
