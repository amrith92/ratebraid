package io.ratebraid.benchmarks;

import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;

import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.*;

import static io.ratebraid.benchmarks.ArchetypeReplay.*;

/**
 * Shared root and independent keyed quotas; four workers run same-timestamp
 * 100 ms waves. Virtual time advances only after all workers finish and grants
 * have been independently audited. Dispatch-to-join throughput includes the
 * executor barrier, excludes trace generation/verification. Not a load test.
 */
public final class DynamicCardinalityConcurrent {
    interface WorkerGate { boolean admit(Request req); }
    static WorkerGate[] workers(String engine, int width, int count, int hot, Scenario s) {
        var result = new WorkerGate[count];
        if (engine.equals("ratebraid") || engine.equals("hybrid")) {
            var builder = RatebraidLimiter.builder().withPolicies(List.of()).withConservationLedger()
                    .withSketch(4, width).withShardCapacity(hot);
            if (engine.equals("hybrid")) {
                builder.withLifecycleAwareLedger();
            }
            var limiter = builder.build();
            var budgets = new RatebraidLimiter.Budget[s.limits().length];
            for (int i = 0; i < budgets.length; i++) {
                var l = s.limits()[i];
                var policy = new LimitPolicy(l.name(), l.rate(), l.burst(), 60);
                budgets[i] = l.pinned() ? limiter.bindPinned(policy, 1) : limiter.bind(policy);
            }
            for (int w = 0; w < count; w++) {
                var batch = limiter.newBatch();
                result[w] = r -> {
                    for (int i = 0; i < budgets.length; i++) {
                        batch.add(budgets[i], r.keys[i]);
                    }
                    return batch.checkNanos(r.time) == 0;
                };
            }
        } else {
            var life = new Lifecycle();
            Gate gate = switch (engine) {
                case "exact-fifo" -> new DeadlineExact(s, 0, life);
                case "exact-fifo-fixed" -> new DeadlineExact(s, width, life);
                case "exact-shrink" -> new PrimitiveExact(s, false, 0, life, true);
                case "exact-fixed" -> new PrimitiveExact(s, false, width, life, false);
                case "bucket4j" -> new Buckets(s);
                default -> throw new IllegalArgumentException(engine);
            };
            // All operations touch the same root, so a whole-transaction monitor
            // is a simple correct baseline. It is not a claim about optimal locking.
            Arrays.fill(result, (WorkerGate) r -> {
                 synchronized (gate) {
                 return gate.admit(r); } });
        }
        return result;
    }
    static void run(String engine, int width, int count, long seed, int hot, boolean emit) throws Exception {
        var s = DynamicCardinality.scenario(64);
        var actual = new Oracle(s, false);
        var gates = workers(engine, width, count, hot, s);
        var pool = Executors.newFixedThreadPool(count);
        var random = new SplittableRandom(seed);
        long now = DynamicCardinality.SECOND, ordinal = 0, prior = 0, firstPressure = 0;
        long totalUnsafe = 0;
        if (emit) {
            System.out.println("engine,width,hot,workers,seed,phase,offers,grants,goodOffered,goodGranted," +
                "unsafe,p50ns,p99ns,p999ns,maxNs,waveOpsPerSecond");
        }
        try {
            for (var phase : DynamicCardinality.PHASES) {
                int offers = phase.rate() * phase.seconds();
                long[] timings = new long[offers];
                long offeredGood = 0, good = 0, grants = 0, unsafe = 0, wall = 0;
                int offset = 0;
                if (phase.name().equals("pressure-1")) {
                    firstPressure = ordinal + 1;
                }
                for (int wave = 0; wave < phase.seconds() * 10; wave++) {
                    int n = phase.rate() / 10;
                    long[] ids = new long[n];
                    boolean[] cohort = new boolean[n], granted = new boolean[n];
                    final int base = offset;
                    final long tick = now;
                    for (int j = 0; j < n; j++) {
                        cohort[j] = random.nextInt(10) == 0;
                        if (cohort[j]) {
                            offeredGood++;
                        }
                        long id;
                        if (phase.name().equals("returning")) {
                            id = firstPressure + 1 + 2L * (base + j);
                        } else if (base + j > 0 && random.nextInt(20) == 0) {
                            id = prior;
                        } else {
                            id = ++ordinal;
                        }
                        ids[j] = id; prior = id;
                    }
                    var start = new CountDownLatch(1);
                    var ready = new CountDownLatch(count);
                    Future<?>[] futures = new Future<?>[count];
                    for (int w = 0; w < count; w++) {
                        final int worker = w;
                        futures[w] = pool.submit(() -> {
                            Request r = new Request(3);
                            r.time = tick; r.keys[0] = 1;
                            ready.countDown(); start.await();
                            for (int j = worker; j < n; j += count) {
                                long id = ids[j];
                                r.keys[1] = key(id);
                                r.keys[2] = key((id % 8 == 0 ? id - 1 : id) + 10_000_000L);
                                long begin = System.nanoTime();
                                granted[j] = gates[worker].admit(r);
                                timings[base + j] = System.nanoTime() - begin;
                            }
                            return null;
                        });
                    }
                    ready.await();
                    long begin = System.nanoTime();
                    start.countDown();
                    for (var future : futures) {
                        future.get();
                    }
                    wall += System.nanoTime() - begin;
                    // At one timestamp, debit counts commute: any ordering of grants
                    // yields the same quota envelope, irrespective of rejected offers.
                    Request r = new Request(3); r.keys[0] = 1; r.time = tick;
                    for (int j = 0; j < n; j++) {
                        if (granted[j]) {
                        long id = ids[j];
                        r.keys[1] = key(id);
                        r.keys[2] = key((id % 8 == 0 ? id - 1 : id) + 10_000_000L);
                        if (!actual.eligible(r)) {
                            unsafe++;
                        } else {
                            actual.commit(r);
                        }
                        grants++; if (cohort[j]) {
                            good++;
                        }
                    }
                    }
                    offset += n;
                    now += DynamicCardinality.SECOND / 10;
                }
                Arrays.sort(timings);
                if (emit) {
                    System.out.printf("%s,%d,%d,%d,%d,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.2f%n",
                        engine, width, hot, count, seed, phase.name(), offers, grants, offeredGood, good, unsafe,
                        DynamicCardinality.quantile(timings, .5), DynamicCardinality.quantile(timings, .99),
                        DynamicCardinality.quantile(timings, .999), timings[offers - 1], offers * 1e9 / wall);
                }
                totalUnsafe += unsafe;
                if (totalUnsafe != 0) {
                    throw new AssertionError("unsafe admission");
                }
            }
        } finally {
             pool.shutdownNow();
             }
    }
    public static void main(String[] args) throws Exception {
        int width = Integer.parseInt(args[1]), count = Integer.parseInt(args[2]),
            hot = args.length > 4 ? Integer.parseInt(args[4]) : 4096;
        long seed = Long.parseLong(args[3]);
        if (args.length > 5 && args[5].equals("warm")) {
            run(args[0], width, count, seed + 99991, hot, false);
            System.gc();
        }
        run(args[0], width, count, seed, hot, true);
    }
}
