package io.ratebraid.core.adaptive;

/**
 * Experimental two-owner service bucket. Each owner keeps an independent entitlement and
 * can spend its peer's discarded refill. One serialized writer per owner. Use authenticated
 * offers, identical plans and a unique fenced generation per service. Both writers must use
 * the same monotone time base and identical settlement boundaries, including empty intervals.
 * No peer wait, persistence, generation handover or clock synchronization is provided here.
 *
 * <p>Credit is measured in ticks. Each owner earns one tick per elapsed tick and pays
 * ticksPerPermit per start. At each event call advanceTo before accepting offers or checking
 * availability. At a boundary call settle instead, before events at that boundary. Missing
 * a boundary must not cause either owner to reset the bucket.
 */
public final class ContinuousEntitlement {
    /** Refill clipped by the home bucket over (start, end]. Only send values returned by settle. */
    public record Offer(long generation, int from, long start, long end, long credit) {
    }

    private final long generation;
    private final int owner;
    private final long cost;
    private final long cap;
    private long now;
    private long home;
    private long extra;
    private long clipped;
    private long start;
    private long priorStart = -1;
    private long priorRoom;
    private long room;
    private boolean installed;

    /** Start full at a fresh, coordinated origin. Times must be nonnegative. */
    public ContinuousEntitlement(long generation, int owner, long origin, int burst, long ticksPerPermit) {
        if (owner < 0 || owner > 1 || generation <= 0 || origin < 0 || burst <= 0 || ticksPerPermit <= 0) {
            throw new IllegalArgumentException("Invalid owner, generation, origin or budget");
        }
        this.generation = generation;
        this.owner = owner;
        this.cost = ticksPerPermit;
        this.cap = Math.multiplyExact(burst, cost);
        now = origin;
        start = origin;
        home = cap;
    }

    /** Settle elapsed time exactly. Expiring extra credit is never re-exported. */
    public void advanceTo(long tick) {
        if (tick < now) {
            throw new IllegalArgumentException("Clock regression");
        }
        long elapsed = tick - now;
        long earned = Math.min(cap - home, elapsed);
        home += earned;
        clipped += Math.min(cap - clipped, elapsed - earned);
        extra = Math.min(extra, cap - home);
        room = Math.min(room, cap - home - extra);
        now = tick;
    }

    /**
     * Close one reporting interval without resetting balances. A zero-credit offer may be omitted.
     * At most one previous interval is eligible for receipt.
     */
    public Offer settle(long tick) {
        if (tick <= start) {
            throw new IllegalArgumentException("Empty or repeated interval");
        }
        advanceTo(tick);
        Offer offer = new Offer(generation, owner, start, tick, clipped);
        priorStart = start;
        priorRoom = room;
        installed = false;
        start = tick;
        room = cap - home - extra;
        clipped = 0;
        return offer;
    }

    /**
     * Return the credit installed in ticks. Limit the receipt by the least free space since
     * the offer began, including time in transit. Spending cannot reopen past room.
     */
    public long accept(Offer offer) {
        if (installed || priorStart < 0 || offer.from() != 1 - owner || offer.generation() != generation
                || offer.start() != priorStart || offer.end() != start
                || offer.credit() <= 0 || offer.credit() > cap) {
            return 0;
        }
        installed = true;
        long accepted = Math.min(offer.credit(), Math.min(priorRoom, room));
        extra += accepted;
        // The next receipt can overlap this one's delivery period. Charge that overlap now.
        room -= accepted;
        return accepted;
    }

    /** A fractional home balance is never used to subsidize a bonus admission. */
    public boolean hasPermit() {
        return home >= cost || extra >= cost;
    }

    /** Invoke after the independent leaf checks succeed, with no interleaving since hasPermit. */
    public void commit() {
        if (home >= cost) {
            home -= cost;
        } else if (extra >= cost) {
            extra -= cost;
        } else {
            throw new IllegalStateException("No available service permit");
        }
    }
}
