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

    /** False means full. Never retry an accepted offer without a decision. */
    public boolean offer(long id, long key, long now) {
        if (Thread.currentThread() != producer) {
            throw new IllegalStateException("wrong producer");
        }
        long tail = cursors[TAIL];
        if (tail - cursors[CACHED_HEAD] == keys.length) {
            cursors[CACHED_HEAD] = (long) WORD.getAcquire(cursors, HEAD);
            if (tail - cursors[CACHED_HEAD] == keys.length) {
                return false;
            }
        }
        int i = (int) tail & mask;
        ids[i] = id;
        keys[i] = key;
        times[i] = now;
        WORD.setRelease(cursors, TAIL, tail + 1);
        return true;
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
