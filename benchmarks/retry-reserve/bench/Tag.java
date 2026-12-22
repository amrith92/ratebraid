import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;

import java.util.List;

/** Reachability starts at this object, including the limiter and transaction workspace. */
final class Tag implements Gate {
    final RatebraidLimiter l;
    final RatebraidLimiter.Budget root;
    final RatebraidLimiter.Budget key;
    final RatebraidLimiter.AdmissionBatch batch;

    Tag(int slots, int width, int burst) {
        var b = RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4, width)
                .withShardCapacity(16384).withSegmentedExactMemory(1024, 1024, 64);
        int side = Integer.getInteger("side", 0);
        l = (side == 0 ? b.withCompactingTagIndex(slots, true) : b.withRetryAwareTagIndex(slots, side)).withStagedAdmission(2, 1200).build();
        batch = l.newBatch();
        key = l.bind(new LimitPolicy("account", 1.0 / 64, 1, 60));
        root = l.bindPinned(new LimitPolicy("root", 10000000, burst, 60), 1);
    }

    public boolean get(long k, long now) {
        batch.add(key, k);
        batch.add(root, 1);
        return batch.checkNanos(now) == 0;
    }

    static int width(int n) {
        return n <= 1000000 ? 512 : n <= 10000000 ? 8192 : 131072;
    }

    static int slots(int n) {
        return switch (n) {
            case 1_000_000 -> 1_156_720;
            case 10_000_000 -> 11_813_824;
            case 100_000_000 -> 114_237_664;
            default -> throw new IllegalArgumentException();
        };
    }
}

interface Gate {
    boolean get(long key, long time);
}
