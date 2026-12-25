package io.ratebraid.core.adaptive;

/**
 * Experimental service budget for two equal, single-writer owners on a common full-refill grid.
 * Both must use identical parameters, a unique generation per budget and authenticated peer messages.
 * The caller fences old writers, opens only after a full refill, and closes after the last offer
 * for that tick. A new generation requires a fresh budget or a coordinated full-refill boundary.
 * This class neither synchronizes clocks nor persists state across restarts.
 *
 * <p>Serialize hasPermit, the independent atomic leaf checks, and commit without interleaving.
 * A failed leaf check requires no service debit. Only transmit the loan returned by closeBurst.
 * An expired or lost loan can reduce utilization, but can never reduce the next local entitlement.
 */
public final class RefillEntitlement {
    /** One immutable offer per owner and tick. A zero amount reports exhaustion. */
    public record Loan(long generation, int from, long tick, int permits) {
    }

    private final long generation;
    private final int owner;
    private final int base;
    private final int floor;
    private final long period;
    private long tick;
    private int spent;
    private int borrowed;
    private boolean open;

    /**
     * Clock origin is zero. The first burst opens at exactly one period.
     * Period and tick use the same caller-selected logical time unit.
     */
    public RefillEntitlement(long generation, int owner, int base, int floor, long period) {
        if (generation <= 0 || owner < 0 || owner > 1 || period <= 0 || base <= 0
                || base > Integer.MAX_VALUE / 2 || floor < 0 || floor > base) {
            throw new IllegalArgumentException("Invalid generation, owner, entitlement, floor or period");
        }
        this.generation = generation;
        this.owner = owner;
        this.base = base;
        this.floor = floor;
        this.period = period;
    }

    /** Reclaim the next refill locally. No old loan participates in this burst. */
    public void openBurst(long next) {
        if (open || next <= tick || next - tick != period) {
            throw new IllegalStateException("Expected the next full refill after close");
        }
        tick = next;
        spent = 0;
        borrowed = 0;
        open = true;
    }

    /** Accept at most one positive grant, only after exhausting the local entitlement. */
    public boolean accept(Loan loan) {
        if (!open || spent != base || borrowed != 0 || loan.generation() != generation
                || loan.from() != 1 - owner || loan.tick() != tick
                || loan.permits() <= 0 || loan.permits() > base - floor) {
            return false;
        }
        borrowed = loan.permits();
        return true;
    }

    public boolean hasPermit() {
        return open && spent < base + borrowed;
    }

    /** Debit one permit after the other checks succeed on the same owner thread. */
    public void commit() {
        if (!hasPermit()) {
            throw new IllegalStateException("No available service permit");
        }
        spent++;
    }

    /** Seal local spending before making unused home rights transferable. Never lend borrowed rights. */
    public Loan closeBurst() {
        if (!open) {
            throw new IllegalStateException("Burst already closed");
        }
        open = false;
        return new Loan(generation, owner, tick, Math.max(0, base - Math.max(floor, spent)));
    }
}
