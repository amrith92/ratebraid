package io.ratebraid.benchmarks;

import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;

import java.util.List;

/** Replay the same key one nanosecond early, exactly at refill and again immediately. */
public final class Boundary {
    private static final long PERIOD = 64_000_000_000L;

    public static void main(String[] args) throws Exception {
        int repetitions = Integer.parseInt(args[0]);
        System.out.println("seed,layout,offers,initial,early,due,duplicates,bytes");
        for (int seed = 0; seed < repetitions; seed++) {
            for (int count : new int[]{120000,150000}) {
                var layouts = args.length > 1 && args[1].equals("indexed") ? List.of("renewal","direct")
                        : List.of("grouped","blocks","compact","renewal");
                for (String layout : layouts) {
                    var builder = RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4,2048)
                            .withSegmentedExactMemory(layout.equals("renewal") ? 73728 : 81920,2048,64);
                    var limiter = switch (layout) {
                        case "direct" -> builder.withShardCapacity(16384).withSegmentedExactMemory(1024,2048,64)
                                .withIndexedOverflow(292864,true).withStagedAdmission(2,1200).build();
                        case "renewal" -> builder.withShardCapacity(81920).withCompactOverflow(94208)
                                .withStagedAdmission(2,1200).build();
                        case "compact" -> builder.withShardCapacity(98304).withCompactOverflow(72000)
                                .withStagedAdmission(2,1200).build();
                        case "blocks" -> builder.withShardCapacity(65536).withBlockOverflow(42912).build();
                        default -> builder.withShardCapacity(65536).withGroupedOverflow(41400).build();
                    };
                    var route = limiter.bind(new LimitPolicy("route",1.0/64,1,60));
                    int initial = 0, early = 0, due = 0, duplicates = 0;
                    long[] keys = new long[count];
                    long start = Long.MAX_VALUE - PERIOD / 2;
                    for (int i=0; i<count; i++) {
                        long key = (seed * 1000000L + i + 1) * 0x9e3779b97f4a7c15L;
                        if (route.checkNanos(key,start + i*100003L) == 0) {
                            initial++;
                            keys[i] = key;
                        }
                    }
                    for (int i=0; i<count; i++) {
                        if (keys[i] == 0) {
                            continue;
                        }
                        long time = start + i*100003L + PERIOD;
                        if (route.checkNanos(keys[i],time-1) == 0) {
                            early++;
                        }
                        if (route.checkNanos(keys[i],time) == 0) {
                            due++;
                            if (route.checkNanos(keys[i],time) == 0) {
                                duplicates++;
                            }
                        }
                    }
                    var graph = new ArchetypeFootprint.Graph();
                    graph.walk(limiter);
                    System.out.printf("%d,%s,%d,%d,%d,%d,%d,%d%n",seed,layout,count,initial,early,due,duplicates,graph.bytes);
                    if (early != 0 || duplicates != 0 || initial == 0) {
                        throw new AssertionError("invalid admission");
                    }
                }
            }
        }
    }
}
