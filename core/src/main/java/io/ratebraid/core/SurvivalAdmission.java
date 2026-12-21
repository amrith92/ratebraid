package io.ratebraid.core;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.LongPredicate;
import java.util.random.RandomGenerator;

/**
 * Experimental single-owner guard for a single static burst-one key ledger.
 * All traffic consuming this share must pass through this instance. Supply
 * canonical principal keys and an independently trusted server authority.
 * Every grant pays for service, a storage slot and the same keyed check.
 * Call only from the constructing thread, with a common monotonic clock.
 */
public final class SurvivalAdmission {
    public static final byte INVALID_CREDENTIAL = 3;
    public static final byte DUPLICATE = 4;
    public static final byte DEBT_LIMIT = 5;
    public static final byte RESERVED = 6;

    public interface Authority {
        /** Resolve from server authentication state. Never use a client class claim. */
        boolean verified(long principal, long now);

        /** Check an independent scarcity signal before issuing a local credential. */
        boolean eligibleNewcomer(long principal, long now);
    }

    /** One disjoint service and storage share. Burst replenishes once per period. */
    public record Lane(int burst, long periodNanos, DebtPlan plan) {
        public Lane {
            if (burst <= 0 || periodNanos <= 0 || burst > Long.MAX_VALUE / periodNanos) {
                throw new IllegalArgumentException("invalid lane");
            }
            Objects.requireNonNull(plan);
        }
    }

    /** Total slots include initial debts, both lane limits and the unused margin. */
    public record Policy(int slots, int margin, Lane ordinary, Lane newcomers, int verifiedReservePercent, int width,
                         int ticketSlots, long ticketTtlNanos, long auditTtlNanos) {
        public Policy {
            if (slots <= 0 || margin < 0 || width <= 0 || width > 65536
                    || verifiedReservePercent < 0 || verifiedReservePercent > 100
                    || ticketSlots <= 0 || Integer.bitCount(ticketSlots) != 1
                    || ticketTtlNanos <= 0 || auditTtlNanos <= 0
                    || (long) ordinary.plan.capacity() + newcomers.plan.capacity() + margin > slots) {
                throw new IllegalArgumentException("invalid shares, width, or lifetimes");
            }
        }
    }

    /** Independent adjudication of offered, including refused, ordinary traffic.
     * Each update replaces the previous snapshot. Never infer labels from admission. */
    public record Audit(long sampledAt, int verifiedGood, int verifiedTotal, int openGood, int openTotal) {
        public Audit {
            if (verifiedGood < 0 || verifiedTotal < verifiedGood || openGood < 0 || openTotal < openGood) {
                throw new IllegalArgumentException("invalid audit counts");
            }
        }

        // One-sided Hoeffding bounds with 0.005 error per class per snapshot.
        boolean separates() {
            if (verifiedTotal == 0 || openTotal == 0) {
                return false;
            }
            double lower = verifiedGood / (double) verifiedTotal - Math.sqrt(Math.log(200) / (2.0 * verifiedTotal));
            double upper = openGood / (double) openTotal + Math.sqrt(Math.log(200) / (2.0 * openTotal));
            return lower > upper;
        }
    }

    /** An in-process, principal-bound capability. Never serialize or use as a wire token. */
    public static final class Ticket {
        private final long principal, created;
        private boolean spent;

        private Ticket(long principal, long created) {
            this.principal = principal;
            this.created = created;
        }
    }

    public record State(long time, boolean prioritizingVerified, DebtPlan.Snapshot ordinary,
                        DebtPlan.Snapshot newcomers, long issued, long redeemed) {
    }

    private final OutcomeAudit auditWindow;
    private final int adaptiveMaximum;
    private int openFloorPercent, verifiedBurst;
    private long verifiedCredit;
    private final Thread owner = Thread.currentThread();
    private final Policy policy;
    private final Authority authority;
    private final ReadyAdmission.KeyGate ledger;
    // A private marker holds an occupied slot after same-call issuance.
    // It is never exposed as a credential. External tickets retain identity.
    private static final Ticket LOCAL = new Ticket(0, 0);
    private final Ticket[] tickets;
    private FreshBatch fresh;

    // Allocated once, only for owners using synchronous admission.
    private static final class FreshBatch {
        final long[] created, keys;
        final boolean[] issued;

        FreshBatch(Policy policy) {
            created = new long[policy.ticketSlots];
            keys = new long[policy.width];
            issued = new boolean[policy.width];
        }
    }

    private final long salt;
    private final int[] unique;
    private final boolean[] trusted, ranked, floorHeld;
    private final byte[] scratch;
    private final Group ordinary, newcomers;
    private long time, issued, redeemed, sampled;
    private boolean active, prioritizing, audited;
    private long[] input;
    private Ticket[] proofs;

    private final class Group {
        final long[] indexes = new long[policy.width];
        final DebtPlan.Account budget;
        final ReadyAdmission service;
        final boolean credential;
        int size, verifiedLeft;

        Group(Lane lane, boolean credential, RandomGenerator random) {
            this.credential = credential;
            budget = lane.plan.new Account(lane.burst);
            service = new ReadyAdmission(this::check, 0, lane.burst, lane.periodNanos, 0, policy.width, random);
        }

        private long check(long index, long now) {
            int i = (int) index;
            boolean capped = !credential && ranked[i] && tracksVerified();
            if (capped && (verifiedLeft == 0 || verifiedCredit < policy.ordinary.periodNanos)) {
                floorHeld[i] = true;
                return 1;
            }
            long delay = ledger.checkNanos(input[i], now);
            if (delay == 0) {
                if (capped) {
                    verifiedLeft--;
                    verifiedCredit -= policy.ordinary.periodNanos;
                }
                budget.commit(!credential && !ranked[i]);
                if (credential) {
                    if (proofs != null) {
                        proofs[i].spent = true;
                    }
                    redeemed++;
                }
            }
            return delay;
        }

        long blockedNanos() {
            return Math.max(budget.blockedNanos(), service.blockedNanos(time));
        }

        int execute(byte[] result) {
            if (size == 0) {
                return 0;
            }
            int allowance = budget.available();
            boolean rank = !credential && prioritizing;
            int open = rank ? budget.shared(policy.verifiedReservePercent) : Integer.MAX_VALUE;
            if (!credential && tracksVerified()) {
                verifiedLeft = budget.verifiedRoom(openFloorPercent);
            }
            int grants;
            try {
                grants = service.admit(indexes, rank ? trusted : null, scratch, size, time, allowance, open, rank);
            } finally {
                boolean limited = budget.available() == 0;
                boolean held = rank && budget.shared(policy.verifiedReservePercent) == 0;
                for (int j = 0; j < size; j++) {
                    byte code = scratch[j];
                    if (code == ReadyAdmission.SERVICE_LIMIT && limited) {
                        code = DEBT_LIMIT;
                    } else if (code == ReadyAdmission.SERVICE_LIMIT && held && !trusted[j]) {
                        code = RESERVED;
                    }
                    int i = (int) indexes[j];
                    result[i] = floorHeld[i] ? RESERVED : code;
                }
            }
            return grants;
        }
    }

    public SurvivalAdmission(Policy policy, Authority authority, ReadyAdmission.KeyGate ledger, long origin) {
        this(policy, authority, ledger, origin, new SecureRandom());
    }

    /** Use a deterministic generator only for reproducible tests. Origin anchors the opening cohorts. */
    public SurvivalAdmission(Policy policy, Authority authority, ReadyAdmission.KeyGate ledger,
                             long origin, RandomGenerator random) {
        this(policy, authority, ledger, origin, random, 0, null);
    }

    /**
     * A floor withholds inventory and service from verified traffic. It protects
     * opportunities for the open class, never the legitimacy of a winner.
     * An attached audit disables manual reports. Use SecureRandom for live draws.
     */
    public SurvivalAdmission(Policy policy, Authority authority, ReadyAdmission.KeyGate ledger,
                             long origin, RandomGenerator random, int openFloorPercent, OutcomeAudit auditWindow) {
        this(policy, authority, ledger, origin, random, openFloorPercent, auditWindow, false);
    }

    /** Apply a floor only when post-ticket open quality demonstrably exceeds verified quality. */
    public static SurvivalAdmission adaptive(Policy policy, Authority authority, ReadyAdmission.KeyGate ledger,
            long origin, RandomGenerator random, int maximum, OutcomeAudit audit) {
        return new SurvivalAdmission(policy, authority, ledger, origin, random, maximum,
                Objects.requireNonNull(audit), true);
    }

    private SurvivalAdmission(Policy policy, Authority authority, ReadyAdmission.KeyGate ledger, long origin,
            RandomGenerator random, int openFloorPercent, OutcomeAudit auditWindow, boolean adaptive) {
        this.policy = Objects.requireNonNull(policy);
        if (openFloorPercent < 0 || openFloorPercent > 100 - policy.verifiedReservePercent) {
            throw new IllegalArgumentException("incompatible open and verified shares");
        }
        adaptiveMaximum = adaptive ? openFloorPercent : 0;
        this.openFloorPercent = adaptive ? 0 : openFloorPercent;
        verifiedBurst = (int) ((long) policy.ordinary.burst * (100 - openFloorPercent) / 100);
        if (verifiedBurst == 0 && (openFloorPercent != 100 || adaptive)) {
            throw new IllegalArgumentException("ordinary burst is too small for both classes");
        }
        if (adaptive) {
            verifiedBurst = policy.ordinary.burst;
        }
        verifiedCredit = verifiedBurst * policy.ordinary.periodNanos;
        this.auditWindow = auditWindow;
        this.authority = Objects.requireNonNull(authority);
        this.ledger = Objects.requireNonNull(ledger);
        time = origin;
        salt = Objects.requireNonNull(random).nextLong();
        tickets = new Ticket[policy.ticketSlots];
        unique = new int[Integer.highestOneBit(4 * policy.width - 1)];
        trusted = new boolean[policy.width];
        ranked = new boolean[policy.width];
        floorHeld = new boolean[policy.width];
        scratch = new byte[policy.width];
        ordinary = new Group(policy.ordinary, false, random);
        newcomers = new Group(policy.newcomers, true, random);
        if (auditWindow != null) {
            auditWindow.bind(origin);
        }
    }

    void checkWidth(int width) {
        exclusive();
        if (width < 1 || width > policy.width) {
            throw new IllegalArgumentException("invalid owner batch width");
        }
    }

    private void exclusive() {
        if (Thread.currentThread() != owner || active) {
            throw new IllegalStateException("requires exclusive owner");
        }
    }

    private void advance(long now) {
        long dt = now - time;
        if (dt < 0) {
            throw new IllegalArgumentException("non-monotonic clock");
        }
        if (dt > 0) {
            if (tracksVerified()) {
                long period = policy.ordinary.periodNanos;
                verifiedCredit += Math.min(verifiedBurst * period - verifiedCredit,
                        verifiedBurst * Math.min(dt, period));
            }
            ordinary.budget.advance(dt);
            newcomers.budget.advance(dt);
            time = now;
        }
        if (audited && (time - sampled < 0 || time - sampled >= policy.auditTtlNanos)) {
            prioritizing = false;
            if (adaptiveMaximum > 0) {
                resize(0);
            }
        }
    }

    private boolean tracksVerified() {
        return openFloorPercent > 0 || adaptiveMaximum > 0;
    }

    private void resize(int floor) {
        openFloorPercent = floor;
        verifiedBurst = (int) ((long) policy.ordinary.burst * (100 - floor) / 100);
        verifiedCredit = Math.min(verifiedCredit, verifiedBurst * policy.ordinary.periodNanos);
    }

    public int openFloorPercent(long now) {
        exclusive();
        advance(now);
        return openFloorPercent;
    }

    /**
     * No request can commit in [now, now + result) through this guard.
     * A zero result says nothing about eligibility. This advances only time.
     * Valid for this static owner and ledger, never across resets or transfers.
     */
    public long blockedNanos(long now) {
        exclusive();
        advance(now);
        long first = ordinary.blockedNanos();
        return first == 0 ? 0 : Math.min(first, newcomers.blockedNanos());
    }

    public State state(long now) {
        exclusive();
        advance(now);
        return new State(time, prioritizing, ordinary.budget.snapshot(), newcomers.budget.snapshot(),
                issued, redeemed);
    }

    /** Stale, future and out-of-order reports are rejected. The last current report remains authoritative. */
    public void update(Audit audit, long now) {
        exclusive();
        if (auditWindow != null) {
            throw new IllegalStateException("use closeAudit for a sampled policy");
        }
        Objects.requireNonNull(audit);
        if (now - audit.sampledAt < 0 || now - audit.sampledAt >= policy.auditTtlNanos
                || (audited && audit.sampledAt - sampled <= 0)) {
            throw new IllegalArgumentException("invalid audit timestamp");
        }
        advance(now);
        sampled = audit.sampledAt;
        audited = true;
        prioritizing = audit.separates();
    }

    /** Seal one non-overlapping sample. Age from the start, never from label arrival. */
    public OutcomeAudit.Report closeAudit(long now) {
        exclusive();
        if (auditWindow == null) {
            throw new IllegalStateException("no audit configured");
        }
        advance(now);
        OutcomeAudit.Report report = auditWindow.finish(now);
        Audit audit = report.decision();
        sampled = audit.sampledAt;
        audited = true;
        boolean fresh = now - sampled < policy.auditTtlNanos;
        prioritizing = fresh && audit.separates();
        if (adaptiveMaximum > 0) {
            resize(fresh ? report.floor(adaptiveMaximum) : 0);
        }
        return report;
    }

    private int slot(long principal) {
        return (int) PrimitiveHotCache.mix(principal ^ salt) & (tickets.length - 1);
    }

    private boolean current(Ticket ticket) {
        return ticket != null && time - ticket.created >= 0 && time - ticket.created < policy.ticketTtlNanos;
    }

    private boolean occupied(int i) {
        Ticket ticket = tickets[i];
        if (ticket == LOCAL) {
            long age = time - fresh.created[i];
            return age >= 0 && age < policy.ticketTtlNanos;
        }
        return current(ticket);
    }

    private boolean canIssue(int index, long principal) {
        return !occupied(index) && authority.eligibleNewcomer(principal, time);
    }

    /**
     * Returns null on failed eligibility, duplicate issuance, or a collision.
     * Even spent tickets hold their slot until expiry. At most ticketSlots issues
     * in any half-open TTL interval. The newcomer lane separately caps grants.
     */
    public Ticket issue(long principal, long now) {
        exclusive();
        advance(now);
        active = true;
        try {
            int i = slot(principal);
            if (!canIssue(i, principal)) {
                return null;
            }
            Ticket ticket = new Ticket(principal, time);
            tickets[i] = ticket;
            issued++;
            return ticket;
        } finally {
            active = false;
        }
    }

    // Exact per-ready-set deduplication. Probe work is bounded by the set width.
    private boolean first(int index, long key) {
        int j = (int) PrimitiveHotCache.mix(key + salt) & (unique.length - 1);
        while (unique[j] != 0) {
            if (input[unique[j] - 1] == key) {
                return false;
            }
            j = (j + 1) & (unique.length - 1);
        }
        unique[j] = index + 1;
        return true;
    }

    /**
     * Each principal gets one entry per ready set. The first valid presentation
     * wins duplicate conflicts. Null tickets select the ordinary lane. Presenting
     * a bad ticket fails closed. Use ReadyAdmission codes plus the codes above.
     * Inputs must remain untouched until return. A throwing dependency can leave
     * a committed prefix. The key gate must never throw after committing.
     */
    public int admit(long[] principals, Ticket[] credentials, byte[] result, int count, long now) {
        return admitInternal(principals, credentials, null, null, result, count, now);
    }

    /**
     * Issue and immediately present credentials for one synchronous ready set.
     * True on entry requests an eligibility check. On normal return the flag
     * records issuance, including tickets refused at admission. A failed issue
     * takes the ordinary path, exactly as a null result from issue would.
     * No credential can escape or be retried. Every issued slot remains occupied
     * for its full TTL, even on a failed admission. Arguments must remain
     * unchanged during the call. Exceptions can leave a committed prefix.
     */
    public int admitFresh(long[] principals, boolean[] requested, byte[] result, int count, long now) {
        return admitInternal(principals, null, Objects.requireNonNull(requested), null, result, count, now);
    }

    // Preserve candidate/eligibility callback order in the mailbox adapter.
    int admitCandidates(long[] principals, LongPredicate candidate, byte[] result, int count, long now) {
        return admitInternal(principals, null, null, Objects.requireNonNull(candidate), result, count, now);
    }

    private void issueBatch(long[] principals, boolean[] requested, LongPredicate candidate, int count) {
        // Capture keys before callbacks. Ledger debits and deduplication must
        // use exactly the principal that was checked, even after a callback.
        System.arraycopy(principals, 0, fresh.keys, 0, count);
        for (int i = 0; i < count; i++) {
            long key = fresh.keys[i];
            fresh.issued[i] = false;
            if (candidate != null ? candidate.test(key) : requested[i]) {
                int index = slot(key);
                if (canIssue(index, key)) {
                    fresh.created[index] = time;
                    tickets[index] = LOCAL;
                    fresh.issued[i] = true;
                    issued++;
                }
            }
        }
    }

    private int admitInternal(long[] principals, Ticket[] credentials, boolean[] requested,
                              LongPredicate candidate, byte[] result, int count, long now) {
        exclusive();
        Objects.checkFromIndexSize(0, count, policy.width);
        Objects.checkFromIndexSize(0, count, principals.length);
        Objects.checkFromIndexSize(0, count, result.length);
        if (credentials != null) {
            Objects.checkFromIndexSize(0, count, credentials.length);
        }
        if (requested != null) {
            Objects.checkFromIndexSize(0, count, requested.length);
        }
        boolean synchronous = requested != null || candidate != null;
        if (synchronous && fresh == null) {
            fresh = new FreshBatch(policy);
        }
        advance(now);
        active = true;
        input = synchronous ? fresh.keys : principals;
        proofs = credentials;
        try {
            Arrays.fill(result, 0, count, ReadyAdmission.SERVICE_LIMIT);
            if (synchronous) {
                // Reserve before deduplication to match issue-then-admit semantics.
                issueBatch(principals, requested, candidate, count);
            }
            if (count > 1) {
                Arrays.fill(unique, 0);
            }
            ordinary.size = newcomers.size = 0;
            for (int i = 0; i < count; i++) {
                floorHeld[i] = false;
                long key = input[i];
                Ticket ticket = proofs == null ? null : proofs[i];
                if (synchronous && principals[i] != key) {
                    result[i] = INVALID_CREDENTIAL;
                } else if (ticket != null && (!current(ticket) || ticket.spent || ticket.principal != key
                        || tickets[slot(key)] != ticket)) {
                    result[i] = INVALID_CREDENTIAL;
                } else if (count > 1 && !first(i, key)) {
                    result[i] = DUPLICATE;
                } else if (ticket != null || (synchronous && fresh.issued[i])) {
                    newcomers.indexes[newcomers.size++] = i;
                    if (auditWindow != null) {
                        auditWindow.observe(OutcomeAudit.Lane.TICKET, key, time);
                    }
                } else {
                    boolean verified = (prioritizing || openFloorPercent > 0 || auditWindow != null)
                            && authority.verified(key, time);
                    if (auditWindow != null) {
                        auditWindow.observe(verified ? OutcomeAudit.Lane.VERIFIED : OutcomeAudit.Lane.OPEN, key, time);
                    }
                    ranked[i] = verified && (prioritizing || tracksVerified());
                    trusted[ordinary.size] = ranked[i];
                    ordinary.indexes[ordinary.size++] = i;
                }
            }
            int granted = newcomers.execute(result) + ordinary.execute(result);
            if (requested != null) {
                System.arraycopy(fresh.issued, 0, requested, 0, count);
            }
            return granted;
        } finally {
            active = false;
            input = null;
            proofs = null;
        }
    }
}
