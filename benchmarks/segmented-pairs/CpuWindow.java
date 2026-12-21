package io.ratebraid.core;

import instructive.agent.Recorder;
import instructive.agent.Sampler;
import io.ratebraid.core.policy.LimitPolicy;
import java.nio.file.Path;
import java.util.List;

/** Disposable profiling only. Warm the same limiter before recording. */
public final class CpuWindow {
    private final RatebraidLimiter limiter = RatebraidLimiter.builder().withPolicies(List.of())
            .withMaxPolicies(5).withSketch(4, 512).withShardCapacity(22528)
            .withSegmentedExactMemory(48704, 6144, 16).build();
    private final RatebraidLimiter.Budget root = limiter.bindPinned(new LimitPolicy("route", 100000, 10000, 60), 0);
    private final RatebraidLimiter.Budget[] users = new RatebraidLimiter.Budget[4];
    private final RatebraidLimiter.AdmissionBatch batch = limiter.newBatch();
    private long now;
    private long id;
    private int round;

    private CpuWindow() {
        for (int i = 0; i < 4; i++) {
            users[i] = limiter.bind(new LimitPolicy("u" + i, 0.125, 1, 60));
        }
    }

    private long run(int offers) {
        int grants = 0;
        int first = round++ % 3;
        if ((round & 1) == 1) {
            now += 10_000_000_000L;
        } else {
            now += 100_000_000L;
        }
        limiter.reclaimSharedExactMemory(now, 5 * 64 * 24);
        for (int i = 0; i < offers; i++) {
            now += 20000;
            batch.add(root, 0);
            batch.add(users[i % 20 == 0 ? 3 : first], ++id);
            if (batch.checkNanos(now) == 0) {
                grants++;
            }
        }
        return grants;
    }

    public static void main(String[] args) throws Exception {
        CpuWindow w = new CpuWindow();
        int offers = Integer.parseInt(args[1]);
        for (int i = 0; i < 64; i++) {
            w.run(offers);
        }
        long granted = 0;
        if (!Sampler.methodTrackingAvailable() || !Sampler.codeCacheAvailable()) {
            throw new IllegalStateException("no compiled-code tracking");
        }
        try (Recorder rec = Recorder.create(Path.of(args[0]))) {
            Sampler.resetCounts();
            if (!Sampler.start()) {
                throw new IllegalStateException("sampler start");
            }
            for (int i = 0; i < Integer.parseInt(args[2]); i++) {
                granted += w.run(offers);
            }
            if (!Sampler.stop() || Sampler.cpuTicks() == 0) {
                throw new IllegalStateException("no samples");
            }
            System.out.println("ticks=" + Sampler.cpuTicks() + " grants=" + granted);
            rec.capture();
        }
    }
}
