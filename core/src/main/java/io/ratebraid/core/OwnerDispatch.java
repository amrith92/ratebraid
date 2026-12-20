package io.ratebraid.core;

import java.util.Objects;

/**
 * Bounded, asynchronous dispatch from one ingress thread to existing owners. Use one instance per
 * ingress thread. Each lane has a single producer and a single consumer. The owner executes the
 * application callback directly. An offer never grants permission. No worker creation or busy loop
 * is hidden.
 */
public final class OwnerDispatch {
    public interface Handler extends OwnedAdmission.Handler {
        void denied(long requestId, long keyHash, long retryNanos);
    }

    private final Thread producer;
    private final OwnedAdmission budget;
    private final Lane[] lanes;

    private static final class Lane implements Handler {
        final long[] keys, times, ids;
        final int mask;
        volatile long head, tail;
        boolean draining;
        Handler target;

        @Override
        public void execute(long id, long key) {
            head++;
            target.execute(id, key);
        }

        @Override
        public void denied(long id, long key, long retry) {
            head++;
            target.denied(id, key, retry);
        }

        Lane(int capacity) {
            keys = new long[capacity];
            times = new long[capacity];
            ids = new long[capacity];
            mask = capacity - 1;
        }
    }

    public OwnerDispatch(OwnedAdmission budget, Thread producer, int capacityPerOwner) {
        this.budget = Objects.requireNonNull(budget);
        this.producer = Objects.requireNonNull(producer);
        budget.validateChannel(0, producer);
        if (capacityPerOwner <= 0 || Integer.bitCount(capacityPerOwner) != 1) {
            throw new IllegalArgumentException("positive power-of-two capacity required");
        }
        lanes = new Lane[budget.partitions()];
        for (int i = 0; i < lanes.length; i++) {
            lanes[i] = new Lane(capacityPerOwner);
        }
    }

    /** Return false when full. The caller retains responsibility for that request. */
    public boolean offer(long requestId, long keyHash, long nowNanos) {
        if (Thread.currentThread() != producer) {
            throw new IllegalStateException("wrong ingress");
        }
        Lane q = lanes[budget.ownerIndex(keyHash)];
        long tail = q.tail;
        if (tail - q.head == q.keys.length) {
            return false;
        }
        int index = (int) tail & q.mask;
        q.ids[index] = requestId;
        q.keys[index] = keyHash;
        q.times[index] = nowNanos;
        q.tail = tail + 1;
        return true;
    }

    /**
     * Drain ready triples without waiting. Any partial tail runs immediately
     * through scalar dispatch. Release each slot just before its callback.
     */
    public int drainThree(int owner, int limit, Handler handler) {
        if (limit < 0) {
            throw new IllegalArgumentException("negative limit");
        }
        Objects.requireNonNull(handler);
        budget.requireOwner(Objects.checkIndex(owner, lanes.length));
        Lane q = lanes[owner];
        if (q.draining) {
            throw new IllegalStateException("recursive drain");
        }
        q.draining = true;
        q.target = handler;
        try {
            int n = 0;
            while (n < limit) {
                long head = q.head, ready = q.tail - head;
                if (ready == 0) {
                    break;
                }
                if (ready >= 3 && limit - n >= 3) {
                    budget.three(q.keys, q.times, q.ids, null, (int) head, q.mask, q);
                    n += 3;
                } else {
                    int i = (int) head & q.mask;
                    long id = q.ids[i], key = q.keys[i];
                    long delay = budget.dispatchNanos(key, q.times[i], id, q);
                    if (delay != 0) {
                        q.denied(id, key, delay);
                    }
                    n++;
                }
            }
            return n;
        } finally {
            q.target = null;
            q.draining = false;
        }
    }

    /**
     * Process up to limit ready arrivals in windows no larger than width.
     * Never wait for a full window. Each slot is released after its decision
     * and before user code. A throwing callback leaves the suffix queued.
     */
    public int drainStaged(int owner, int limit, Handler handler, int width) {
        if (!budget.supportsStaging()) {
            throw new IllegalStateException("requires WORDS, BLOCKED or FIXED");
        }
        if (limit < 0 || width < 1 || width > OwnedAdmission.MAX_WINDOW) {
            throw new IllegalArgumentException("nonnegative limit and width in 1..32 required");
        }
        Objects.requireNonNull(handler);
        budget.requireOwner(Objects.checkIndex(owner, lanes.length));
        Lane q = lanes[owner];
        if (q.draining) {
            throw new IllegalStateException("recursive drain");
        }
        q.draining = true;
        q.target = handler;
        try {
            int n = 0;
            while (n < limit) {
                long head = q.head;
                int count = (int) Math.min(q.tail - head, Math.min(width, limit - n));
                if (count == 0) {
                    break;
                }
                budget.staged(q.keys, q.times, q.ids, null, count, q, (int) head, q.mask);
                n += count;
            }
            return n;
        } finally {
            q.target = null;
            q.draining = false;
        }
    }

    /**
     * Process up to limit arrivals in lane order. Removing a request before invoking user code
     * prevents redelivery after an exception. A throwing callback leaves its debit in place. Only
     * the designated owner may drain.
     */
    public int drain(int owner, int limit, Handler handler) {
        return drain(owner, limit, handler, 0);
    }

    /**
     * A positive lookahead warms published requests on a fixed placement ledger without waiting for
     * arrivals. A zero lookahead disables hints. The head is still charged and dispatched first.
     */
    public int drain(int owner, int limit, Handler handler, int lookahead) {
        if (lookahead < 0 || lookahead > OwnedAdmission.MAX_WINDOW || lookahead == 1) {
            throw new IllegalArgumentException("lookahead must be zero or 2..32");
        }
        if (lookahead != 0 && !budget.supportsPrefetch()) {
            throw new IllegalStateException("requires a fixed placement layout");
        }
        Objects.requireNonNull(handler);
        if (limit < 0) {
            throw new IllegalArgumentException("negative limit");
        }
        budget.requireOwner(Objects.checkIndex(owner, lanes.length));
        Lane q = lanes[owner];
        if (q.draining) {
            throw new IllegalStateException("recursive drain");
        }
        q.draining = true;
        try {
            int n = 0;
            while (n < limit) {
                long head = q.head;
                long ready = q.tail - head;
                if (ready == 0) {
                    break;
                }
                if (lookahead != 0 && ready > lookahead) {
                    budget.prefetch(
                            q.keys[(int) (head + lookahead) & q.mask],
                            q.keys[(int) (head + lookahead / 2) & q.mask]);
                }
                int index = (int) head & q.mask;
                long k = q.keys[index], time = q.times[index], id = q.ids[index];
                q.head = head + 1;
                long delay = budget.dispatchNanos(k, time, id, handler);
                if (delay != 0) {
                    handler.denied(id, k, delay);
                }
                n++;
            }
            return n;
        } finally {
            q.draining = false;
        }
    }
}
