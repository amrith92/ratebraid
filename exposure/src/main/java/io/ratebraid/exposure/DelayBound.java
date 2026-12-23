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
public record DelayBound(int delayWindows, Map<String, Long> maximum,
                         int outstanding, Map<String, Long> maxActual) {
    /** Original scalar policy. */
    public DelayBound(int delayWindows, Map<String, Long> maximum) {
        this(delayWindows, maximum, 0, Map.of());
    }

    /** Supply a maximum settled cost per work unit in every budget to enable burst protection. */
    public boolean burstProtection() {
        return !maxActual.isEmpty();
    }

    public DelayBound {
        maximum = Map.copyOf(maximum);
        maxActual = Map.copyOf(maxActual);
        if (outstanding < 0 || ((!maxActual.isEmpty() || outstanding != 0)
                && !maximum.keySet().equals(maxActual.keySet()))) {
            throw new IllegalArgumentException("incomplete concurrency envelope");
        }
        for (var entry : maxActual.entrySet()) {
            if (entry.getValue() <= 0 || entry.getValue() > maximum.get(entry.getKey())) {
                throw new IllegalArgumentException("invalid actual cost ceiling");
            }
        }
        if (delayWindows < 0 || maximum.isEmpty() || maximum.values().stream().anyMatch(w -> w <= 0)) {
            throw new IllegalArgumentException("invalid horizon or maximum weight");
        }
    }

    private long weight(String budget, Meter meter) {
        Long w = maximum.get(budget);
        if (w == null || w < meter.peak()) {
            throw new IllegalArgumentException("missing or exceeded reservation maximum");
        }
        // At most H earlier jobs may still consume their maximum instead of their settled ceiling.
        long extra = w - maxActual.getOrDefault(budget, w);
        return valueOf(extra).multiply(valueOf(outstanding)).add(valueOf(w))
                .min(valueOf(Long.MAX_VALUE)).longValueExact();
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
        BigInteger local = valueOf(here.demand()).multiply(horizon);
        BigInteger remote = valueOf(there.demand()).multiply(horizon);
        BigInteger early = valueOf(there.demand()).multiply(delay);
        if (burstProtection()) {
            // Split uncommitted surplus equally. Limit speculation to one observed window,
            // discounted for both legs of a possible reversal.
            BigInteger spare = valueOf(here.free()).add(valueOf(there.free())).subtract(local).subtract(remote)
                    .subtract(valueOf(w - 1).shiftLeft(1)).max(ZERO);
            BigInteger allowance = valueOf(here.demand()).add(valueOf(there.demand()))
                    .divide(valueOf(1 + 2L * delayWindows)).min(spare.shiftRight(1));
            local = local.add(allowance);
            remote = remote.add(allowance);
            if (delayWindows > 0) {
                early = early.add(allowance);
            }
        }
        return choose(here.free(), there.free(), w, cap, local, remote, early);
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
