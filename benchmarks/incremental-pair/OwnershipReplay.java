package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** Identical arrival traces with abrupt owner changes, independent of the host clock. */
public final class OwnershipReplay {
    private static void run(String mode, int period, int dwell) {
        var time = new AtomicLong();
        var builder = RatebraidLimiter.builder().withConservationLedger().withEscrowClock(time::get)
                .withPolicies(List.of()).withShardCapacity(65536);
        boolean async = mode.equals("async");
        boolean shared = mode.equals("shared");
        if (async) builder.withAsyncPairEscrow(8);
        if (mode.equals("certified")) builder.withCertifiedPairEscrow(8);
        var limiter = builder.build();
        var route = limiter.bindPinned(new LimitPolicy("route", 80000, 800, 60), 42);
        var account = limiter.bind(new LimitPolicy("account", 1000000, 1000000, 60));
        var batches = new RatebraidLimiter.AdmissionBatch[8];
        for (int w = 0; w < 8; w++) batches[w] = shared ? limiter.newBatch() : limiter.newBatch(w);
        time.set(9_000_000);
        int grants = 0, pool = 720, changes = 0, visits = 0;
        for (int tick = 0; tick < 2000; tick++) {
            time.addAndGet(1_000_000);
            pool = Math.min(800, pool + 80);
            if (period > 0 && tick != 0 && tick % period == 0) {
                long start = limiter.escrowWorkerVisits();
                limiter.rebalancePairEscrow();
                long cost = limiter.escrowWorkerVisits() - start;
                if (cost < 8 || cost > 24) throw new AssertionError("pass work");
                visits += (int) cost;
                changes++;
            }
            int hot = dwell == 0 ? 0 : (tick / dwell) % 8;
            for (int j = 0; j < 120; j++) {
                int owner = dwell < 0 ? j % 8 : hot;
                var b = batches[owner];
                b.add(route, 42);
                b.add(account, 120L * tick + j);
                if (b.checkNanos(time.get()) == 0) {
                    if (--pool < 0) throw new AssertionError("route overspend");
                    grants++;
                }
            }
            if (async && limiter.escrowWorkerVisits() != visits) throw new AssertionError("inline reclaim");
        }
        if (shared && grants != 160720) throw new AssertionError("pooled reference");
        System.out.printf("%s,%d,%d,%d,%d,%d,%d%n", mode, period, dwell, grants, 160720, changes,
                shared ? 0 : limiter.escrowWorkerVisits());
    }

    public static void main(String[] args) {
        System.out.println("engine,periodMs,dwellMs,grants,bound,passes,visits");
        for (int dwell : new int[]{-1, 0, 1, 5, 20, 100, 500}) {
            run("shared", 0, dwell);
            run("certified", 0, dwell);
            for (int period : new int[]{0, 1, 5, 20, 100}) run("async", period, dwell);
        }
    }
}
