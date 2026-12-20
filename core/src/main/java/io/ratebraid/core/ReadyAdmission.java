package io.ratebraid.core;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Objects;
import java.util.random.RandomGenerator;

/**
 * Experimental single-owner service guard in front of one authoritative key ledger.
 * Call on the constructing thread. Use one instance per independent share, never
 * reset live accounts and never accept a class label directly from the caller.
 * Only schedule requests already waiting. No queue, window timer or migration.
 * See benchmarks/analysis/frontier/THEORY.md for eligibility assumptions.
 */
public final class ReadyAdmission {
    public static final byte SERVICE_LIMIT = 0;
    public static final byte GRANTED = 1;
    public static final byte KEY_LIMIT = 2;

    /**
     * A bound ledger, for example budget::checkNanos or owned::checkNanos.
     * Return zero exactly on a committed grant. Do not reenter, mutate the
     * inputs, change the clock, or throw after committing a key.
     */
    @FunctionalInterface
    public interface KeyGate {
        long checkNanos(long key, long now);
    }

    /**
     * Optional maximum outstanding open grants. Set lifetimeNanos to at least
     * the ledger's maximum debt lifetime. Account for pre-existing debt separately.
     * This controls aggregate count only. Placement failures remain possible.
     */
    public record OpenLimit(int maxLive, long lifetimeNanos) {
        public OpenLimit {
            if (maxLive < 0 || lifetimeNanos <= 0) {
                throw new IllegalArgumentException("invalid open limit");
            }
        }
    }

    private static final class Window {
        private final int[] bins = new int[65];
        private final int limit;
        private final long width;
        private long partial;
        private int cursor, used;

        Window(OpenLimit config) {
            limit = config.maxLive();
            width = 1 + (config.lifetimeNanos() - 1) / 64;
        }

        void advance(long elapsed) {
            long steps = elapsed / width;
            partial += elapsed % width;
            if (partial >= width) {
                partial -= width;
                steps++;
            }
            if (steps >= bins.length) {
                Arrays.fill(bins, 0);
                used = 0;
                cursor = 0;
            } else {
                for (int i = 0; i < steps; i++) {
                    cursor = (cursor + 1) % bins.length;
                    used -= bins[cursor];
                    bins[cursor] = 0;
                }
            }
        }

        int remaining() {
            return limit - used;
        }

        void add() {
            bins[cursor]++;
            used++;
        }
    }

    private final Window window;
    private final Thread owner = Thread.currentThread();
    private final KeyGate ledger;
    private final RandomGenerator random;
    private final int[] order;
    private final int reserved, shared, floor;
    private final long period;
    private long protectedBalance, sharedBalance, last;
    private boolean started, active;

    /** Each account starts full and refills its full capacity per periodNanos. */
    public ReadyAdmission(KeyGate ledger, int reserved, int shared, long periodNanos,
                          int openFloor, int width) {
        this(ledger, reserved, shared, periodNanos, openFloor, width, new SecureRandom());
    }

    /** A deterministic source is for replay only. Live draws must be unpredictable. */
    public ReadyAdmission(KeyGate ledger, int reserved, int shared, long periodNanos,
                          int openFloor, int width, RandomGenerator random) {
        this(ledger, reserved, shared, periodNanos, openFloor, width, random, null);
    }

    /** Supply null for no additional open limit. */
    public ReadyAdmission(KeyGate ledger, int reserved, int shared, long periodNanos,
                          int openFloor, int width, RandomGenerator random, OpenLimit limit) {
        window = limit == null ? null : new Window(limit);
        long total = (long) reserved + shared;
        if (periodNanos <= 0 || reserved < 0 || shared < 0 || total == 0
                || total > Integer.MAX_VALUE || total > Long.MAX_VALUE / periodNanos
                || openFloor < 0 || width <= 0) {
            throw new IllegalArgumentException("invalid service account or width");
        }
        this.ledger = Objects.requireNonNull(ledger);
        this.random = Objects.requireNonNull(random);
        this.reserved = reserved;
        this.shared = shared;
        this.floor = openFloor;
        this.period = periodNanos;
        this.order = new int[width];
        protectedBalance = reserved * period;
        sharedBalance = shared * period;
    }

    private void advance(long now) {
        if (!started) {
            started = true;
            last = now;
        } else if (now - last > 0) {
            if (window != null) {
                window.advance(now - last);
            }
            long dt = Math.min(period, now - last);
            protectedBalance += Math.min(reserved * period - protectedBalance, reserved * dt);
            sharedBalance += Math.min(shared * period - sharedBalance, shared * dt);
            last = now;
        }
    }

    // Read-only forecast for a single shared bucket. A stale time or
    // an unsupported layout yields no negative certificate.
    long blockedNanos(long now) {
        long dt = now - last;
        if (reserved != 0 || !started || dt < 0 || sharedBalance >= period) {
            return 0;
        }
        long refill = 1 + (period - sharedBalance - 1) / shared;
        return Math.max(0, refill - dt);
    }

    private boolean grant(long[] keys, byte[] result, int i, boolean verified) {
        if (ledger.checkNanos(keys[i], last) != 0) {
            result[i] = KEY_LIMIT;
            return false;
        }
        if (verified && protectedBalance >= period) {
            protectedBalance -= period;
        } else {
            sharedBalance -= period;
            if (!verified && window != null) {
                window.add();
            }
        }
        result[i] = GRANTED;
        return true;
    }

    /**
     * Write one decision per input, in original positions. A null verification
     * vector treats everyone as open. The floor applies to eligible open requests
     * in this set, limited by remaining shared credit. One lottery entry per
     * request. Use nanoTime differences shorter than 2^63 ns and a common clock
     * with the key ledger. A failing dependency may leave partial grants in result.
     */
    public int admit(long[] keys, boolean[] verified, byte[] result, int count, long now) {
        return admit(keys, verified, result, count, now, Integer.MAX_VALUE, Integer.MAX_VALUE, false);
    }

    // Internal cap for the survival planner. Never increase service balances.
    int admit(long[] keys, boolean[] verified, byte[] result, int count, long now,
              int limit, int openLimit, boolean shuffleVerified) {
        if (Thread.currentThread() != owner || active) {
            throw new IllegalStateException("requires exclusive owner");
        }
        Objects.checkFromIndexSize(0, count, order.length);
        Objects.checkFromIndexSize(0, count, keys.length);
        Objects.checkFromIndexSize(0, count, result.length);
        if (verified != null) {
            Objects.checkFromIndexSize(0, count, verified.length);
        }
        active = true;
        try {
            advance(now);
            Arrays.fill(result, 0, count, SERVICE_LIMIT);
            int p = Math.min(limit, (int) (protectedBalance / period));
            int s = Math.min(limit - p, (int) (sharedBalance / period));
            if (s + p == 0) {
                return 0;
            }
            int end = 0, tail = count;
            for (int i = 0; i < count; i++) {
                if (verified != null && verified[i]) {
                    order[end++] = i;
                } else {
                    order[--tail] = i;
                }
            }
            if (shuffleVerified) {
                for (int i = end - 1; i > 0; i--) {
                    int j = random.nextInt(i + 1);
                    int element = order[i];
                    order[i] = order[j];
                    order[j] = element;
                }
            }
            int available = window == null ? openLimit : Math.min(openLimit, window.remaining());
            int first = p + s - Math.min(s, Math.min(floor, available));
            int cursor = 0, grants = 0;
            while (cursor < end && grants < first) {
                if (grant(keys, result, order[cursor++], true)) {
                    grants++;
                }
            }
            // Lazy Fisher-Yates. Only draw positions that could consume shared credit.
            while (grants < p + s && tail < count && available > 0 && sharedBalance >= period) {
                int j = tail + random.nextInt(count - tail);
                int i = order[j];
                order[j] = order[tail++];
                if (grant(keys, result, i, false)) {
                    available--;
                    grants++;
                }
            }
            while (cursor < end && grants < p + s) {
                if (grant(keys, result, order[cursor++], true)) {
                    grants++;
                }
            }
            return grants;
        } finally {
            active = false;
        }
    }
}
