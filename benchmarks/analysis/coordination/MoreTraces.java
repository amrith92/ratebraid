package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicLong;

/** Logical demand only. No wall-clock timing. */
public class MoreTraces {
    static final long U = LocalPermitEscrow.ONE;

    public static void main(String[] args) throws Exception {
        System.setProperty("ratebraid.benchmark.engine", "adaptive16");
        for (int n : new int[]{10, 50, 500, 2000}) {
            var test = new MigratingEscrowBenchmark();
            test.requestsPerOwner = n;
            test.setup();
            Field f = test.getClass().getDeclaredField("limiter");
            f.setAccessible(true);
            var pool = (RatebraidLimiter) f.get(test);
            Field owner = test.getClass().getDeclaredField("owner");
            owner.setAccessible(true);
            var counts = new MigratingEscrowBenchmark.Counts();
            var log = new DemandTrace("rotating-" + n, 4, n * 5, 80 * U, 400 * U, 60 * U, 300 * U, 0, 0);
            long last = 0;
            for (int i = 1; i <= 8000; i++) {
                int worker = owner.getInt(test);
                boolean ok = test.rotating(counts);
                long next = pool.escrowStats().slowAllowed();
                if (!ok || next - last > 1) throw new AssertionError();
                log.record(i * 5_000_000L, worker, true, true, ok, last < next);
                last = next;
            }
            log.close();
            test.verify();
        }

        // The placement experiment's serial attribution order, including warmup.
        for (int period : new int[]{50, 2500}) for (int offset : new int[]{1, 3}) {
            var now = new AtomicLong();
            var pool = RatebraidLimiter.builder().withEmptyStart(true).withEscrowClock(now::get)
                    .withLocalEscrow(16, 16, true).build();
            var budget = pool.bindPinned(new LimitPolicy("shared", 128000, 128, 60), 1);
            var batch = new RatebraidLimiter.AdmissionBatch[16];
            for (int i = 0; i < 16; i++) batch[i] = pool.newBatch(i);
            var log = new DemandTrace("placement-" + period + "-" + offset, 16, period,
                    128 * U, 128000 * U, 0, 0, 0, 0);
            long last = 0;
            for (int tick = 0; tick < 25000; tick++) {
                now.addAndGet(1_000_000);
                int hot = (tick / period) % 16;
                for (int call = 0; call < 16; call++) {
                    int worker = call < 10 ? hot : (hot + offset + (call - 10) / 2) % 16;
                    batch[worker].add(budget, 1);
                    if (batch[worker].checkNanos(0) != 0) throw new AssertionError();
                    long next = pool.escrowStats().slowAllowed();
                    log.record(now.get(), worker, true, true, true, last < next);
                    last = next;
                }
            }
            log.close();
        }
    }
}
