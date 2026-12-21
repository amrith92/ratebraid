package io.ratebraid.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * A single-use certificate for an exact pinned budget under an immutable grant.
 * The publishing denial has already advanced the ledger to origin. Offset tracks
 * denied time for callers that supply stale timestamps. Never recycle a certificate.
 */
final class PinnedDenial {
    private static final long CLOSED = -1L;
    private final AtomicLong offset = new AtomicLong();
    private final long origin;
    private final long delay;
    final FixedPointQuota.Grant grant;

    PinnedDenial(long origin, long delay, FixedPointQuota.Grant grant) {
        this.origin = origin;
        this.delay = delay;
        this.grant = grant;
    }

    /** Positive is an exact denial. Zero always means fall back to the locked ledger. */
    long retry(long now) {
        for (;;) {
            long seen = offset.get();
            if (seen == CLOSED) {
                return 0;
            }
            // Subtract from the latest observation, not an absolute nanoTime deadline.
            long step = now - (origin + seen);
            long remaining = delay - seen;
            if (step >= remaining) {
                return 0;
            }
            // Linearize at the read for a stale clock, or at the successful CAS.
            if (step <= 0) {
                return remaining;
            }
            if (offset.compareAndSet(seen, seen + step)) {
                return remaining - step;
            }
        }
    }

    long timeOf(long retry) {
        return origin + (delay - retry);
    }

    long observedTime() {
        return origin + offset.get();
    }

    /** The locked writer captures all earlier updates and defeats every outstanding CAS. */
    long closeAndDrain() {
        return origin + offset.getAndSet(CLOSED);
    }
}
