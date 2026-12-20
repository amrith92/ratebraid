package io.ratebraid.core;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Objects;

/**
 * Bounded single-producer/single-consumer handoff. One per owner/ingress pair.
 * Offer after canonical routing. Only the owner can decide admission. Pass a
 * common monotonic timestamp, with differences smaller than 2^63 nanoseconds.
 */
public final class OwnerMailbox {
    private static final VarHandle WORD = MethodHandles.arrayElementVarHandle(long[].class);
    private static final int HEAD = 0, TAIL = 16, CACHED_HEAD = 32, CACHED_TAIL = 48;
    private final long[] cursors = new long[64];
    private final long[] ids, keys, times;
    private final int mask;
    private final Thread producer, owner;
    private final long maxAge;
    private final Limits limits;
    private final long[] feedback = new long[32];
    private SurvivalAdmission guard;
    private int allowance;
    private long estimate;

    public enum Offer { QUEUED, FULL, EXPIRED, NO_CREDIT, PRESSURE }

    /**
     * Forecasting is optional. Predictive refusals get at most this percentage
     * of all offers since startup, without accumulating more than one refusal.
     */
    public record Limits(boolean forecast, int predictivePercent) {
        public Limits {
            if (predictivePercent < 0 || predictivePercent > 100) {
                throw new IllegalArgumentException("invalid pressure budget");
            }
        }
    }

    /** Caller-owned scratch. Only entries below the returned size are valid. */
    public static final class Batch {
        public final long[] ids, keys, times;
        private final boolean[] stale;

        public Batch(int width) {
            if (width < 1) {
                throw new IllegalArgumentException("positive width required");
            }
            ids = new long[width];
            keys = new long[width];
            times = new long[width];
            stale = new boolean[width];
        }

        /** These entries must be refused before issuing tickets or charging debt. */
        public boolean expired(int index) {
            return stale[index];
        }
    }

    public OwnerMailbox(Thread producer, Thread owner, int capacity, long maxAgeNanos) {
        this(producer, owner, capacity, maxAgeNanos, new Limits(false, 0));
    }

    public OwnerMailbox(Thread producer, Thread owner, int capacity, long maxAgeNanos, Limits limits) {
        this.limits = Objects.requireNonNull(limits);
        this.producer = Objects.requireNonNull(producer);
        this.owner = Objects.requireNonNull(owner);
        if (owner == producer || capacity <= 0 || Integer.bitCount(capacity) != 1 || maxAgeNanos <= 0) {
            throw new IllegalArgumentException("distinct threads, power-of-two capacity and positive age required");
        }
        mask = capacity - 1;
        ids = new long[capacity];
        keys = new long[capacity];
        times = new long[capacity];
        maxAge = maxAgeNanos;
    }

    /** Associate one authoritative guard on the owner before publishing forecasts. */
    public void bind(SurvivalAdmission admission) {
        if (owner != Thread.currentThread() || (guard != null && guard != admission)) {
            throw new IllegalStateException("wrong owner or guard");
        }
        Objects.requireNonNull(admission).checkWidth(1);
        guard = admission;
    }

    boolean controlled() {
        return limits.forecast || limits.predictivePercent != 0;
    }

    /**
     * Owner publishes after committing the batch at decisionTime. Use the same
     * clock domain as offer. The measured work interval excludes idle time.
     */
    public void completed(long decisionTime, long workNanos, int count) {
        if (Thread.currentThread() != owner || guard == null) {
            throw new IllegalStateException("requires bound owner");
        }
        if (count < 1 || workNanos < 0) {
            throw new IllegalArgumentException("invalid observation");
        }
        if (limits.forecast) {
            long delay = Math.min(1_000_000_000L, guard.blockedNanos(decisionTime));
            if (delay > 0) {
                long end = decisionTime + delay;
                if (end != feedback[0]) {
                    WORD.setRelease(feedback, 0, end);
                }
            }
        }
        if (limits.predictivePercent > 0) {
            long sample = workNanos == 0 ? 1 : 1 + (workNanos - 1) / count;
            sample = Math.min(sample, maxAge);
            // Rise immediately. Decay by at least one nanosecond per batch.
            estimate = sample >= estimate ? sample : estimate - 1 - (estimate - sample - 1) / 8;
            if (estimate != feedback[16]) {
                WORD.setRelease(feedback, 16, estimate);
            }
        }
    }

    /** False means refused. Use submit to distinguish reasons on a controlled mailbox. */
    public boolean offer(long id, long key, long now) {
        return submit(id, key, now, now) == Offer.QUEUED;
    }

    /**
     * Absolute expiry is arrival + maxAge, exclusive. Supply trusted times.
     * Negative forecasts can only refuse. Stale or missing feedback cannot admit.
     */
    public Offer submit(long id, long key, long arrival, long now) {
        if (Thread.currentThread() != producer) {
            throw new IllegalStateException("wrong producer");
        }
        long age = now - arrival;
        if (age < 0) {
            throw new IllegalArgumentException("future arrival");
        }
        if (age >= maxAge) {
            return Offer.EXPIRED;
        }
        if (limits.forecast) {
            long until = (long) WORD.getAcquire(feedback, 0);
            if (until != 0 && until - now >= maxAge - age) {
                return Offer.NO_CREDIT;
            }
        }
        int limit = keys.length;
        if (limits.predictivePercent > 0) {
            allowance = Math.min(100, allowance + limits.predictivePercent);
            if (allowance == 100) {
                long cost = (long) WORD.getAcquire(feedback, 16);
                if (cost > 0) {
                    limit = (int) Math.min(limit, Math.max(1, (maxAge - age) / cost));
                }
            }
        }
        long tail = cursors[TAIL];
        if (tail - cursors[CACHED_HEAD] >= limit) {
            cursors[CACHED_HEAD] = (long) WORD.getAcquire(cursors, HEAD);
            if (tail - cursors[CACHED_HEAD] == keys.length) {
                return Offer.FULL;
            }
            if (tail - cursors[CACHED_HEAD] >= limit) {
                allowance = 0;
                return Offer.PRESSURE;
            }
        }
        int i = (int) tail & mask;
        ids[i] = id;
        keys[i] = key;
        times[i] = arrival;
        WORD.setRelease(cursors, TAIL, tail + 1);
        return Offer.QUEUED;
    }

    /**
     * Owner-only eager expiry before admission. Copy IDs out in order for
     * explicit refusals. The producer never advances the consumer cursor.
     * Supply scratch at least as large as capacity to purge the observed prefix.
     */
    public int purgeExpired(long[] rejectedIds, long now) {
        if (!ready()) {
            return 0;
        }
        long head = cursors[HEAD];
        long tail = (long) WORD.getAcquire(cursors, TAIL);
        int bound = (int) Math.min(tail - head, rejectedIds.length);
        int n = 0;
        while (n < bound) {
            int i = (int) (head + n) & mask;
            if (now - times[i] < maxAge) {
                break;
            }
            rejectedIds[n++] = ids[i];
        }
        cursors[CACHED_TAIL] = tail;
        if (n > 0) {
            WORD.setRelease(cursors, HEAD, head + n);
        }
        return n;
    }

    /** Acquire once per available run. Observe time after this check for drain. */
    public boolean ready() {
        if (Thread.currentThread() != owner) {
            throw new IllegalStateException("wrong owner");
        }
        if (cursors[HEAD] == cursors[CACHED_TAIL]) {
            cursors[CACHED_TAIL] = (long) WORD.getAcquire(cursors, TAIL);
        }
        return cursors[HEAD] != cursors[CACHED_TAIL];
    }

    /**
     * Transfer responsibility to the owner immediately, including expired work.
     * Copy a bounded prefix, release slots before selection and never wait to fill.
     * A concurrent arrival after the clock read is considered age zero.
     */
    public int drain(Batch batch, long now) {
        if (!ready()) {
            return 0;
        }
        long head = cursors[HEAD];
        int count = (int) Math.min(batch.keys.length, cursors[CACHED_TAIL] - head);
        for (int j = 0; j < count; j++) {
            int i = (int) (head + j) & mask;
            batch.keys[j] = keys[i];
            batch.ids[j] = ids[i];
            batch.times[j] = times[i];
            batch.stale[j] = now - times[i] >= maxAge;
        }
        WORD.setRelease(cursors, HEAD, head + count);
        return count;
    }
}
