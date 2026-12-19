package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import java.util.Objects;

/**
 * Experimental standalone local ledger for one static, burst-one policy.
 * A thread owns each stripe for the life of the object. Route a key to
 * ownerIndex before executing it. Publish this instance safely to the threads.
 * Never combine independent instances for the same outstanding quota.
 * No failover, lease changes, external accounting, or multi-policy transactions.
 */
public final class OwnedAdmission {
    public enum Layout { REGIONAL, ALIGNED, PRIMARY }
    private static final int STRIPES = 64;
    private final Stripe[] shards = new Stripe[STRIPES];
    private final Thread[] owners;
    private final long rate;
    private final boolean primary;

    /** Threads are ordered by partition. Their identity, not their name or id, is checked. */
    public OwnedAdmission(LimitPolicy policy, int slots, Layout layout, Thread... threads) {
        Objects.requireNonNull(layout);
        primary = layout == Layout.PRIMARY;
        if (slots < STRIPES * 16384 || policy.burstTokens() != 1.0)
            throw new IllegalArgumentException("requires large static burst-one policy");
        rate = FixedPointQuota.grant(policy,1.0,-1).rate();
        if (rate == 0 || rate >= FixedPointQuota.ONE)
            throw new IllegalArgumentException("requires fractional positive rate");
        if (threads.length > STRIPES || Integer.bitCount(threads.length) != 1)
            throw new IllegalArgumentException("one to 64 owners, power of two");
        owners = threads.clone();
        for (int i=0; i<owners.length; i++) {
            Objects.requireNonNull(owners[i]);
            for (int j=0; j<i; j++) if (owners[i] == owners[j])
                throw new IllegalArgumentException("duplicate owner");
        }
        for (int i=0; i<STRIPES; i++) {
            int n = slots / STRIPES + (i < slots % STRIPES ? 1 : 0);
            shards[i] = new Stripe(n, rate, layout);
        }
    }

    void validateChannel(int partition, Thread producer) {
        Objects.checkIndex(partition,owners.length);
        for (Thread t : owners) if (t == producer)
            throw new IllegalArgumentException("use separate producer threads");
    }

    void requireOwner(int partition) {
        if (Thread.currentThread() != owners[partition]) throw new IllegalStateException("wrong owner");
    }

    public int ownerIndex(long keyHash) {
        return (int) PrimitiveHotCache.mix(keyHash) & (owners.length - 1);
    }

    /** Use one monotonic time domain. Negative elapsed intervals grant no refill. */
    public long checkNanos(long keyHash, long nowNanos) {
        long mixed = PrimitiveHotCache.mix(keyHash);
        int stripe = (int) mixed & (STRIPES - 1);
        if (Thread.currentThread() != owners[stripe & (owners.length - 1)])
            throw new IllegalStateException("wrong owner");
        Stripe s = shards[stripe];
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
        if (primary) return p.ownedPrimary(mixed,s.plan);
        long wait = p.prepare(keyHash,0,0,0,FixedPointQuota.ONE,rate,s.plan);
        if (wait == 0) p.commit(keyHash,s.plan);
        return wait;
    }

    /** Called synchronously on the designated owner only after a committed debit. */
    @FunctionalInterface
    public interface Handler {
        void execute(long requestId, long keyHash);
    }

    /** Execute on this owner if admitted. Exceptions never refund a debit. */
    public long dispatchNanos(long keyHash, long nowNanos, long requestId, Handler handler) {
        Objects.requireNonNull(handler);
        long delay = checkNanos(keyHash,nowNanos);
        if (delay == 0) handler.execute(requestId,keyHash);
        return delay;
    }

    int partitions() { return owners.length; }

    private static final class Stripe {
        final PackedLedger packed;
        final PackedLedger.Plan plan = new PackedLedger.Plan();
        boolean initialized;
        long last;

        Stripe(int n, long rate, Layout layout) {
            packed = new PackedLedger(n,6,FixedPointQuota.ONE,true,0,0,rate,0,layout != Layout.REGIONAL,layout == Layout.PRIMARY);
            if (!packed.clustered()) throw new IllegalArgumentException("requires regional clock layout");
        }
    }
}
