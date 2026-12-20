package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;

import java.util.Objects;

/**
 * Experimental standalone local ledger for one static, burst-one policy. A thread owns each stripe
 * for the life of the object. Route a key to ownerIndex before executing it. Publish this instance
 * safely to the threads. Never combine independent instances for the same outstanding quota. No
 * failover, lease changes, external accounting, or multi-policy transactions.
 */
public final class OwnedAdmission {
    public enum Layout {
        REGIONAL,
        ALIGNED,
        PRIMARY,
        FIXED,
        /** Fixed routing with disjoint 64- and 16-bit payloads. Requires a 43-bit
         * address suffix and a 47-bit deadline in every stripe. */
        WORDS,
        /** WORDS geometry with aligned direct payloads and early FIFO reads. */
        PIPELINED;

        boolean independent() {
            return this == WORDS || this == PIPELINED;
        }

        boolean fixed() {
            return this == FIXED || independent();
        }
    }

    private static final int STRIPES = 64;
    private final Stripe[] shards = new Stripe[STRIPES];
    private final Thread[] owners;
    private final long rate;
    private final boolean primary;
    private final Window[] windows;

    /** Threads are ordered by partition. Their identity, not their name or id, is checked. */
    public OwnedAdmission(LimitPolicy policy, int slots, Layout layout, Thread... threads) {
        Objects.requireNonNull(layout);
        primary = layout == Layout.PRIMARY;
        if (slots < STRIPES * 16384 || policy.burstTokens() != 1.0) {
            throw new IllegalArgumentException("requires large static burst-one policy");
        }
        rate = FixedPointQuota.grant(policy, 1.0, -1).rate();
        if (rate == 0 || rate >= FixedPointQuota.ONE) {
            throw new IllegalArgumentException("requires fractional positive rate");
        }
        if (threads.length > STRIPES || Integer.bitCount(threads.length) != 1) {
            throw new IllegalArgumentException("one to 64 owners, power of two");
        }
        owners = threads.clone();
        windows = layout.fixed() ? new Window[owners.length] : null;
        for (int i = 0; i < owners.length; i++) {
            Objects.requireNonNull(owners[i]);
            if (windows != null) {
                windows[i] = new Window();
            }
            for (int j = 0; j < i; j++) {
                if (owners[i] == owners[j]) {
                    throw new IllegalArgumentException("duplicate owner");
                }
            }
        }
        for (int i = 0; i < STRIPES; i++) {
            int n = slots / STRIPES + (i < slots % STRIPES ? 1 : 0);
            shards[i] = new Stripe(n, rate, layout);
        }
    }

    void validateChannel(int partition, Thread producer) {
        Objects.checkIndex(partition, owners.length);
        for (Thread t : owners) {
            if (t == producer) {
                throw new IllegalArgumentException("use separate producer threads");
            }
        }
    }

    void requireOwner(int partition) {
        if (Thread.currentThread() != owners[partition]) {
            throw new IllegalStateException("wrong owner");
        }
    }

    public int ownerIndex(long keyHash) {
        return (int) PrimitiveHotCache.mix(keyHash) & (owners.length - 1);
    }

    /**
     * Issue read hints for two already available future requests on this owner. The farther
     * request warms two headers and the nearer one warms plausible payload rows. Discarding,
     * repeating or reordering hints never consumes quota. The caller still submits every key
     * through checkNanos or dispatchNanos in arrival order.
     */
    public void prefetch(long farther, long nearer) {
        if (windows == null) {
            throw new IllegalStateException("requires a fixed placement layout");
        }
        long a = PrimitiveHotCache.mix(farther);
        long b = PrimitiveHotCache.mix(nearer);
        requireOwner((int) a & (owners.length - 1));
        requireOwner((int) b & (owners.length - 1));
        PackedLedger f = shards[(int) a & 63].packed;
        PackedLedger n = shards[(int) b & 63].packed;
        f.hintHeader(f.fixedAddress(a, 0));
        f.hintHeader(f.fixedAddress(a, 1));
        n.hintRow(n.fixedAddress(b, 0));
        n.hintRow(n.fixedAddress(b, 1));
    }

    /** Use one monotonic time domain. Negative elapsed intervals grant no refill. */
    public long checkNanos(long keyHash, long nowNanos) {
        long mixed = PrimitiveHotCache.mix(keyHash);
        int stripe = (int) mixed & (STRIPES - 1);
        if (Thread.currentThread() != owners[stripe & (owners.length - 1)]) {
            throw new IllegalStateException("wrong owner");
        }
        Stripe s = shards[stripe];
        if (windows != null) {
            return fixed(
                    s,
                    mixed,
                    nowNanos,
                    s.packed.fixedAddress(mixed, 0),
                    s.packed.fixedAddress(mixed, 1));
        }
        advance(s, nowNanos);
        PackedLedger p = s.packed;
        if (primary) {
            return p.ownedPrimary(mixed, s.plan);
        }
        long wait = p.prepare(keyHash, 0, 0, 0, FixedPointQuota.ONE, rate, s.plan);
        if (wait == 0) {
            p.commit(keyHash, s.plan);
        }
        return wait;
    }

    private static void advance(Stripe s, long nowNanos) {
        PackedLedger p = s.packed;
        p.begin(false);
        if (!s.initialized) {
            s.initialized = true;
            s.last = nowNanos;
        } else {
            long elapsed = nowNanos - s.last;
            if (elapsed > 0) {
                p.advanceWall(elapsed);
                s.last = nowNanos;
            }
        }
    }

    private static long fixed(Stripe s, long mixed, long time, long a, long b) {
        advance(s, time);
        return s.packed.ownedFixed(mixed, a, b, s.plan);
    }

    public static final int MAX_WINDOW = 32;

    private static final class Window {
        final long[] mixed = new long[MAX_WINDOW],
                first = new long[MAX_WINDOW],
                second = new long[MAX_WINDOW];
        final long[] keys = new long[MAX_WINDOW],
                time = new long[MAX_WINDOW],
                ids = new long[MAX_WINDOW];
        final Stripe[] stripe = new Stripe[MAX_WINDOW];
        boolean active;
    }

    /**
     * Caller supplies a ready window on a fixed placement owner. Output is one retry delay per input. No
     * waiting for a full batch. All ownership and array checks precede the first mutation. Do not
     * race changes to input arrays.
     */
    public void checkWindowNanos(long[] keys, long[] times, long[] retries, int count) {
        window(keys, times, null, retries, count, null);
    }

    /**
     * Snapshot a ready window, then commit and dispatch each item in order. If a handler throws,
     * its debit remains and later items are untouched. The handler is also called on denials, with
     * the exact retry result.
     */
    public void dispatchWindowNanos(
            long[] keys,
            long[] times,
            long[] ids,
            long[] retries,
            int count,
            OwnerDispatch.Handler handler) {
        Objects.checkFromIndexSize(0, count, ids.length);
        window(keys, times, ids, retries, count, Objects.requireNonNull(handler));
    }

    private void window(
            long[] keys,
            long[] times,
            long[] ids,
            long[] out,
            int n,
            OwnerDispatch.Handler handler) {
        if (windows == null) {
            throw new IllegalStateException("requires a fixed placement layout");
        }
        Objects.checkFromIndexSize(0, n, MAX_WINDOW);
        Objects.checkFromIndexSize(0, n, keys.length);
        Objects.checkFromIndexSize(0, n, times.length);
        Objects.checkFromIndexSize(0, n, out.length);
        if (n == 0) {
            return;
        }
        int owner = ownerIndex(keys[0]);
        requireOwner(owner);
        Window w = windows[owner];
        if (w.active) {
            throw new IllegalStateException("recursive window");
        }
        w.active = true;
        try {
            for (int i = 0; i < n; i++) {
                long key = keys[i], h = PrimitiveHotCache.mix(key);
                if (((int) h & (owners.length - 1)) != owner) {
                    throw new IllegalStateException("mixed owners");
                }
                Stripe s = shards[(int) h & 63];
                w.stripe[i] = s;
                w.keys[i] = key;
                w.time[i] = times[i];
                if (handler != null) {
                    w.ids[i] = ids[i];
                }
                w.mixed[i] = h;
                w.first[i] = s.packed.fixedAddress(h, 0);
                w.second[i] = s.packed.fixedAddress(h, 1);
                s.packed.hintHeader(w.first[i]);
                s.packed.hintHeader(w.second[i]);
            }
            for (int i = 0; i < n; i++) {
                PackedLedger p = w.stripe[i].packed;
                p.hintRow(w.first[i]);
                p.hintRow(w.second[i]);
            }
            for (int i = 0; i < n; i++) {
                long wait = fixed(w.stripe[i], w.mixed[i], w.time[i], w.first[i], w.second[i]);
                out[i] = wait;
                if (handler != null) {
                    if (wait == 0) {
                        handler.execute(w.ids[i], w.keys[i]);
                    } else {
                        handler.denied(w.ids[i], w.keys[i], wait);
                    }
                }
            }
        } finally {
            w.active = false;
        }
    }

    /** Called synchronously on the designated owner only after a committed debit. */
    @FunctionalInterface
    public interface Handler {
        void execute(long requestId, long keyHash);
    }

    /** Execute on this owner if admitted. Exceptions never refund a debit. */
    public long dispatchNanos(long keyHash, long nowNanos, long requestId, Handler handler) {
        Objects.requireNonNull(handler);
        long delay = checkNanos(keyHash, nowNanos);
        if (delay == 0) {
            handler.execute(requestId, keyHash);
        }
        return delay;
    }

    boolean supportsPrefetch() {
        return windows != null;
    }

    int partitions() {
        return owners.length;
    }

    private static final class Stripe {
        final PackedLedger packed;
        final PackedLedger.Plan plan = new PackedLedger.Plan();
        boolean initialized;
        long last;

        Stripe(int n, long rate, Layout layout) {
            packed =
                    new PackedLedger(
                            n,
                            6,
                            FixedPointQuota.ONE,
                            true,
                            0,
                            0,
                            rate,
                            0,
                            layout != Layout.REGIONAL,
                            layout == Layout.PRIMARY,
                            layout.fixed(),
                            layout.independent(),
                            layout == Layout.PIPELINED,
                            layout == Layout.PIPELINED);
            if (!packed.clustered()) {
                throw new IllegalArgumentException("requires regional clock layout");
            }
        }
    }
}
