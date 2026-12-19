package io.ratebraid.core;

import java.util.Objects;

/**
 * Optional single-flight handoff for one producer and one owner. Preallocate a separate channel for
 * each pair. A request stays outstanding until the producer consumes the result. No cancellation,
 * retries or ownership transfer. If an owner stops, fail closed outside the channel. Never
 * manufacture a reply.
 */
public final class AdmissionChannel {
    private static final int EMPTY = 0, POSTED = 1, DONE = 2;
    private final Thread producer;
    private final OwnedAdmission budget;
    private final int partition;
    private volatile int phase;
    private long key, time, result;

    public AdmissionChannel(OwnedAdmission budget, int partition, Thread producer) {
        this.budget = Objects.requireNonNull(budget);
        this.producer = Objects.requireNonNull(producer);
        budget.validateChannel(partition, producer);
        this.partition = partition;
    }

    /** Returns false on backpressure. A successful offer is not an admission. */
    public boolean offer(long keyHash, long nowNanos) {
        requireProducer();
        if (budget.ownerIndex(keyHash) != partition) {
            throw new IllegalArgumentException("wrong partition");
        }
        if (phase != EMPTY) {
            return false;
        }
        key = keyHash;
        time = nowNanos;
        phase = POSTED;
        return true;
    }

    /** Called by the designated owner only. */
    public boolean serve() {
        budget.requireOwner(partition);
        if (phase != POSTED) {
            return false;
        }
        result = budget.checkNanos(key, time);
        phase = DONE;
        return true;
    }

    /** Returns -1 while no result is available, zero on grant or a positive delay on refusal. */
    public long pollNanos() {
        requireProducer();
        if (phase != DONE) {
            return -1;
        }
        long retry = result;
        phase = EMPTY;
        return retry;
    }

    private void requireProducer() {
        if (Thread.currentThread() != producer) {
            throw new IllegalStateException("wrong producer");
        }
    }
}
