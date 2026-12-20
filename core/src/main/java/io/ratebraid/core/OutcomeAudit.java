package io.ratebraid.core;

import java.security.SecureRandom;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.random.RandomGenerator;

/**
 * Single-owner, bounded sampling of distinct eligible offers after ticket assignment
 * and before selection. Pass the opaque sample to a trusted adjudicator. Return
 * labels on this owner, including for denials. Never derive labels from admission.
 */
public final class OutcomeAudit {
    public enum Lane { VERIFIED, OPEN, TICKET }

    public static final class Sample {
        private final Object window;
        private final Lane lane;
        private final long principal, time;
        private boolean resolved;

        private Sample(Object window, Lane lane, long key, long time) {
            this.window = window;
            this.lane = lane;
            this.principal = key;
            this.time = time;
        }

        public Lane lane() {
            return lane;
        }

        public long principal() {
            return principal;
        }

        public long time() {
            return time;
        }
    }

    /** Identification interval over the sample, conditional on at least one bad offer.
     * No statistical uncertainty or extrapolation to dropped traffic is included.
     */
    public record Range(double lower, double upper) {
    }

    public record Report(SurvivalAdmission.Audit decision, int sampled, int missing,
                         int tickets, int ticketGood, int ticketMissing, boolean overflow,
                         int verifiedMissing, int openMissing) {
        // Opposite pessimistic completion to the verified-priority test.
        // Open quality must dominate even with all missing verified labels good.
        int floor(int maximum) {
            int v = decision.verifiedTotal(), o = decision.openTotal();
            if (overflow || v == 0 || o == 0) {
                return 0;
            }
            double upper = (decision.verifiedGood() + verifiedMissing) / (double) v
                    + Math.sqrt(Math.log(200) / (2.0 * v));
            double lower = (decision.openGood() - openMissing) / (double) o
                    - Math.sqrt(Math.log(200) / (2.0 * o));
            return (int) Math.floor(maximum * Math.max(0, lower - upper));
        }

        private Range bounds(int bad, int uncertain, int other, int otherUncertain) {
            if (overflow || bad + uncertain + other + otherUncertain == 0) {
                return new Range(0, 1);
            }
            double low = bad + other + otherUncertain == 0 ? 1 : bad / (double) (bad + other + otherUncertain);
            double high = bad + uncertain + other == 0 ? 0 : (bad + uncertain) / (double) (bad + uncertain + other);
            return new Range(low, high);
        }

        /** Fraction of bad sampled offers classified as verified after ticket assignment. */
        public Range verifiedLeakage() {
            int v = decision.verifiedTotal() - decision.verifiedGood() - verifiedMissing;
            int o = decision.openTotal() - decision.openGood();
            int t = tickets - ticketGood - ticketMissing;
            return bounds(v, verifiedMissing, o + t, openMissing + ticketMissing);
        }

        /** Fraction of bad nonverified sampled offers that presented a valid ticket. */
        public Range ticketLeakage() {
            int o = decision.openTotal() - decision.openGood();
            return bounds(tickets - ticketGood - ticketMissing, ticketMissing, o, openMissing);
        }
    }

    private final Thread owner = Thread.currentThread();
    private final int limit, oneIn;
    private final RandomGenerator random;
    private final Consumer<Sample> sink;
    private final int[] total = new int[3], known = new int[3], good = new int[3];
    private Object window = new Object();
    private long start, skip;
    private int count, resolved;
    private boolean overflow, bound;

    public OutcomeAudit(int oneIn, int limit, Consumer<Sample> sink) {
        this(oneIn, limit, sink, new SecureRandom());
    }

    /** Deterministic randomness is for replay only. */
    public OutcomeAudit(int oneIn, int limit, Consumer<Sample> sink, RandomGenerator random) {
        if (oneIn < 1 || limit < 1) {
            throw new IllegalArgumentException("positive sampling interval and capacity required");
        }
        this.oneIn = oneIn;
        this.limit = limit;
        this.sink = Objects.requireNonNull(sink);
        this.random = Objects.requireNonNull(random);
        draw();
    }

    private void draw() {
        // Geometric gap between independent draws. Avoid a secure RNG call per offer.
        skip = oneIn == 1 ? 0 : (long) (Math.log1p(-random.nextDouble()) / Math.log1p(-1.0 / oneIn));
    }

    private void checkOwner() {
        if (owner != Thread.currentThread()) {
            throw new IllegalStateException("wrong audit owner");
        }
    }

    void bind(long origin) {
        checkOwner();
        if (bound) {
            throw new IllegalStateException("audit already assigned");
        }
        bound = true;
        start = origin;
    }

    void observe(Lane lane, long principal, long now) {
        if (skip > 0) {
            skip--;
            return;
        }
        draw();
        if (count == limit) {
            overflow = true;
            return;
        }
        total[lane.ordinal()]++;
        count++;
        sink.accept(new Sample(window, lane, principal, now));
    }

    /** False for late, duplicate or foreign samples. */
    public boolean resolve(Sample sample, boolean legitimate) {
        checkOwner();
        if (sample.window != window || sample.resolved) {
            return false;
        }
        sample.resolved = true;
        resolved++;
        int lane = sample.lane.ordinal();
        known[lane]++;
        if (legitimate) {
            good[lane]++;
        }
        return true;
    }

    Report finish(long now) {
        checkOwner();
        if (now - start <= 0) {
            throw new IllegalArgumentException("empty or reversed interval");
        }
        // Treat unresolved verified samples as bad and unresolved open as good.
        int v = Lane.VERIFIED.ordinal(), o = Lane.OPEN.ordinal(), t = Lane.TICKET.ordinal();
        var decision = overflow ? new SurvivalAdmission.Audit(start, 0, 0, 0, 0)
                : new SurvivalAdmission.Audit(start, good[v], total[v], good[o] + (total[o] - known[o]), total[o]);
        var report = new Report(decision, count, count - resolved, total[t], good[t], total[t] - known[t], overflow,
                total[v] - known[v], total[o] - known[o]);
        window = new Object();
        count = resolved = 0;
        overflow = false;
        start = now;
        for (int i = 0; i < total.length; i++) {
            total[i] = known[i] = good[i] = 0;
        }
        return report;
    }
}
