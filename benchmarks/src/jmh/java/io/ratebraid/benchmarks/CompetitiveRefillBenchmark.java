package io.ratebraid.benchmarks;

import org.openjdk.jmh.annotations.AuxCounters;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

import java.time.Duration;
import java.util.function.BooleanSupplier;

/** Repeated depletion, publication and expiry. Measure actual grants separately from attempts. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
public class CompetitiveRefillBenchmark {
    @Param({"ratebraid", "fast", "atomic", "bucket4j", "resilience4j"})
    public String engine;
    private BooleanSupplier check;

    @Setup
    public void setup() {
        check = CompetitiveBenchmark.create(engine, 1, Duration.ofNanos(100_000), 10_000);
    }

    @State(Scope.Thread)
    @AuxCounters(AuxCounters.Type.OPERATIONS)
    public static class Outcomes {
        public long allowed;
        public long denied;
    }

    @Benchmark
    public boolean admission(Outcomes counts) {
        boolean granted = check.getAsBoolean();
        if (granted) {
            counts.allowed++;
        } else {
            counts.denied++;
        }
        return granted;
    }
}
