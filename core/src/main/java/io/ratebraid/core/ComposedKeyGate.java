package io.ratebraid.core;

import java.util.Objects;
import java.util.function.LongUnaryOperator;

/**
 * Bind one static burst-one principal budget and mandatory additional limits to
 * the existing atomic batch API. Owner-local scratch. Each limit must belong to
 * the same limiter. Key mappings must be stable, side-effect free and non-reentrant.
 * The survival inventory covers the principal budget only.
 */
public final class ComposedKeyGate implements ReadyAdmission.KeyGate {
    public record Requirement(RatebraidLimiter.Budget budget, LongUnaryOperator key) {
        public Requirement {
            Objects.requireNonNull(budget);
            Objects.requireNonNull(key);
        }
    }

    private final Thread owner = Thread.currentThread();
    private final RatebraidLimiter.AdmissionBatch batch;
    private final RatebraidLimiter.Budget principal;
    private final Requirement[] requirements;
    private boolean active;

    public ComposedKeyGate(RatebraidLimiter limiter, RatebraidLimiter.Budget principal, Requirement... extra) {
        batch = Objects.requireNonNull(limiter).newBatch();
        this.principal = Objects.requireNonNull(principal);
        requirements = extra.clone();
        for (Requirement requirement : requirements) {
            Objects.requireNonNull(requirement);
        }
    }

    @Override
    public long checkNanos(long key, long now) {
        if (Thread.currentThread() != owner || active) {
            throw new IllegalStateException("requires exclusive owner");
        }
        active = true;
        try {
            batch.add(principal, key);
            for (Requirement item : requirements) {
                batch.add(item.budget, item.key.applyAsLong(key));
            }
            return batch.checkNanos(now);
        } finally {
            batch.clear();
            active = false;
        }
    }
}
