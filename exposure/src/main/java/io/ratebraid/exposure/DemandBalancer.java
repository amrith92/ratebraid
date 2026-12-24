package io.ratebraid.exposure;

import io.ratebraid.exposure.ExposureLedger.Charge;
import io.ratebraid.exposure.ExposureLedger.Fence;
import io.ratebraid.exposure.WeightedEscrow.Transfer;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/** Pairwise background controller. Demand influences placement only, never issuance. */
public final class DemandBalancer {
    private DemandBalancer() {
    }

    public record Meter(String unit, long free, long demand, long peak, long requests) {
        public Meter(String unit, long free, long demand, long peak) {
            this(unit, free, demand, peak, 0);
        }

        public Meter {
            if (free < 0 || demand < 0 || peak < 0 || requests < 0) {
                throw new IllegalArgumentException("negative meter");
            }
        }

        Meter plus(long cost, long maximum) {
            long total = demand + Math.min(cost, Long.MAX_VALUE - demand);
            return new Meter(unit, free, total, Math.max(peak, maximum), Math.incrementExact(requests));
        }
    }

    public record Sample(String deployment, int shard, Fence fence, long round, long cursor,
                         Map<String, Meter> meters, Map<String, Meter> previous, Map<String, Meter> older) {
        public Sample(String deployment, int shard, Fence fence, long round, long cursor,
                      Map<String, Meter> meters, Map<String, Meter> previous) {
            this(deployment, shard, fence, round, cursor, meters, previous, Map.of());
        }

        public Sample {
            meters = Map.copyOf(meters);
            previous = Map.copyOf(previous);
            older = Map.copyOf(older);
        }
    }

    /** Append-only charge rows record the first decision, including declines. Retries add no rows. */
    static Sample read(Connection c, EscrowPlan plan, int shard, Fence fence, long round, Sample prior)
            throws SQLException {
        if (prior != null && (!prior.fence().equals(fence) || prior.round() >= round)) {
            throw new IllegalArgumentException("invalid prior sample");
        }
        long cursor = prior == null ? 0 : prior.cursor();
        if (round < 1 || cursor < 0) {
            throw new IllegalArgumentException("invalid sampling interval");
        }
        Map<String, Meter> meters = new TreeMap<>();
        try (var s = c.createStatement();
             var r = s.executeQuery("SELECT budget_id,unit,authorized-held-spent FROM rb_budget")) {
            while (r.next()) {
                meters.put(r.getString(1), new Meter(r.getString(2), r.getLong(3), 0, 0));
            }
        }
        String sql = "SELECT c.rowid,c.budget_id,c.amount,CASE WHEN r.outcome='RELEASED' THEN 0 "
                + "ELSE COALESCE(c.actual,c.amount) END FROM rb_charge c JOIN rb_request r "
                + "ON r.book_id=c.book_id AND r.request_id=c.request_id WHERE c.rowid>? ORDER BY c.rowid";
        try (var s = c.prepareStatement(sql)) {
            s.setLong(1, cursor);
            try (var rows = s.executeQuery()) {
                while (rows.next()) {
                    cursor = rows.getLong(1);
                    String budget = rows.getString(2);
                    meters.put(budget, meters.get(budget).plus(rows.getLong(4), rows.getLong(3)));
                }
            }
        }
        return new Sample(plan.book(0), shard, fence, round, cursor, meters,
                prior == null ? Map.of() : prior.meters(), prior == null ? Map.of() : prior.previous());
    }

    /**
     * Move free rights toward equal time to exhaustion once the peer falls below two
     * observed windows plus a reservation. Cap at four windows to limit overreaction.
     * Retain one peak on each active side where possible.
     */
    static long donation(Meter donor, Meter peer) {
        if (peer.demand() == 0 || donor.free() <= donor.peak()) {
            return 0;
        }
        BigInteger remote = BigInteger.valueOf(peer.demand());
        BigInteger headroom = BigInteger.valueOf(peer.peak());
        BigInteger available = BigInteger.valueOf(peer.free());
        if (available.compareTo(remote.shiftLeft(1).add(headroom)) >= 0) {
            return 0;
        }
        BigInteger spare = BigInteger.valueOf(donor.free() - donor.peak());
        BigInteger pool = spare.add(available).subtract(headroom).max(BigInteger.ZERO);
        BigInteger target = pool.multiply(remote).divide(remote.add(BigInteger.valueOf(donor.demand())))
                .min(remote.shiftLeft(2)).add(headroom);
        long amount = target.subtract(available).max(BigInteger.ZERO).min(spare).longValueExact();
        return amount < peer.peak() && peer.free() >= peer.peak() ? 0 : amount;
    }

    private static long difference(Map<String, Meter> a, Map<String, Meter> b, String budget) {
        Meter x = a.get(budget);
        Meter y = b.get(budget);
        return x == null || y == null ? 0 : x.demand() - y.demand();
    }

    private static boolean skipReversal(Sample donor, Sample peer, String budget, DelayBound policy) {
        long now = difference(donor.meters(), peer.meters(), budget);
        long last = difference(donor.previous(), peer.previous(), budget);
        if (Long.signum(now) * Long.signum(last) >= 0) {
            return false;
        }
        if (policy == null) {
            return true;
        }
        if (policy.burstProtection()) {
            // Suppress repeated flips, allowing an isolated shift to take effect immediately.
            long older = difference(donor.older(), peer.older(), budget);
            return Long.signum(now) == Long.signum(older);
        }
        return policy.delayWindows() == 0 && last == -now;
    }

    static void validate(Sample donor, Sample peer) {
        if (!donor.deployment().equals(peer.deployment()) || donor.round() != peer.round()
                || donor.shard() == peer.shard() || !donor.meters().keySet().equals(peer.meters().keySet())) {
            throw new IllegalArgumentException("incompatible samples");
        }
        for (var entry : donor.meters().entrySet()) {
            if (!entry.getValue().unit().equals(peer.meters().get(entry.getKey()).unit())) {
                throw new IllegalArgumentException("unit mismatch");
            }
        }
    }

    /** Pair samples from the same interval. A proposal conveys no spending authority. */
    public static Optional<Transfer> propose(Sample donor, Sample peer) {
        return propose(donor, peer, null);
    }

    static Optional<Transfer> propose(Sample donor, Sample peer, DelayBound policy) {
        validate(donor, peer);
        List<Charge> charges = new ArrayList<>();
        for (var entry : donor.meters().entrySet()) {
            String budget = entry.getKey();
            Meter local = entry.getValue();
            Meter remote = peer.meters().get(budget);
            if (skipReversal(donor, peer, budget, policy)) {
                continue;
            }
            long amount = policy == null ? donation(local, remote) : policy.donation(budget, local, remote);
            if (amount > 0) {
                charges.add(new Charge(budget, local.unit(), amount));
            }
        }
        String key = "demand." + donor.round() + "." + peer.shard();
        return charges.isEmpty() ? Optional.empty()
                : Optional.of(new Transfer(donor.shard(), peer.shard(), key, charges));
    }
}
