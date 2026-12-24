package io.ratebraid.exposure;

import io.ratebraid.exposure.DemandBalancer.Meter;
import io.ratebraid.exposure.DemandBalancer.Sample;
import io.ratebraid.exposure.ExposureLedger.Charge;
import io.ratebraid.exposure.WeightedEscrow.Transfer;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static java.math.BigInteger.ZERO;
import static java.math.BigInteger.valueOf;

/**
 * Background placement for a common reservation vector and two feasible settlement vectors.
 * Paired mode requires one of each per consecutive pair (either order) in a fresh FIFO burst.
 * Without this contract use unrestricted mode. Never authorizes spending.
 */
public record JointCover(int delayWindows, int outstanding, Map<String, Long> hold,
                         Map<String, Long> first, Map<String, Long> second, boolean paired) {
    public JointCover {
        hold = Map.copyOf(hold);
        first = Map.copyOf(first);
        second = Map.copyOf(second);
        if (delayWindows < 0 || outstanding < 0 || hold.isEmpty()
                || !hold.keySet().equals(first.keySet()) || !hold.keySet().equals(second.keySet())) {
            throw new IllegalArgumentException("incompatible joint profile");
        }
        for (var id : hold.keySet()) {
            long m = hold.get(id);
            long x = first.get(id);
            long y = second.get(id);
            if (m <= 0 || x < 0 || x > m || y < 0 || y > m) {
                throw new IllegalArgumentException("invalid cost vector");
            }
        }
    }

    /** Least balance sufficient on this coordinate for all permitted prefixes of length jobs. */
    public BigInteger required(String id, long jobs) {
        if (jobs < 0 || !hold.containsKey(id)) {
            throw new IllegalArgumentException("invalid budget or count");
        }
        long live = Math.min(jobs, outstanding + 1L);
        long settled = jobs - live;
        BigInteger locked = valueOf(hold.get(id)).multiply(valueOf(live));
        BigInteger x = valueOf(first.get(id));
        BigInteger y = valueOf(second.get(id));
        BigInteger high = x.max(y);
        if (!paired) {
            return locked.add(high.multiply(valueOf(settled)));
        }
        return locked.add(x.add(y).multiply(valueOf(settled / 2))).add(settled % 2 == 0 ? ZERO : high);
    }

    private long count(Map<String, Meter> meters) {
        if (meters.isEmpty()) {
            return 0;
        }
        long n = meters.values().iterator().next().requests();
        for (var entry : meters.entrySet()) {
            Meter meter = entry.getValue();
            if (meter.requests() != n || meter.peak() > hold.get(entry.getKey())) {
                throw new IllegalArgumentException("expected a common reservation profile");
            }
        }
        return n;
    }

    private boolean unstable(Sample a, Sample b, long x, long y) {
        if (a.previous().isEmpty() || b.previous().isEmpty()) {
            return false;
        }
        long u = count(a.previous());
        long v = count(b.previous());
        BigInteger last = valueOf(u).add(valueOf(v));
        // A completed spike cannot be recovered. Wait for another observation before chasing it.
        return (last.signum() > 0 && valueOf(x).add(valueOf(y)).compareTo(last.shiftLeft(1)) > 0)
                || (u > v && count(a.older()) < count(b.older()));
    }

    Optional<Transfer> propose(Sample a, Sample b) {
        DemandBalancer.validate(a, b);
        if (!hold.keySet().equals(a.meters().keySet())) {
            throw new IllegalArgumentException("wrong budgets");
        }
        long x = count(a.meters());
        long y = count(b.meters());
        if (x >= y || unstable(a, b, x, y)) {
            return Optional.empty();
        }
        long horizon = 1L + delayWindows;
        long local = Math.multiplyExact(horizon, x);
        long remote = Math.multiplyExact(horizon, y);
        boolean shortage = false;
        boolean scarce = false;
        for (String id : hold.keySet()) {
            BigInteger left = valueOf(a.meters().get(id).free());
            BigInteger right = valueOf(b.meters().get(id).free());
            if (left.compareTo(required(id, local)) < 0) {
                return Optional.empty();
            }
            BigInteger goal = required(id, remote);
            shortage |= right.compareTo(goal) < 0;
            scarce |= left.add(right).compareTo(goal.add(required(id, local))) < 0;
        }
        if (!shortage) {
            return Optional.empty();
        }
        List<Charge> charges = new ArrayList<>();
        for (String id : hold.keySet()) {
            Meter donor = a.meters().get(id);
            BigInteger left = valueOf(donor.free());
            BigInteger right = valueOf(b.meters().get(id).free());
            BigInteger pool = left.add(right);
            BigInteger goal = required(id, remote);
            BigInteger send;
            if (scarce) {
                // The horizon cannot fit. Share remaining stock in proportion to observed counts.
                send = pool.multiply(valueOf(y)).divide(valueOf(x).add(valueOf(y))).subtract(right);
            } else {
                // Batch at most one extra window. Keep the same burst cover locally when possible.
                BigInteger extra = pool.subtract(goal).subtract(required(id, local)).shiftRight(1);
                BigInteger batch = required(id, Math.addExact(remote, y)).min(goal.add(extra));
                send = batch.subtract(right).min(left.subtract(goal).max(goal.subtract(right)));
            }
            send = send.min(left.subtract(valueOf(hold.get(id))));
            if (send.signum() > 0) {
                charges.add(new Charge(id, donor.unit(), send.longValueExact()));
            }
        }
        String key = "demand." + a.round() + "." + b.shard();
        return charges.isEmpty() ? Optional.empty()
                : Optional.of(new Transfer(a.shard(), b.shard(), key, charges));
    }
}
