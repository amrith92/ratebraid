package io.ratebraid.benchmarks;

import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;

import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;

import static io.ratebraid.benchmarks.ArchetypeReplay.*;

/** Variable policy cardinality with 4 independently enforced budgets per admission. */
public final class SharedPoolReplay {
    private static final long SECOND = 1_000_000_000L;
    private static final int KEYED = 8;
    private static final int WIDTH = 2048;
    private static final int FIXED = 12288;
    private static final int RESERVE = 2048;
    private static final int SHARED = (FIXED - RESERVE) * KEYED;
    private static final int LOGICAL = 65536;
    private static final int RATE = 10_000;
    private static final int COUNT = 120_000;


    static Scenario scenario() {
        Limit[] limits = new Limit[KEYED + 1];
        limits[0] = p("root", RATE, RATE);
        for (int i = 1; i <= 6; i++) {
            limits[i] = new Limit("route-" + i, 64 * SECOND, 1, false);
        }
        limits[7] = k("device", 20, 40);
        limits[8] = k("tenant", 100, 200);
        return new Scenario("shared-pool", RATE, 1, limits);
    }

    static final class Hybrid implements Gate {
        enum Spill { DEFAULT, INDEXED, DIRECT }

        final RatebraidLimiter limiter;
        final RatebraidLimiter.AdmissionBatch batch;
        final RatebraidLimiter.Budget[] budgets;
        final int maintenance;
        final int arenaSlots;
        final int pageSize;
        Hybrid(Scenario s, boolean pooled, int sharedSlots, int pageSlots) {
            this(s, pooled, sharedSlots, pageSlots, false, LOGICAL);
        }
        Hybrid(Scenario s, boolean pooled, int sharedSlots, int pageSlots, boolean segmented, int ceiling) {
            this(s, pooled, sharedSlots, pageSlots, segmented, ceiling, false);
        }
        Hybrid(Scenario s, boolean pooled, int sharedSlots, int pageSlots, boolean segmented, int ceiling,
               boolean rotating) {
            this(s, pooled, sharedSlots, pageSlots, segmented, ceiling, rotating, 0);
        }
        Hybrid(Scenario s, boolean pooled, int sharedSlots, int pageSlots, boolean segmented, int ceiling,
               boolean rotating, int fineSlots) {
            this(s, pooled, sharedSlots, pageSlots, segmented, ceiling, rotating, fineSlots, false);
        }

        Hybrid(Scenario s, boolean pooled, int sharedSlots, int pageSlots, boolean segmented, int ceiling,
               boolean rotating, int fineSlots, boolean grouped) {
            this(s, pooled, sharedSlots, pageSlots, segmented, ceiling, rotating, fineSlots, grouped, false, false);
        }

        Hybrid(Scenario s, boolean pooled, int sharedSlots, int pageSlots, boolean segmented, int ceiling,
               boolean rotating, int fineSlots, boolean grouped, boolean blocks, boolean staged) {
            this(s, pooled, sharedSlots, pageSlots, segmented, ceiling, rotating, fineSlots, grouped,
                    blocks, staged, Spill.DEFAULT);
        }

        Hybrid(Scenario s, boolean pooled, int sharedSlots, int pageSlots, boolean segmented, int ceiling,
               boolean rotating, int fineSlots, boolean grouped, boolean blocks, boolean staged,
               Spill spill) {
            maintenance = 32 * (staged ? LOGICAL : ceiling) / pageSlots;
            arenaSlots = sharedSlots;
            pageSize = pageSlots;
            var builder = RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4, WIDTH)
                    .withShardCapacity(pooled ? ceiling : FIXED).withLifecycleAwareLedger();
            if (segmented) {
                builder.withSegmentedExactMemory(sharedSlots, RESERVE, pageSlots);
            } else if (pooled) {
                builder.withSharedExactMemory(sharedSlots, RESERVE, pageSlots);
            }
            if (rotating) {
                builder.withRotatingOverflow();
            }
            if (spill != Spill.DEFAULT) {
                builder.withIndexedOverflow(fineSlots, spill == Spill.DIRECT).withStagedAdmission(2, 1200);
            } else if (staged) {
                builder.withCompactOverflow(fineSlots).withStagedAdmission(2, 1200);
            } else if (blocks) {
                builder.withBlockOverflow(fineSlots);
            } else if (grouped) {
                builder.withGroupedOverflow(fineSlots);
            } else if (fineSlots > 0) {
                builder.withFineGrainedOverflow(fineSlots);
            }
            limiter = builder.build();
            batch = limiter.newBatch();
            budgets = new RatebraidLimiter.Budget[s.limits().length];
            for (int i = 0; i < budgets.length; i++) {
                Limit l = s.limits()[i];
                var policy = new LimitPolicy(l.name(), l.rate(), l.burst(), 60);
                budgets[i] = l.pinned() ? limiter.bindPinned(policy, 1) : limiter.bind(policy);
            }
        }
        public boolean admit(Request r) {
            for (int i = 0; i < r.keys.length; i++) {
                if (r.keys[i] != 0) {
                    batch.add(budgets[i], r.keys[i]);
                }
            }
            return batch.checkNanos(r.time) == 0;
        }
        int maintain(long now) {
            return limiter.reclaimSharedExactMemory(now, maintenance);
        }
        int free() {
            return limiter.availableSharedExactPages();
        }
    }

    static void run(String engine, String shape, long seed, boolean footprint, boolean emit) throws Exception {
        Scenario s = scenario();
        Gate gate = switch (engine) {
            case "fine-16" -> new Hybrid(s, true, SHARED, 16, true, LOGICAL, true, 31000);
            case "equal-grouped" -> new Hybrid(s, true, SHARED, 64, true, LOGICAL, true, 37998, true);
            case "split" -> new Hybrid(s, true, 4096, 64, true, 16384, true, 278528, false, false, true);
            case "direct" -> new Hybrid(s, true, 1024, 64, true, 16384, true, 292864,
                    false, false, true, Hybrid.Spill.DIRECT);
            case "indexed", "bypass" -> new Hybrid(s, true, 4096, 64, true, 16384, true, 278528,
                    false, false, true, engine.equals("bypass") ? Hybrid.Spill.DIRECT : Hybrid.Spill.INDEXED);
            case "renewal" -> new Hybrid(s, true, 73728, 64, true, 81920, true, 94208, false, false, true);
            case "staged" -> new Hybrid(s, true, SHARED, 64, true, 98304, true, 72000, false, false, true);
            case "blocks" -> new Hybrid(s, true, SHARED, 64, true, LOGICAL, true, 42912, false, true, false);
            case "grouped" -> new Hybrid(s, true, SHARED, 64, true, LOGICAL, true, 41400, true);
            case "fine" -> new Hybrid(s, true, SHARED, 64, true, LOGICAL, true, 38000);
            case "rotating-64" -> new Hybrid(s, true, SHARED, 64, true, LOGICAL, true);
            case "rotating" -> new Hybrid(s, true, SHARED, 16, true, LOGICAL, true);
            case "packed" -> new Hybrid(s, true, SHARED, 16, true, LOGICAL);
            case "wide" -> new Hybrid(s, true, SHARED, 16, true, LOGICAL * 2);
            case "compact" -> new Hybrid(s, true, 60288, 64, true, LOGICAL);
            case "matched" -> new Hybrid(s, true, 61440, 16, true, LOGICAL);
            case "shared" -> new Hybrid(s, true, SHARED, 64);
            case "shared-16" -> new Hybrid(s, true, SHARED, 16);
            case "shared-4" -> new Hybrid(s, true, SHARED, 4);
            case "shared-half" -> new Hybrid(s, true, SHARED / 2, 64);
            case "isolated" -> new Hybrid(s, false, 0, 64);
            case "bucket4j" -> new Buckets(s);
            case "exact" -> new PrimitiveExact(s, false, 0, new Lifecycle(), true);
            default -> throw new IllegalArgumentException(engine);
        };
        var actual = new Oracle(s, false);
        var ideal = new Oracle(s, false);
        var rng = new SplittableRandom(seed);
        int count = shape.startsWith("nominal-") ? 24_000 : shape.equals("frontier-heavy") ? 150_000 : COUNT;
        var r = new Request(KEYED + 1);
        if (emit) {
            System.out.println("engine,shape,seed,phase,offers,grants,oracle,protectedGrants,protectedOracle,"
                    + "legalDenials,unsafe,admittedConstraints,oracleConstraints,reachableBytes,p99ns,p999ns,"
                    + "maintenanceNs,releasedPages,freePages,liveDebts,idealLiveDebts,mappedSlots,liveSharedSlots,"
                    + "oracleHits,protectedHits,legalDeniedWhileFree,grantP99ns,grantP999ns,"
                    + "denyP99ns,denyP999ns");
        }
        for (int phase = 0; phase < (shape.equals("churn") ? 12 : 3); phase++) {
            // Repeat the first trace at the exact expiry frontier, or after a full drain.
            boolean revisit = shape.startsWith("frontier") || shape.equals("drained") || shape.equals("lag");
            boolean sustained = shape.equals("sustained") || shape.equals("churn");
            long offset = shape.equals("overlap") || sustained || revisit ? phase * 30L : phase * 82L;
            if (revisit && phase == 2) {
                rng = new SplittableRandom(seed);
                offset = shape.startsWith("frontier") ? 64 : shape.equals("lag") ? 72 : 106;
            }
            long start = SECOND + offset * SECOND;
            long hits = 0, protectedHits = 0, deniedWhileFree = 0;
            long m0 = System.nanoTime();
            int released = gate instanceof Hybrid h ? h.maintain(start) : 0;
            long maintenance = System.nanoTime() - m0;
            long grants = 0, oracle = 0, protectedGrants = 0, protectedOracle = 0, denied = 0, unsafe = 0;
            long[] nanos = footprint ? null : new long[count];
            long[] outcomes = footprint ? null : new long[count];
            for (int i = 0; i < count; i++) {
                Arrays.fill(r.keys, 0L);
                r.keys[0] = 1;
                r.time = start + i * SECOND / RATE;
                boolean protectedRoute = rng.nextInt(20) == 0;
                int route = protectedRoute ? 6 : shape.endsWith("balanced") ? 1 + rng.nextInt(5)
                        : rng.nextInt(20) == 0 ? 1 + rng.nextInt(5)
                        : 1 + (sustained || revisit && phase == 2 ? 0 : phase);
                // Same numeric identity appears in distinct policy namespaces;
                // a few repeated requests exercise actual debt rejection.
                long id = i > 0 && i % 20 == 0 ? i : i + 1L;
                r.keys[route] = key(sustained ? (long) phase * count + id : id);
                r.keys[7] = key(1 + id % 4096);
                r.keys[8] = key(1 + id % 512);
                boolean legal = actual.eligible(r);
                boolean idealGrant = ideal.eligible(r);
                if (idealGrant) {
                    ideal.commit(r);
                    oracle++;
                    if (protectedRoute) {
                        protectedOracle++;
                    }
                }
                long t0 = footprint ? 0 : System.nanoTime();
                boolean granted = gate.admit(r);
                if (!footprint) {
                    nanos[i] = System.nanoTime() - t0;
                    // Fill from either end so grant and denial tails can be
                    // compared separately without allocating per admission.
                    outcomes[granted ? (int) grants : count - 1 - (i - (int) grants)] = nanos[i];
                }
                if (granted) {
                    if (!legal) {
                        unsafe++;
                    } else {
                        actual.commit(r);
                    }
                    grants++;
                    if (idealGrant) {
                        hits++;
                        if (protectedRoute) {
                            protectedHits++;
                        }
                    }
                    if (protectedRoute) {
                        protectedGrants++;
                    }
                } else if (legal) {
                    denied++;
                    if (gate instanceof Hybrid h && h.free() > 0) {
                        deniedWhileFree++;
                    }
                }
            }
            long bytes = 0;
            long grant99 = 0, grant999 = 0, deny99 = 0, deny999 = 0;
            long p99 = 0;
            long p999 = 0;
            if (footprint) {
                var graph = new ArchetypeFootprint.Graph();
                graph.walk(gate);
                bytes = graph.bytes;
            } else {
                Arrays.sort(nanos);
                int split = (int) grants;
                Arrays.sort(outcomes, 0, split);
                Arrays.sort(outcomes, split, count);
                grant99 = percentile(outcomes, 0, split, .99);
                grant999 = percentile(outcomes, 0, split, .999);
                deny99 = percentile(outcomes, split, count, .99);
                deny999 = percentile(outcomes, split, count, .999);
                p99 = DynamicCardinality.quantile(nanos, .99);
                p999 = DynamicCardinality.quantile(nanos, .999);
            }
            int free = gate instanceof Hybrid h ? h.free() : -1;
            if (emit) {
                int mapped = gate instanceof Hybrid h ? h.arenaSlots - free * h.pageSize : 0;
                int live = gate instanceof Hybrid h ? h.limiter.liveSharedExactSlots() : 0;
                if (live > mapped) {
                    throw new AssertionError("live slots exceed mapped slots");
                }
                System.out.printf("%s,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d"
                                + ",%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",
                        engine, shape, seed, phase, count, grants, oracle, protectedGrants, protectedOracle,
                        denied, unsafe, grants * 4, oracle * 4, bytes, p99, p999, maintenance, released, free,
                        DynamicCardinality.indebted(actual, r.time), DynamicCardinality.indebted(ideal, r.time),
                        mapped, live, hits, protectedHits, deniedWhileFree, grant99, grant999, deny99, deny999);
            }
            if (unsafe != 0) {
                throw new AssertionError("unsafe grant " + engine + " " + unsafe);
            }
        }
    }

    private static long percentile(long[] sorted, int from, int to, double q) {
        return from == to ? 0 : sorted[from + (int) Math.ceil(q * (to - from)) - 1];
    }

    public static void main(String[] args) throws Exception {
        boolean graph = args[3].equals("graph");
        if (!graph) {
            run(args[0], args[1], -1, false, false);
        }
        run(args[0], args[1], Long.parseLong(args[2]), graph, true);
    }
}
