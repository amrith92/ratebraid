package io.ratebraid.exposure;

import io.ratebraid.exposure.DemandBalancer.Meter;

import java.math.BigInteger;
import java.util.Map;

import static java.math.BigInteger.ZERO;
import static java.math.BigInteger.valueOf;

/**
 * Background policy. The map supplies maximum reservation weights in each budget's native unit.
 * Past spend estimates demand, never authority. See formal/weighted/Delay.lean.
 */
public record DelayBound(int delayWindows, Map<String, Long> maximum) {
    public DelayBound {
        maximum = Map.copyOf(maximum);
        if (delayWindows < 0 || maximum.isEmpty() || maximum.values().stream().anyMatch(w -> w <= 0)) {
            throw new IllegalArgumentException("invalid horizon or maximum weight");
        }
    }

    private long weight(String budget, Meter meter) {
        Long w = maximum.get(budget);
        if (w == null || w < meter.peak()) {
            throw new IllegalArgumentException("missing or exceeded reservation maximum");
        }
        return w;
    }

    long floor(String budget, Meter here) {
        return valueOf(here.demand()).multiply(valueOf(delayWindows)).add(valueOf(weight(budget, here)))
                .min(valueOf(Long.MAX_VALUE)).longValueExact();
    }

    long donation(String budget, Meter here, Meter there) {
        long w = weight(budget, here);
        weight(budget, there);
        long cap = here.free() - floor(budget, here);
        if (cap <= 0 || there.demand() == 0) {
            return 0;
        }
        BigInteger delay = valueOf(delayWindows);
        BigInteger horizon = valueOf(1L + delayWindows);
        return choose(here.free(), there.free(), w, cap, valueOf(here.demand()).multiply(horizon),
                valueOf(there.demand()).multiply(horizon), valueOf(there.demand()).multiply(delay));
    }

    // Least shipment attaining the minimum worst shortfall. Signed intermediates can exceed 64 bits.
    // A sender retains at least w-1. A recipient may start below w-1, so compare against sending zero.
    static long choose(long a, long b, long w, long cap, BigInteger u, BigInteger v, BigInteger early) {
        BigInteger pool = valueOf(a).add(valueOf(b));
        BigInteger slack = valueOf(w - 1);
        BigInteger left = valueOf(a).subtract(slack);
        BigInteger right = valueOf(b).subtract(slack);
        BigInteger before = right.max(ZERO);
        BigInteger joint = pool.min(u.add(v)).subtract(left);
        BigInteger h = pool.min(u).subtract(left)
                .max(pool.min(u.add(early)).subtract(left).subtract(before));
        BigInteger k = pool.min(early).subtract(before).max(ZERO);
        BigInteger baseline = h.max(k).max(pool.min(v).subtract(before)).max(joint.subtract(before));
        BigInteger j = pool.min(v).subtract(right);
        BigInteger best = k.max(joint.subtract(right)).max(h).max(j.subtract(valueOf(cap)))
                .max(h.add(j).add(BigInteger.ONE).shiftRight(1));
        return best.compareTo(baseline) < 0 ? j.subtract(best).longValueExact() : 0;
    }
}
