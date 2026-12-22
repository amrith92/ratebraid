package io.ratebraid.benchmarks;

import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
import java.util.List;

/** Revisit every offered identity every period, including previously denied requests. */
public final class Renew {
    public static void main(String[] args) {
        System.out.println("seed,layout,offers,period,previous,renewed,grants,early,duplicate");
        for (int seed = 0; seed < Integer.parseInt(args[0]); seed++) {
            var layouts = args.length > 1 && args[1].equals("indexed") ? List.of("renewal","direct") : List.of("compact","renewal");
            for (String layout : layouts) {
                run(seed, layout, 120000);
                run(seed, layout, 150000);
            }
        }
    }

    private static void run(int seed, String layout, int n) {
        boolean renewal = layout.equals("renewal");
        var limiter = layout.equals("direct")
                ? RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4,2048)
                .withShardCapacity(16384).withSegmentedExactMemory(1024,2048,64)
                .withIndexedOverflow(292864,true).withStagedAdmission(2,1200).build()
                : RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4,2048)
                .withShardCapacity(renewal ? 81920 : 98304)
                .withSegmentedExactMemory(renewal ? 73728 : 81920,2048,64)
                .withCompactOverflow(renewal ? 94208 : 72000).withStagedAdmission(2,1200).build();
        var route = limiter.bind(new LimitPolicy("route",.015625,1,60));
        boolean[] last = new boolean[n];
        for (int round = 0; round <= 10; round++) {
            int previous = 0, renewed = 0, grants = 0, early = 0, duplicate = 0;
            for (int i = 0; i < n; i++) {
                long key = (seed*1000000L+i+1L)*0x9e3779b97f4a7c15L;
                long now = 1L + round*64_000_000_000L + 100003L*i;
                if (last[i]) {
                    previous++;
                    if (route.checkNanos(key,now-1) == 0) {
                        early++;
                    }
                }
                boolean ok = route.checkNanos(key,now) == 0;
                if (ok) {
                    grants++;
                    if (last[i]) {
                        renewed++;
                    }
                    if (route.checkNanos(key,now) == 0) {
                        duplicate++;
                    }
                }
                last[i] = ok;
            }
            System.out.printf("%d,%s,%d,%d,%d,%d,%d,%d,%d%n",seed,layout,n,round,previous,renewed,grants,early,duplicate);
            if (early != 0 || duplicate != 0 || grants == 0) {
                throw new AssertionError();
            }
        }
    }
}
