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
        PIPELINED,
        /** Six complete rows per payload line with two split rows per group. */
        BLOCKED,
        /** BLOCKED payloads and seven reversible alternatives from a single home. */
        ROUTED;

        boolean independent() {
            return this == WORDS || this == PIPELINED || this == BLOCKED || this == ROUTED;
        }

        boolean fixed() {
            return this == FIXED || independent();
        }
    }

    private static final int STRIPES = 64;
    private final Stripe[] shards = new Stripe[STRIPES];
    private final Thread[] owners;
    private final long rate;
    private final boolean primary, staging;
    private final Window[] windows;

    /** Threads are ordered by partition. Their identity, not their name or id, is checked. */
    public OwnedAdmission(LimitPolicy policy, int slots, Layout layout, Thread... threads) {
        Objects.requireNonNull(layout);
        primary = layout == Layout.PRIMARY;
        staging = layout == Layout.WORDS || layout == Layout.FIXED || layout == Layout.BLOCKED;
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

    /**
     * Fresh-traffic view that defers reuse through the inclusive renewal delay,
     * measured in ledger nanoseconds after expiry. No overflow rows are held.
     * Even a zero delay protects a same-timestamp tie. Route every unrelated
     * new identity through this view. A reset, an unrestricted writer or a
     * later renewal can still displace an incumbent. Bind once on setup.
     */
    public ReadyAdmission.KeyGate freshGateForRenewalDelay(long maximumDelayNanos) {
        if (maximumDelayNanos < 0 || maximumDelayNanos == Long.MAX_VALUE) {
            throw new IllegalArgumentException("renewal delay must admit a positive exclusive bound");
        }
        return freshGate(maximumDelayNanos + 1, 0);
    }

    /**
     * A restrictive view of this same ledger for new identities. Keep overflow
     * available to the ordinary renewal path and defer reuse of a different
     * principal's expired row by a grace interval. A refusal can be conservative
     * even if another row exists. Bind once per policy and use on the key owner.
     */
    public ReadyAdmission.KeyGate freshGate(long graceNanos) {
        return freshGate(graceNanos, 16);
    }

    /** Hold the last 0..16 overflow rows in each local region for ordinary checks.
     * The withheld rows are still searched for matches. No live debt is displaced.
     */
    public ReadyAdmission.KeyGate freshGate(long graceNanos, int heldRows) {
        if (!staging || graceNanos < 0 || heldRows < 0 || heldRows > 16) {
            throw new IllegalArgumentException("requires FIXED, WORDS or BLOCKED, grace >= 0 and 0..16 rows");
        }
        return (key, now) -> {
            long mixed = PrimitiveHotCache.mix(key);
            int index = (int) mixed & (STRIPES - 1);
            requireOwner(index & (owners.length - 1));
            Stripe s = shards[index];
            advance(s, now);
            return s.packed.freshFixed(mixed, s.packed.fixedAddress(mixed, 0),
                    s.packed.fixedAddress(mixed, 1), s.plan, graceNanos, heldRows);
        };
    }

    private static void advance(Stripe s, long nowNanos) {
        s.staged = false;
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

    /**
     * Dispatch exactly three ready entries at offset, in order. On WORDS, BLOCKED or FIXED
     * all six descriptors can be read ahead. Other layouts and stripe conflicts
     * take the scalar path. Retry results use the same offset as the inputs.
     * A throwing callback leaves its decision in place and stops the suffix.
     */
    public void dispatchThreeNanos(
            long[] keys, long[] times, long[] ids, long[] retries, int offset,
            OwnerDispatch.Handler handler) {
        Objects.checkFromIndexSize(offset, 3, ids.length);
        Objects.checkFromIndexSize(offset, 3, retries.length);
        three(keys, times, ids, retries, offset, -1, Objects.requireNonNull(handler));
    }

    /** Three ordered checks without callbacks. Inputs may alias the retry array. */
    public void checkThreeNanos(long[] keys, long[] times, long[] retries, int offset) {
        Objects.checkFromIndexSize(offset, 3, retries.length);
        three(keys, times, null, retries, offset, -1, null);
    }

    private static void deliver(
            long wait, long key, long id, int index, long[] out, OwnerDispatch.Handler handler) {
        if (out != null) {
            out[index] = wait;
        }
        if (handler != null) {
            if (wait == 0) {
                handler.execute(id, key);
            } else {
                handler.denied(id, key, wait);
            }
        }
    }

    // No speculative clock advance. The owner is now at the actual commit
    // point, so all tag checks and the sole write use the current time.
    private static long observed(
            Stripe s, long h, long time, long a, long b, long left, long right) {
        if (left < 0 || s.packed.mayTranslate()) {
            return fixed(s, h, time, a, b);
        }
        advance(s, time);
        return s.packed.fixedWithHeaders(h, a, b, left, right, s.plan);
    }

    // The ring passes a wrapping head only after observing three ready slots.
    void three(
            long[] keys, long[] times, long[] ids, long[] out, int offset, int mask,
            OwnerDispatch.Handler handler) {
        if (mask == -1) {
            Objects.checkFromIndexSize(offset, 3, keys.length);
            Objects.checkFromIndexSize(offset, 3, times.length);
        }
        int i = offset & mask, j = (offset + 1) & mask, k = (offset + 2) & mask;
        long x = keys[i], y = keys[j], z = keys[k];
        long h = PrimitiveHotCache.mix(x), g = PrimitiveHotCache.mix(y), f = PrimitiveHotCache.mix(z);
        int ownerMask = owners.length - 1, owner = (int) h & ownerMask;
        requireOwner(owner);
        if ((((int) g ^ owner) & ownerMask) != 0 || (((int) f ^ owner) & ownerMask) != 0) {
            throw new IllegalStateException("mixed owners");
        }
        Window w = windows == null ? null : windows[owner];
        if (w != null && w.active) {
            throw new IllegalStateException("recursive window");
        }
        long tx = times[i], ty = times[j], tz = times[k];
        long ix = ids == null ? 0 : ids[i];
        long iy = ids == null ? 0 : ids[j];
        long iz = ids == null ? 0 : ids[k];
        Stripe p = shards[(int) h & 63], q = shards[(int) g & 63], r = shards[(int) f & 63];
        if (w != null) {
            w.active = true;
        }
        try {
            if (!staging || p == q || p == r || q == r) {
                deliver(checkNanos(x, tx), x, ix, i, out, handler);
                deliver(checkNanos(y, ty), y, iy, j, out, handler);
                deliver(checkNanos(z, tz), z, iz, k, out, handler);
                return;
            }
            PackedLedger a = p.packed, b = q.packed, c = r.packed;
            long a0 = a.fixedAddress(h, 0), a1 = a.fixedAddress(h, 1);
            long b0 = b.fixedAddress(g, 0), b1 = b.fixedAddress(g, 1);
            long c0 = c.fixedAddress(f, 0), c1 = c.fixedAddress(f, 1);
            long al = a.descriptor(a0), ar = a.descriptor(a1);
            long bl = b.descriptor(b0), br = b.descriptor(b1);
            long cl = c.descriptor(c0), cr = c.descriptor(c1);
            // The window guard excludes other plans. Reuse the existing
            // invalidation flags for the two pending descriptor pairs only.
            q.staged = true;
            r.staged = true;
            deliver(observed(p, h, tx, a0, a1, al, ar), x, ix, i, out, handler);
            deliver(observed(q, g, ty, b0, b1, q.staged ? bl : -1, br), y, iy, j, out, handler);
            deliver(observed(r, f, tz, c0, c1, r.staged ? cl : -1, cr), z, iz, k, out, handler);
        } finally {
            q.staged = false;
            r.staged = false;
            if (w != null) {
                w.active = false;
            }
        }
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
        final long[] left = new long[MAX_WINDOW], right = new long[MAX_WINDOW];
        final int[] next = new int[MAX_WINDOW], front = new int[STRIPES];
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

    /**
     * Plan independent stripes of a ready window, then publish in input order.
     * Supports WORDS, BLOCKED and FIXED. Supply no more than MAX_WINDOW entries.
     * A callback failure stops the window after that item's decision. Later
     * plans have no effect on quota or clock state.
     */
    public void dispatchStagedNanos(
            long[] keys, long[] times, long[] ids, long[] retries, int n,
            OwnerDispatch.Handler handler) {
        Objects.checkFromIndexSize(0, n, ids.length);
        Objects.checkFromIndexSize(0, n, retries.length);
        staged(keys, times, ids, retries, n, Objects.requireNonNull(handler), 0, -1);
    }

    /** Same ordered decisions as dispatchStagedNanos, without callbacks. */
    public void checkStagedNanos(long[] keys, long[] times, long[] retries, int n) {
        Objects.checkFromIndexSize(0, n, retries.length);
        staged(keys, times, null, retries, n, null, 0, -1);
    }

    boolean supportsStaging() {
        return staging;
    }

    private static void prepare(Window w, int i, boolean initial) {
        Stripe s = w.stripe[i];
        PackedLedger p = s.packed;
        long a = w.first[i], b = w.second[i];
        long left = initial ? w.left[i] : p.descriptor(a);
        long right = initial ? w.right[i] : p.descriptor(b);
        long elapsed = s.initialized ? w.time[i] - s.last : 0;
        s.delay = p.stage(a, b, left, right, elapsed, s.plan);
        s.staged = s.delay >= 0;
    }

    // The queue supplies a wrapped interval. Public array calls use offset 0
    // and mask -1. A stripe has at most one prepared decision, for its head.
    void staged(
            long[] keys, long[] times, long[] ids, long[] out, int n,
            OwnerDispatch.Handler handler, int offset, int mask) {
        if (!staging) {
            throw new IllegalStateException("requires WORDS, BLOCKED or FIXED");
        }
        Objects.checkFromIndexSize(0, n, MAX_WINDOW);
        Objects.checkFromIndexSize(0, n, keys.length);
        Objects.checkFromIndexSize(0, n, times.length);
        if (n == 0) {
            return;
        }
        int owner = ownerIndex(keys[offset & mask]);
        requireOwner(owner);
        Window w = windows[owner];
        if (w.active) {
            throw new IllegalStateException("recursive window");
        }
        w.active = true;
        int ready = 0;
        long seen = 0;
        boolean complete = false;
        try {
            // Reverse links preserve FIFO within each stripe. No callback or
            // ledger mutation can happen during validation and observation.
            for (int i = n - 1; i >= 0; i--) {
                int index = (offset + i) & mask;
                long key = keys[index], h = PrimitiveHotCache.mix(key);
                if (((int) h & (owners.length - 1)) != owner) {
                    throw new IllegalStateException("mixed owners");
                }
                int stripe = (int) h & 63;
                Stripe s = shards[stripe];
                w.stripe[i] = s;
                w.keys[i] = key;
                w.time[i] = times[index];
                if (handler != null) {
                    w.ids[i] = ids[index];
                }
                w.mixed[i] = h;
                w.first[i] = s.packed.fixedAddress(h, 0);
                w.second[i] = s.packed.fixedAddress(h, 1);
                long bit = 1L << stripe;
                int next = (seen & bit) == 0 ? -1 : w.front[stripe];
                if (next >= 0) {
                    ready &= ~(1 << next);
                }
                seen |= bit;
                w.next[i] = next;
                w.front[stripe] = i;
                ready |= 1 << i;
            }
            for (int bits = ready; bits != 0; bits &= bits - 1) {
                int i = Integer.numberOfTrailingZeros(bits);
                PackedLedger p = w.stripe[i].packed;
                w.left[i] = p.descriptor(w.first[i]);
                w.right[i] = p.descriptor(w.second[i]);
            }
            for (int bits = ready; bits != 0; bits &= bits - 1) {
                prepare(w, Integer.numberOfTrailingZeros(bits), true);
            }
            for (int i = 0; i < n; i++) {
                Stripe s = w.stripe[i];
                // A scalar call from an earlier callback invalidates its stripe
                // before it can touch either the clock or the shared plan.
                boolean valid = s.staged;
                advance(s, w.time[i]);
                long wait;
                if (valid) {
                    wait = s.delay;
                    if (wait == 0) {
                        s.packed.publishStage(s.plan);
                    }
                } else {
                    wait = s.packed.ownedFixed(w.mixed[i], w.first[i], w.second[i], s.plan);
                }
                if (out != null) {
                    out[i] = wait;
                }
                if (w.next[i] >= 0) {
                    prepare(w, w.next[i], false);
                }
                if (handler != null) {
                    if (wait == 0) {
                        handler.execute(w.ids[i], w.keys[i]);
                    } else {
                        handler.denied(w.ids[i], w.keys[i], wait);
                    }
                }
            }
            complete = true;
        } finally {
            if (!complete) {
                for (long bits = seen; bits != 0; bits &= bits - 1) {
                    shards[Long.numberOfTrailingZeros(bits)].staged = false;
                }
            }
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
        boolean initialized, staged;
        long delay;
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
                            layout == Layout.PIPELINED || layout == Layout.BLOCKED
                                    || layout == Layout.ROUTED,
                            layout == Layout.PIPELINED,
                            layout == Layout.BLOCKED || layout == Layout.ROUTED,
                            layout == Layout.ROUTED);
            if (!packed.clustered()) {
                throw new IllegalArgumentException("requires regional clock layout");
            }
        }
    }
}
