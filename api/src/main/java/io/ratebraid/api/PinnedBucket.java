package io.ratebraid.api;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * One independent, JVM-local, static budget. Share the instance across callers.
 * No keyed rules, lease, ownership fencing, metrics callbacks or batch participation.
 * Time is sampled inside each attempt. The burst horizon and the idle time between
 * calls must each fit a positive signed nanoTime difference (about 292 years).
 */
public final class PinnedBucket {
    private final long interval;
    private final long tolerance;
    private final LongSupplier clock;
    private final AtomicLong finish;

    PinnedBucket(int permits, Duration period, int burst, boolean emptyStart, LongSupplier clock) {
        this.clock = Objects.requireNonNull(clock);
        if (permits <= 0 || burst <= 0 || period.isZero() || period.isNegative()) {
            throw new IllegalArgumentException("positive permits, period and burst required");
        }
        long nanos;
        long horizon;
        try {
            nanos = period.toNanos();
            if (nanos % permits != 0) {
                throw new IllegalArgumentException("refill interval must be a whole number of nanoseconds");
            }
            interval = nanos / permits;
            horizon = Math.multiplyExact(interval, burst);
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("period and burst horizon must fit in signed nanoseconds", ex);
        }
        tolerance = horizon - interval;
        finish = new AtomicLong(clock.getAsLong() + (emptyStart ? horizon : 0L));
    }

    /**
     * Returns zero for a grant or the exact positive delay until the next opportunity
     * at the decision instant. A retry delay never reserves a future permit.
     * Lock-free under contention, with no per-thread progress guarantee.
     */
    public long checkNanos() {
        long observed = finish.get();
        for (;;) {
            long now = clock.getAsLong();
            long debt = observed - now;
            if (debt > tolerance) {
                // Only the observation from BEFORE this sample can authorize a denial.
                return debt - tolerance;
            }
            // A writer may have advanced the schedule while we sampled the clock.
            // Append to the latest eligible schedule instead of losing a stale CAS.
            // In logical time the grant belongs at max(now, lastGrantTime).
            long seen = finish.get();
            long current = seen - now;
            if (current > tolerance || current < debt) {
                // Refresh before rejecting or on signed distance overflow.
                observed = seen;
                continue;
            }
            long next = now + Math.max(0L, current) + interval;
            long witness = finish.compareAndExchange(seen, next);
            if (witness == seen) {
                return 0;
            }
            // Back off only after a real conflict. No credit is reserved while
            // waiting and the next attempt always samples time again.
            if (witness - now <= tolerance) {
                pauseAfterConflict();
            }
            observed = witness;
        }
    }

    // A spin hint takes very different times across CPUs. Limit retries by
    // both wall time and work. Only the admission clock can authorize a grant.
    private static void pauseAfterConflict() {
        long start = System.nanoTime();
        int delay = ThreadLocalRandom.current().nextInt(768, 2048);
        for (int n = 0; n < 128; n++) {
            for (int i = 0; i < 8; i++) {
                Thread.onSpinWait();
            }
            if (System.nanoTime() - start >= delay) {
                break;
            }
        }
    }
}
