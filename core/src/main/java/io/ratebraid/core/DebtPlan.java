package io.ratebraid.core;

import java.util.Objects;

/**
 * Initial inventory and a conservative spending schedule for one burst-one lane.
 * Counts include every pre-existing live debit. A cohort's remaining time must
 * upper-bound its latest outstanding deadline at the configured origin.
 */
public final class DebtPlan {
    public record Cohort(int count, long remainingNanos) {
        public Cohort {
            if (count < 0 || remainingNanos <= 0) {
                throw new IllegalArgumentException("invalid initial cohort");
            }
        }
    }

    public record Snapshot(int capacity, int live, int spent, int available, long elapsedNanos) {
    }

    private final int capacity;
    private final long horizon, width;
    private final int[] initial = new int[65];
    private final int initialLive;
    private final boolean continuous;

    /**
     * Steady pacing for a disjoint, initially empty inventory. Reserve any
     * incumbents separately in the policy margin. Unused credit caps at the
     * lane burst. The service limit and actual room remain independently binding.
     */
    public static DebtPlan sustained(int capacity, long lifetimeNanos) {
        return new DebtPlan(capacity, lifetimeNanos, lifetimeNanos, true);
    }

    public DebtPlan(int capacity, long lifetimeNanos, long horizonNanos, Cohort... opening) {
        this(capacity, lifetimeNanos, horizonNanos, false, opening);
    }

    private DebtPlan(int capacity, long lifetimeNanos, long horizonNanos, boolean steady, Cohort... opening) {
        continuous = steady;
        if (capacity < 0 || lifetimeNanos <= 0 || horizonNanos <= 0 || horizonNanos > lifetimeNanos) {
            throw new IllegalArgumentException("invalid capacity or duration");
        }
        this.capacity = capacity;
        horizon = horizonNanos;
        width = 1 + (lifetimeNanos - 1) / 64;
        if (steady && (capacity == 0 || width > Long.MAX_VALUE / 65)) {
            throw new IllegalArgumentException("invalid sustained inventory or lifetime");
        }
        int count = 0;
        for (Cohort cohort : Objects.requireNonNull(opening)) {
            if (cohort.remainingNanos > lifetimeNanos || cohort.count > capacity - count) {
                throw new IllegalArgumentException("opening inventory exceeds plan");
            }
            int index = 1 + (int) ((cohort.remainingNanos - 1) / width);
            initial[index] += cohort.count;
            count += cohort.count;
        }
        initialLive = count;
    }

    public int capacity() {
        return capacity;
    }

    // Mutable accounting is private to the consuming owner, even if two
    // deployments use the same immutable specification.
    final class Account {
        private final int[] bins = initial.clone();
        private final int burst;
        private int live = initialLive, spent, openSpent, cursor;
        private long elapsed, partial;
        private final long spacing;
        private long fraction;
        private int tokens;

        Account(int burst) {
            if (burst <= 0) {
                throw new IllegalArgumentException("positive burst required");
            }
            this.burst = burst;
            tokens = Math.min(capacity, burst);
            spacing = continuous ? 1 + (65 * width - 1) / (capacity - tokens + 1) : 0;
        }

        void advance(long dt) {
            if (continuous) {
                long earned = dt / spacing;
                long rest = dt % spacing;
                if (rest >= spacing - fraction) {
                    earned++;
                    fraction = rest - (spacing - fraction);
                } else {
                    fraction += rest;
                }
                int limit = Math.min(capacity, burst);
                tokens += (int) Math.min(limit - tokens, earned);
                if (tokens == limit) {
                    fraction = 0;
                }
            }
            // Split quotient and remainder so signed time arithmetic cannot overflow.
            long steps = dt / width;
            partial += dt % width;
            if (partial >= width) {
                partial -= width;
                steps++;
            }
            for (int i = 0; i < Math.min(steps, bins.length); i++) {
                cursor = (cursor + 1) % bins.length;
                live -= bins[cursor];
                bins[cursor] = 0;
            }
            if (dt >= horizon - elapsed) {
                elapsed = (dt - (horizon - elapsed)) % horizon;
                spent = 0;
                openSpent = 0;
            } else {
                elapsed += dt;
            }
        }

        int available() {
            int room = capacity - live;
            if (continuous) {
                return Math.min(room, tokens);
            }
            // Horizon <= lifetime, so no current-epoch debit can already
            // have expired. Thus room+spent cannot exceed capacity.
            int inventory = room + spent;
            if (inventory <= burst) {
                return room;
            }
            long spacing = 1 + (horizon - 1) / (inventory - burst);
            int unlocked = burst + (int) (elapsed / spacing);
            return Math.max(0, unlocked - spent);
        }

        // Earliest possible release. Stop at the next bin or epoch boundary
        // even when neither releases any inventory. Never extrapolate past it.
        long blockedNanos() {
            if (capacity == 0) {
                return Long.MAX_VALUE;
            }
            int room = capacity - live;
            long boundary = width - partial;
            if (continuous) {
                long wait = tokens == 0 ? spacing - fraction : 0;
                return room == 0 ? Math.max(boundary, wait) : wait;
            }
            if (room == 0) {
                return boundary;
            }
            int inventory = room + spent;
            if (inventory <= burst || spent < burst) {
                return 0;
            }
            long pace = 1 + (horizon - 1) / (inventory - burst);
            if (elapsed / pace > spent - burst) {
                return 0;
            }
            return Math.min(Math.min(boundary, horizon - elapsed), pace - elapsed % pace);
        }

        int shared(int reservePercent) {
            long unlocked = (long) available() + spent;
            return Math.max(0, (int) (unlocked * (100 - reservePercent) / 100) - openSpent);
        }

        int verifiedRoom(int floorPercent) {
            int unlocked = available() + spent;
            int held = (int) ((long) unlocked * floorPercent / 100);
            return Math.max(0, unlocked - held - (spent - openSpent));
        }

        void commit(boolean open) {
            if (open) {
                openSpent++;
            }
            // Newly charged debt remains until the 65th subsequent boundary.
            if (continuous) {
                tokens--;
            }
            bins[cursor]++;
            live++;
            spent++;
        }

        Snapshot snapshot() {
            return new Snapshot(capacity, live, spent, available(), elapsed);
        }
    }
}
