import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;

import java.util.List;

/** Independent single-route nanosecond probe. No timed samples. */
public final class OrderedEdge {
    private static final long INTERVAL = 64_000_000_000L;

    public static void main(String[] args) {
        System.out.println("engine,offered,initialGrants,earlyGrants,boundaryGrants,duplicateGrants");
        for (int offers : new int[]{80_000, 100_000, 105_000, 110_000, 120_000, 150_000}) {
            for (String engine : List.of("fine", "equal-grouped", "grouped")) {
                var builder = RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4, 2048)
                        .withShardCapacity(65536).withSegmentedExactMemory(81920, 2048, 64);
                var limiter = switch (engine) {
                    case "fine" -> builder.withFineGrainedOverflow(38000).build();
                    case "equal-grouped" -> builder.withGroupedOverflow(37998).build();
                    default -> builder.withGroupedOverflow(41400).build();
                };
                var policy = limiter.bind(new LimitPolicy("route", 1.0 / 64, 1, 60));
                var keys = new long[offers];
                int initial = 0, early = 0, due = 0, duplicate = 0;
                long start = Long.MAX_VALUE - INTERVAL / 2;
                for (int i = 0; i < offers; i++) {
                    long key = (i + 1L) * 0x9e3779b97f4a7c15L;
                    if (policy.checkNanos(key, start + 100_003L * i) == 0) {
                        keys[i] = key;
                        initial++;
                    }
                }
                for (int i = 0; i < offers; i++) {
                    if (keys[i] == 0) {
                        continue;
                    }
                    long end = start + 100_003L * i + INTERVAL;
                    if (policy.checkNanos(keys[i], end - 1) == 0) {
                        early++;
                    }
                    if (policy.checkNanos(keys[i], end) == 0) {
                        due++;
                        if (policy.checkNanos(keys[i], end) == 0) {
                            duplicate++;
                        }
                    }
                }
                System.out.printf("%s,%d,%d,%d,%d,%d%n", engine,
                        offers, initial, early, due, duplicate);
                if (early != 0 || duplicate != 0 || initial == 0) {
                    throw new AssertionError("unexpected admission or vacuous probe");
                }
            }
        }
    }
}
