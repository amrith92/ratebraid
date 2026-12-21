package io.ratebraid.benchmarks;

import java.util.Arrays;
import java.util.SplittableRandom;

import static io.ratebraid.benchmarks.ArchetypeReplay.*;

/**
 * Phased single-owner virtual-time replay. The trusted label is measurement-only.
 * In every phase, actual grants are audited against an independent exact credit
 * ledger; a second ledger independently decides all offers. No phase events are
 * delivered to the limiter. Separate runs measure reachable object graphs.
 */
public final class DynamicCardinality {
    static final long SECOND = 1_000_000_000L;
    record Phase(String name, int seconds, int rate) { }
    static final Phase[] PHASES = {
        new Phase("baseline", 5, 200),
        new Phase("ramp", 5, 2000),
        new Phase("pressure-1", 20, 20000),
        new Phase("drain-early", 30, 200),
        new Phase("drain-late", 40, 200),
        new Phase("pressure-2", 20, 20000),
        new Phase("recovery-early", 30, 200),
        new Phase("recovery-late", 40, 200),
        new Phase("returning", 5, 200)
    };
    static Scenario scenario(int recovery) {
         return scenario(recovery, 1); }
    static Scenario scenario(int recovery, int scale) {
        if (scale < 1 || scale > 10) {
            throw new IllegalArgumentException("scale 1..10");
        }
        return new Scenario("dynamic-cardinality", 20000 * scale, 1, new Limit[]{
            p("root", 10000 * scale, 1000 * scale),
            new Limit("identity", recovery * SECOND, 1, false),
            new Limit("resource", recovery * SECOND, 1, false)
        });
    }
    static long indebted(Oracle oracle, long now) {
        long result = 0;
        for (int i = 1; i < oracle.limits.length; i++) {
            long cap = oracle.limits[i].interval() * oracle.limits[i].burst();
            for (var token : oracle.state[0][i].values()) {
                if (token.at(now, cap) < cap) {
                    result++;
                }
            }
        }
        return result;
    }
    static long quantile(long[] sorted, double fraction) {
        return sorted[Math.min(sorted.length - 1, (int) Math.ceil(fraction * sorted.length) - 1)];
    }
    static void run(String mode, String engine, int width, int hot, long seed, int recovery, int scale,
        boolean emit) throws Exception {
        var s = scenario(recovery, scale);
        var lifecycle = new Lifecycle();
        Gate gate = switch (engine) {
            case "hybrid" -> new Ratebraid(s, width, hot, true);
            case "exact-grow" -> new PrimitiveExact(s, false, 0, lifecycle, false);
            case "exact-shrink" -> new PrimitiveExact(s, false, 0, lifecycle, true);
            case "exact-fixed" -> new PrimitiveExact(s, false, width, lifecycle, false);
            case "exact-fifo" -> new DeadlineExact(s, 0, lifecycle);
            case "exact-fifo-fixed" -> new DeadlineExact(s, width, lifecycle);
            default -> gate(engine, s, width, hot);
        };
        boolean graph = mode.equals("footprint");
        boolean instrumented = engine.startsWith("exact-");
        var actual = new Oracle(s, false);
        var ideal = new Oracle(s, false);
        var random = new SplittableRandom(seed);
        var req = new Request(3);
        req.keys[0] = 1;
        long phaseStart = SECOND, ordinal = 0, prior = 0, firstPressure = 0;
        if (emit) {
            System.out.println("mode,engine,width,hot,seed,recoverySec,scale,phase,offers,grants,idealGrants," +
                "goodOffered,goodGrants,idealGood,lateGoodGrants,idealLateGood,legalDenials," +
                "unsafe,actualDebt,idealDebt,entries,arrayBytes,phasePeakArrayBytes,probes," +
                "expired,rebuilds,copySlots,moved,reachableBytes,p50ns,p99ns,p999ns,maxNs," +
                "meanCallNs");
        }
        for (var phase : PHASES) {
            int rate = phase.rate * scale;
            int count = phase.seconds * rate;
            long[] nanos = graph ? null : new long[count];
            long allowed = 0, expected = 0, goodOffered = 0, good = 0, idealGood = 0, late = 0, idealLate = 0,
                denies = 0, unsafe = 0, sum = 0;
            long startProbes = lifecycle.probes, startExpired = lifecycle.expired,
                startRebuilds = lifecycle.rebuilds, startCopies = lifecycle.copySlots, startMoved = lifecycle.moved;
            lifecycle.peakBytes = lifecycle.bytes;
            if (phase.name.equals("pressure-1")) {
                firstPressure = ordinal + 1;
            }
            for (int j = 0; j < count; j++) {
                req.time = phaseStart + j * SECOND / rate;
                req.good = random.nextInt(10) == 0;
                long id;
                // Revisit identities before recovery, and revisit the first pressure cohort
                // after more than one full long recovery horizon.
                if (phase.name.equals("returning")) {
                    id = firstPressure + 1 + j * 2;
                } else if (j > 0 && random.nextInt(20) == 0) {
                    id = prior;
                } else {
                    id = ++ordinal;
                }
                prior = id;
                req.keys[1] = key(id);
                // Every eighth identity shares a resource with its neighbor.
                // Distinct keyed scopes prevent collapsing the two constraints into a tuple.
                long resource = id % 8 == 0 ? id - 1 : id;
                req.keys[2] = key(resource + 10_000_000L);
                boolean permitted = actual.eligible(req);
                boolean reference = ideal.eligible(req);
                if (reference) {
                     ideal.commit(req); expected++; if (req.good) {
                     idealGood++; if (j >= count / 2) {
                    idealLate++;
                }
        }
        }
                if (req.good) {
                    goodOffered++;
                }
                long before = graph ? 0 : System.nanoTime();
                boolean grant = gate.admit(req);
                if (!graph) {
                     long elapsed = System.nanoTime() - before; nanos[j] = elapsed; sum += elapsed;
                     }
                if (grant) {
                    if (!permitted) {
                        unsafe++;
                    } else {
                        actual.commit(req);
                    }
                    allowed++;
                    if (req.good) {
                         good++; if (j >= count / 2) {
                        late++;
                    }
        }
                } else if (permitted) {
                    denies++;
                }
            }
            long now = req.time;
            long entries = gate.entries(); // cache maintenance outside timed call path, reported
            long reachable = -1;
            if (graph) {
                var footprint = new ArchetypeFootprint.Graph();
                footprint.walk(gate);
                reachable = footprint.bytes;
            }
            if (nanos != null) {
                Arrays.sort(nanos);
            }
            if (instrumented && gate.arrayBytes() != lifecycle.bytes) {
                throw new AssertionError("array accounting");
            }
            Object[] row = {mode, engine, width, hot, seed, recovery, scale, phase.name, count, allowed, expected,
                goodOffered, good, idealGood, late, idealLate, denies, unsafe,
                    indebted(actual, now), indebted(ideal, now), entries, gate.arrayBytes(),
                        instrumented ? lifecycle.peakBytes : -1,
                    lifecycle.probes - startProbes, lifecycle.expired - startExpired,
                        lifecycle.rebuilds - startRebuilds, lifecycle.copySlots - startCopies,
                        lifecycle.moved - startMoved, reachable,
                    graph ? -1 : quantile(nanos, .5), graph ? -1 : quantile(nanos, .99),
                        graph ? -1 : quantile(nanos, .999), graph ? -1 : nanos[count - 1],
                        graph ? -1 : (double) sum / count};
            if (emit) {
                System.out.println(String.join(",", Arrays.stream(row).map(Object::toString).toList()));
            }
            if (unsafe != 0) {
                throw new AssertionError("unsafe grants in " + phase.name);
            }
            phaseStart += phase.seconds * SECOND;
        }
    }
    public static void main(String[] args) throws Exception {
        int width = Integer.parseInt(args[2]), hot = Integer.parseInt(args[3]), recovery = Integer.parseInt(args[5]);
        long seed = Long.parseLong(args[4]);
        int scale = args.length > 6 ? Integer.parseInt(args[6]) : 1;
        if (args.length > 7 && args[7].equals("warm")) {
            run("timing", args[1], width, hot, seed + 99991, recovery, 1, false);
            System.gc(); // outside measured replay
        }
        run(args[0], args[1], width, hot, seed, recovery, scale, true);
    }
}
