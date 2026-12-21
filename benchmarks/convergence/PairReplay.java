package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicLong;

/** Single-driver virtual time. Four logical workers, one pair per offer. */
public final class PairReplay {
    static final int N = 32000;
    static final long SECOND = 1_000_000_000L;
    static final int RATE = 100000;
    static final int BURST = 10000;

    static void run(String arm, int seed, boolean graph, boolean emit) throws Exception {
        var rng = new SplittableRandom(seed);
        var clock = new AtomicLong();
        boolean escrow = arm.endsWith("-escrow");
        var b = RatebraidLimiter.builder().withPolicies(List.of()).withConservationLedger()
                .withMaxPolicies(5).withSketch(4, 2048).withShardCapacity(12288);
        int arena = arm.equals("packed-fit") ? 32768 : 45056;
        if (arm.equals("mirror-wide")) {
            b.withShardCapacity(1024).withSketch(4, 4096);
        } else if (arm.startsWith("packed")) {
            b.withShardCapacity(65536).withSegmentedExactMemory(arena, 1024, 16);
        } else if (arm.equals("sparse")) {
            b.withShardCapacity(65536).withSharedExactMemory(45056, 1024, 16);
        } else if (arm.equals("isolated")) {
            b.withLifecycleAwareLedger();
        } else if (!arm.equals("mirror") && !arm.equals("mirror-escrow")) {
            throw new IllegalArgumentException(arm);
        }
        if (escrow) {
            b.withIncrementalPairEscrow(4).withEscrowClock(clock::get);
        }
        var limiter = b.build();
        var root = limiter.bindPinned(new LimitPolicy("root", RATE, BURST, 60), 0);
        var budgets = new RatebraidLimiter.Budget[4];
        var batches = new RatebraidLimiter.AdmissionBatch[4];
        for (int j = 0; j < 4; j++) {
            budgets[j] = limiter.bind(new LimitPolicy("p" + j, .125, 1, 60));
            batches[j] = escrow ? limiter.newBatch(j) : limiter.newBatch();
        }
        long[][] expires = new long[4][3 * N];
        long[][] ideal = new long[4][3 * N];
        long credit = BURST * SECOND;
        long last = 0;
        String[] phases = {"balanced", "skew", "overlap"};
        for (int phase = 0; phase < 3; phase++) {
            long start = (new long[]{1, 11, 13})[phase] * SECOND;
            clock.set(start);
            long before = System.nanoTime();
            int released = limiter.reclaimSharedExactMemory(start, 5 * 65536 / 16);
            long maintenance = System.nanoTime() - before;
            long[] timing = new long[N];
            long[] successes = new long[N];
            int grants = 0, oracle = 0, falseDenials = 0, protectedGrants = 0, protectedIdeal = 0;
            int policy = 0, id = 0;
            for (int i = 0; i < N; i++) {
                long now = start + i * 20000L;
                clock.set(now);
                // Repeat the previous policy and key once per twenty requests.
                if (i % 20 != 19) {
                    id = phase * N + i;
                    policy = phase == 0 ? rng.nextInt(4) : rng.nextInt(20) == 0 ? 3 : phase - 1;
                }
                // The route can serve the entire trace at 50k/s. Check every real debit anyway.
                credit = Math.min(BURST * SECOND, credit + RATE * (now - last));
                last = now;
                boolean legal = credit >= SECOND && now >= expires[policy][id];
                if (now >= ideal[policy][id]) {
                    ideal[policy][id] = now + 8 * SECOND;
                    oracle++;
                    if (policy == 3) {
                        protectedIdeal++;
                    }
                }
                var batch = batches[rng.nextInt(10) == 0 ? rng.nextInt(4) : 0];
                long t0 = graph ? 0 : System.nanoTime();
                batch.add(root, 0);
                batch.add(budgets[policy], id);
                boolean ok = batch.checkNanos(now) == 0;
                timing[i] = graph ? 0 : System.nanoTime() - t0;
                if (ok) {
                    if (!legal) {
                        throw new AssertionError("unsafe grant " + arm + "/" + phase + "/" + i);
                    }
                    credit -= SECOND;
                    expires[policy][id] = now + 8 * SECOND;
                    successes[grants++] = timing[i];
                    if (policy == 3) {
                        protectedGrants++;
                    }
                } else if (legal) {
                    falseDenials++;
                }
            }
            if (emit) {
                Arrays.sort(timing);
                Arrays.sort(successes, 0, grants);
                int live = limiter.liveSharedExactSlots();
                int mapped = arm.startsWith("packed") || arm.equals("sparse")
                        ? arena - 16 * limiter.availableSharedExactPages() : 0;
                if (live > mapped || mapped < 0 || grants > oracle || grants == 0) {
                    throw new AssertionError("invalid counters");
                }
                long bytes = graph ? Footprint.bytes(limiter) : 0;
                System.out.printf("%s,%d,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",
                        arm, seed, phases[phase], N, grants, oracle, falseDenials, protectedGrants,
                        protectedIdeal, timing[N * 99 / 100 - 1], timing[N * 999 / 1000 - 1],
                        successes[(grants * 99 - 1) / 100], maintenance, released, mapped, live, bytes);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        boolean graph = args[2].equals("graph");
        if (!graph) {
            for (int i = 0; i < 4; i++) {
                run(args[0], -i, false, false);
            }
        }
        run(args[0], Integer.parseInt(args[1]), graph, true);
    }
}
