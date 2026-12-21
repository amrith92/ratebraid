package io.ratebraid.benchmarks;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.infra.ThreadParams;

import java.time.Duration;
import java.util.SplittableRandom;
import java.util.function.BooleanSupplier;

/** Interleave two contended routes in seeded blocks. Every result is checked. */
@State(Scope.Benchmark)
public class MixedAdmissionBenchmark {
    @Param({"ratebraid", "atomic", "bucket4j", "resilience4j"})
    public String engine;
    @Param({"10", "50", "90"})
    public int fundedPercent;
    private BooleanSupplier available;
    private BooleanSupplier depleted;

    @Setup
    public void setup() {
        available = CompetitiveBenchmark.create(engine, 1_000_000_000, Duration.ofSeconds(1), 1_000_000_000d);
        depleted = CompetitiveBenchmark.create(engine, 1, Duration.ofDays(1), 1d / 86400);
        if (!depleted.getAsBoolean()) {
            throw new AssertionError("unexpected cold start");
        }
    }

    @State(Scope.Thread)
    public static class Trace {
        private final int[] order = new int[10_000];
        private int index;

        @Setup
        public void setup(ThreadParams thread) {
            var random = new SplittableRandom(20261221L + thread.getThreadIndex());
            for (int i = 0; i < order.length; i++) {
                int j = random.nextInt(i + 1);
                order[i] = order[j];
                order[j] = i % 100;
            }
        }

        int next() {
            int outcome = order[index++];
            if (index == order.length) {
                index = 0;
            }
            return outcome;
        }
    }

    @Benchmark
    public boolean admission(Trace trace) {
        boolean expected = trace.next() < fundedPercent;
        boolean granted = (expected ? available : depleted).getAsBoolean();
        if (granted != expected) {
            throw new AssertionError("unexpected outcome");
        }
        return granted;
    }
}
