package io.ratebraid.benchmarks;

import io.github.bucket4j.Bucket;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.ratebraid.api.Ratebraid;
import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Contended, non-waiting single key. Compare only the two stable outcomes. */
@State(Scope.Benchmark)
public class CompetitiveBenchmark {
    @Param({"ratebraid", "fast", "atomic", "bucket4j", "resilience4j", "exact"})
    public String engine;
    @Param({"true", "false"})
    public boolean allow;
    private BooleanSupplier check;

    @Setup
    public void setup() {
        int capacity = allow ? 1_000_000_000 : 1;
        Duration period = allow ? Duration.ofSeconds(1) : Duration.ofDays(1);
        check = create(engine, capacity, period, capacity / (double) period.toSeconds());
        if (!check.getAsBoolean()) {
            throw new AssertionError("expected a full bucket");
        }
    }

    static BooleanSupplier create(String engine, int capacity, Duration period, double rate) {
        return switch (engine) {
            case "ratebraid", "fast" -> {
                var builder = RatebraidLimiter.builder().withPolicies(List.of()).withConservationLedger();
                if (engine.equals("fast")) {
                    builder.withPinnedRejection();
                }
                var limiter = builder.build();
                var budget = limiter.bindPinned(new LimitPolicy("route", rate, capacity, 1), 1);
                yield () -> budget.checkNanos(1, System.nanoTime()) == 0;
            }
            case "atomic" -> {
                var bucket = Ratebraid.pinned(capacity, period, capacity, false);
                yield () -> bucket.checkNanos() == 0;
            }
            case "bucket4j" -> {
                var bucket = Bucket.builder().withNanosecondPrecision()
                        .addLimit(b -> b.capacity(capacity).refillGreedy(capacity, period)).build();
                yield () -> bucket.tryConsume(1);
            }
            case "resilience4j" -> RateLimiter.of("route", RateLimiterConfig.custom().limitForPeriod(capacity)
                    .limitRefreshPeriod(period).timeoutDuration(Duration.ZERO).build())::acquirePermission;
            case "exact" -> new Exact(capacity, period.toNanos() / capacity);
            default -> throw new IllegalArgumentException(engine);
        };
    }

    @Benchmark
    public boolean admission() {
        boolean granted = check.getAsBoolean();
        if (granted != allow) {
            throw new AssertionError("unexpected outcome");
        }
        return granted;
    }

    private static final class Exact implements BooleanSupplier {
        private final long cap;
        private final long interval;
        private long debt;
        private long previous = System.nanoTime();

        Exact(int capacity, long interval) {
            this.interval = interval;
            cap = capacity * interval;
        }

        public synchronized boolean getAsBoolean() {
            long now = System.nanoTime();
            debt = Math.max(0, debt - (now - previous));
            previous = now;
            if (debt > cap - interval) {
                return false;
            }
            debt += interval;
            return true;
        }
    }
}
