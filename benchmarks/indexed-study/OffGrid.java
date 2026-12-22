package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import java.util.List;

/** Negative control. Measure the actual (rounded-down rate) refill instant. */
public final class OffGrid {
    public static void main(String[] args) {
        var policy = new LimitPolicy("one-minute", 1.0 / 60, 1, 60);
        long rate = FixedPointQuota.grant(policy, 1, -1).rate();
        long period = FixedPointQuota.retryPermit(FixedPointQuota.ONE, 0, rate);
        System.out.println("seed,profile,rate,period,offers,initial,early,due,duplicates");
        for (int seed = 0; seed < 5; seed++) {
            for (String profile : List.of("renewal", "direct")) {
                var b = RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4, 2048)
                        .withStagedAdmission(2, 1200);
                var limiter = profile.equals("direct")
                        ? b.withShardCapacity(16384).withSegmentedExactMemory(1024, 2048, 64)
                            .withIndexedOverflow(292864, true).build()
                        : b.withShardCapacity(81920).withSegmentedExactMemory(73728, 2048, 64)
                            .withCompactOverflow(94208).build();
                var route = limiter.bind(policy);
                long[] keys = new long[150000];
                int initial = 0, early = 0, due = 0, duplicates = 0;
                for (int i = 0; i < keys.length; i++) {
                    long key = (seed * 1000000L + i + 1) * 0x9e3779b97f4a7c15L;
                    if (route.checkNanos(key, 1 + i * 100003L) == 0) {
                        keys[i] = key;
                        initial++;
                    }
                }
                for (int i = 0; i < keys.length; i++) {
                    if (keys[i] == 0) {
                        continue;
                    }
                    long t = 1 + i * 100003L + period;
                    if (route.checkNanos(keys[i], t - 1) == 0) {
                        early++;
                    }
                    if (route.checkNanos(keys[i], t) == 0) {
                        due++;
                        if (route.checkNanos(keys[i], t) == 0) {
                            duplicates++;
                        }
                    }
                }
                System.out.printf("%d,%s,%d,%d,%d,%d,%d,%d,%d%n", seed, profile, rate, period, keys.length,
                        initial, early, due, duplicates);
                if (early != 0 || duplicates != 0) {
                    throw new AssertionError();
                }
            }
        }
    }
}
