package io.ratebraid.api;

import java.time.Duration;
import java.util.Objects;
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
        long seen = finish.get();
        for (;;) {
            // Sample AFTER reading the schedule. A conflicting grant invalidates
            // this sample. Modular subtraction handles signed nanoTime wrap.
            long now = clock.getAsLong();
            long debt = seen - now;
            if (debt > tolerance) {
                // No writer can advance this schedule before it becomes eligible.
                // A denial linearizes at the clock sample and publishes nothing.
                return debt - tolerance;
            }
            long next = now + Math.max(0L, debt) + interval;
            long witness = finish.compareAndExchange(seen, next);
            if (witness == seen) {
                return 0;
            }
            seen = witness;
        }
    }
}
