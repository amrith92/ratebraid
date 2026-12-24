package io.ratebraid.exposure;

import io.ratebraid.exposure.DemandBalancer.Sample;
import io.ratebraid.exposure.ExposureLedger.Charge;
import io.ratebraid.exposure.WeightedEscrow.Transfer;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static java.math.BigInteger.ZERO;
import static java.math.BigInteger.valueOf;

/** Exact one-decision minimax regret in guaranteed FIFO grants. No admission-path dependencies. */
public record RegretBalancer(JointCover cover) {
    public record Limits(long early, long late) {
        public Limits {
            if (early < 0 || late < 0) {
                throw new IllegalArgumentException("negative demand");
            }
        }

        long reachable(long initial) {
            return add(Math.min(initial, early), late);
        }
    }

    public static final Limits UNRESTRICTED = new Limits(Long.MAX_VALUE, Long.MAX_VALUE);

    /** The transfer is only a proposal. The certificate assumes unchanged samples and the supplied limits. */
    public record Decision(long worstRegret, long withoutTransfer, Optional<Transfer> transfer) {
    }

    private static long add(long a, long b) {
        return a + Math.min(Long.MAX_VALUE - a, b);
    }

    private long spare(Sample donor, String id) {
        return Math.max(0, donor.meters().get(id).free() - cover.hold().get(id));
    }

    // Invert required() per coordinate, including the live prefix and odd singleton.
    private long capacity(Sample owner, Sample donor) {
        long result = Long.MAX_VALUE;
        long live = cover.outstanding() + 1L;
        for (String id : cover.hold().keySet()) {
            BigInteger stock = valueOf(owner.meters().get(id).free());
            if (donor != null) {
                stock = stock.add(valueOf(spare(donor, id)));
            }
            BigInteger hold = valueOf(cover.hold().get(id));
            BigInteger left = stock.subtract(hold.multiply(valueOf(live)));
            if (left.signum() < 0) {
                result = Math.min(result, stock.divide(hold).longValueExact());
                continue;
            }
            BigInteger x = valueOf(cover.first().get(id));
            BigInteger y = valueOf(cover.second().get(id));
            BigInteger high = x.max(y);
            if (high.signum() == 0) {
                continue;
            }
            BigInteger settled;
            if (cover.paired()) {
                BigInteger[] qr = left.divideAndRemainder(x.add(y));
                settled = qr[0].shiftLeft(1).add(qr[1].compareTo(high) >= 0 ? BigInteger.ONE : ZERO);
            } else {
                settled = left.divide(high);
            }
            result = settled.add(valueOf(live)).min(valueOf(result)).longValueExact();
        }
        return result;
    }

    /** Both directions share one snapshot. Pass UNRESTRICTED for arbitrary arrivals. */
    public Decision decide(Sample a, Sample b, Limits first, Limits second) {
        validate(a, b);
        return solve(a, b, capacity(a, null), capacity(b, null), first, second);
    }

    private void validate(Sample a, Sample b) {
        DemandBalancer.validate(a, b);
        if (!a.meters().keySet().equals(cover.hold().keySet())) {
            throw new IllegalArgumentException("wrong budgets");
        }
    }

    /** Optional causal envelopes. Past counts are estimates, not contractual arrival caps. */
    public Optional<Decision> estimate(Sample a, Sample b) {
        validate(a, b);
        long x = cover.count(a.meters());
        long y = cover.count(b.meters());
        if ((x < y && cover.unstable(a, b, x, y)) || (y < x && cover.unstable(b, a, y, x))) {
            // A single spike or alternating direction is insufficient evidence for a directional forecast.
            return Optional.empty();
        }
        long left = capacity(a, null);
        long right = capacity(b, null);
        long earlyX = scale(x, cover.delayWindows());
        long earlyY = scale(y, cover.delayWindows());
        long u = add(earlyX, x);
        long v = add(earlyY, y);
        long extra = 0;
        if (left < u || right < v) {
            long total = add(left, right);
            long surplus = Math.max(0, total - add(u, v));
            long peak = Math.max(u, v);
            long reversal = Math.max(0, total - add(peak, peak));
            extra = Math.min(Math.max(x, y), Math.min(surplus / 2, reversal));
        }
        return Optional.of(solve(a, b, left, right, new Limits(earlyX, add(x, extra)),
                new Limits(earlyY, add(y, extra))));
    }

    private static long scale(long count, int delay) {
        return valueOf(count).multiply(valueOf(delay)).min(valueOf(Long.MAX_VALUE)).longValueExact();
    }

    private Decision solve(Sample a, Sample b, long left, long right, Limits first, Limits second) {
        long x = Math.min(first.reachable(left), capacity(a, b));
        long y = Math.min(second.reachable(right), capacity(b, a));
        long dx = Math.max(0, x - left);
        long dy = Math.max(0, y - right);
        if (dx == dy) {
            return new Decision(dx, dx, Optional.empty());
        }
        return dx < dy ? search(a, b, x, y, dx, dy) : search(b, a, y, x, dy, dx);
    }

    // A smaller radius than the larger deficit forces this direction. Search for the smallest
    // radius where the receiver's minimum vector leaves the sender's target intact.
    private Decision search(Sample a, Sample b, long x, long y, long low, long high) {
        long baseline = high;
        while (low < high) {
            long mid = low + (high - low) / 2;
            if (feasible(a, b, x, y, mid)) {
                high = mid;
            } else {
                low = mid + 1;
            }
        }
        if (low == baseline) {
            return new Decision(low, baseline, Optional.empty());
        }
        List<Charge> charges = new ArrayList<>();
        for (String id : cover.hold().keySet()) {
            long amount = missing(b, id, y - low).longValueExact();
            if (amount > 0) {
                charges.add(new Charge(id, a.meters().get(id).unit(), amount));
            }
        }
        String key = "demand." + a.round() + "." + b.shard();
        return new Decision(low, baseline, Optional.of(new Transfer(a.shard(), b.shard(), key, charges)));
    }

    private BigInteger missing(Sample b, String id, long target) {
        return cover.required(id, target).subtract(valueOf(b.meters().get(id).free())).max(ZERO);
    }

    private boolean feasible(Sample a, Sample b, long x, long y, long radius) {
        for (String id : cover.hold().keySet()) {
            BigInteger amount = missing(b, id, y - radius);
            if (amount.compareTo(valueOf(spare(a, id))) > 0
                    || amount.add(cover.required(id, Math.max(0, x - radius)))
                    .compareTo(valueOf(a.meters().get(id).free())) > 0) {
                return false;
            }
        }
        return true;
    }
}
