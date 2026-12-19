package io.ratebraid.benchmarks;

import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
import org.openjdk.jmh.annotations.*;

import java.util.concurrent.TimeUnit;

/**
 * Each JMH thread owns a limiter. Warmup and measurement share a live population. Virtual time
 * advances on each attempt, including denials. Use the concurrent replay for multiple workers
 * contending on one ledger.
 */
@State(Scope.Thread)
@BenchmarkMode({Mode.AverageTime, Mode.SampleTime})
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 2, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(2)
public class PackedChurnBenchmark {
    @Param({"96000", "192000"})
    public int offered;

    @Param({"112000"})
    public int slots;

    private RatebraidLimiter.Budget budget;
    private long sequence, now, extra, step, remainder;

    @Setup(Level.Trial)
    public void setup() {
        var limiter = RatebraidLimiter.builder().withPackedLedger(slots, 0, false).build();
        budget = limiter.bind(new LimitPolicy("key", 1, 1, 1));
        step = 1_000_000_000L / offered;
        remainder = 1_000_000_000L % offered;
        sequence = now = extra = 0;
        // Start in turnover even on short warmups.
        for (int i = 0; i < 3 * offered; i++) {
            attempt();
        }
    }

    private long attempt() {
        extra += remainder;
        now += step;
        if (extra >= offered) {
            now++;
            extra -= offered;
        }
        return budget.checkNanos(sequence++, now);
    }

    @AuxCounters(AuxCounters.Type.EVENTS)
    @State(Scope.Thread)
    public static class Counts {
        public long accepted;
        public long denied;
    }

    @Benchmark
    public long churn(Counts counts) {
        long wait = attempt();
        if (wait == 0) {
            counts.accepted++;
        } else {
            counts.denied++;
        }
        return wait;
    }
}
