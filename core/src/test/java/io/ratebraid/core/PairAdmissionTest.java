package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PairAdmissionTest {
    private static RatebraidLimiter limiter() {
        return RatebraidLimiter.builder().withPolicies(List.of()).withConservationLedger()
                .withPinnedRejection().build();
    }

    @Test
    void compareWithGenericDuplicatePath() {
        var a = limiter();
        var b = limiter();
        var route = new LimitPolicy("route", 7.5, 3, 1);
        var user = new LimitPolicy("user", 3.125, 2, 1);
        var aRoute = a.bindPinned(route, 1);
        var bRoute = b.bindPinned(route, 1);
        var aUser = a.bind(user);
        var bUser = b.bind(user);
        var pair = a.newBatch();
        var generic = b.newBatch();
        var rng = new SplittableRandom(124);
        long now = Long.MAX_VALUE - 1_000_000_000L;
        for (int i = 0; i < 100_000; i++) {
            long key = rng.nextInt(4);
            now += rng.nextLong(-10_000_000, 100_000_000);
            if (i % 5 == 0) {
                assertEquals(bRoute.checkNanos(1, now), aRoute.checkNanos(1, now));
                continue;
            }
            if (i % 2 == 0) {
                pair.add(aUser, key);
                pair.add(aRoute, 1);
            } else {
                pair.add(aRoute, 1);
                pair.add(aUser, key);
            }
            generic.add(bRoute, 1);
            generic.add(bUser, key);
            generic.add(bRoute, 1);
            assertEquals(generic.checkNanos(now), pair.checkNanos(now));
        }
    }

    @Test
    void reversedOrderAndRejectedSiblingCannotLeakDebits() throws Exception {
        var core = limiter();
        var first = core.bindPinned(new LimitPolicy("root", 1, 130, 1), 1);
        var second = core.bindPinned(new LimitPolicy("peer", 1, 100, 1), 1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var f = pool.submit(() -> spend(core, first, second));
            var r = pool.submit(() -> spend(core, second, first));
            assertEquals(100, f.get(10, TimeUnit.SECONDS) + r.get(10, TimeUnit.SECONDS));
            for (int i = 0; i < 30; i++) {
                assertEquals(0, first.checkNanos(1, 0));
            }
            assertEquals(1_000_000_000L, first.checkNanos(1, 0));
        } finally {
            pool.shutdownNow();
        }
    }

    private static int spend(RatebraidLimiter core, RatebraidLimiter.Budget a, RatebraidLimiter.Budget b) {
        var batch = core.newBatch();
        int spent = 0;
        for (int i = 0; i < 500; i++) {
            batch.add(a, 1);
            batch.add(b, 1);
            if (batch.checkNanos(0) == 0) {
                spent++;
            }
        }
        return spent;
    }
}
