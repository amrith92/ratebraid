package io.ratebraid.core;

import java.util.concurrent.ThreadLocalRandom;

import static io.ratebraid.core.LifecycleExactTier.less;

/**
 * Single-permit FIFO with four packed tag words per 16-slot block.
 * Scans at most 32 tag words. The 48-bit deadline uses two unsigned parts
 * in parallel arrays and is read only on a match, expiry check or translation.
 * Round only toward a later deadline. The maximum excess is strictly
 * below 1/256 nano-permit. Aligned rates retain exact timestamps.
 * All owner operations run under the stripe lock.
 */
final class IndexedOverflow extends SpillQueue {
    private static final int LANES = 16;
    private static final int BUCKETS = 32;
    static final int QUANTUM = 3_906_250;
    private final Arena arena;
    // 32 (head << 8 | size) headers, then eight physical block IDs per bucket.
    private final char[] directory = new char[BUCKETS * 9];
    private final long salt = ThreadLocalRandom.current().nextLong();
    private long origin;
    private int cursor;

    static final class Arena extends Pool {
        private final long[] tags;
        private final int[] high;
        private final char[] low;
        final boolean direct;
        private volatile int first = 1;

        Arena(int slots, boolean direct) {
            validate(slots);
            this.direct = direct;
            tags = new long[slots / 4];
            high = new int[slots];
            low = new char[slots];
            for (int i = 1; i < slots / LANES; i++) {
                high[(i - 1) * LANES] = i + 1;
            }
        }

        static void validate(int slots) {
            if (slots < LANES || slots % LANES != 0 || slots / LANES > Character.MAX_VALUE) {
                throw new IllegalArgumentException("indexed overflow needs 1..65535 whole blocks of 16");
            }
        }

        @Override
        IndexedOverflow stripe() {
            return new IndexedOverflow(this);
        }

        private synchronized int borrow() {
            int id = first;
            if (id != 0) {
                first = high[(id - 1) * LANES];
            }
            return id;
        }

        private synchronized void release(char[] dir, int bucket, int head, int count) {
            for (int j = 0; j < count; j++) {
                int at = address(bucket, head + j);
                int id = dir[at];
                dir[at] = 0;
                high[(id - 1) * LANES] = first;
                first = id;
            }
        }
    }

    private IndexedOverflow(Arena arena) {
        this.arena = arena;
    }

    private static int address(int bucket, int block) {
        return BUCKETS + 8 * bucket + (block & 7);
    }

    private int base(int bucket, int block) {
        return (directory[address(bucket, block)] - 1) * LANES;
    }

    @Override
    int fingerprint(long key) {
        long hash = PrimitiveHotCache.mix(key ^ salt);
        // Zero marks a vacant lane. Merging two tags only delays admission.
        int code = (int) hash;
        return (char) code == 0 ? code | 1 : code;
    }

    @Override
    int lookup(int code) {
        int b = (code >>> 16) & (BUCKETS - 1);
        int header = directory[b];
        int head = header >>> 8;
        int n = header & 255;
        long pattern = (char) code * 0x0001000100010001L;
        long[] tags = arena.tags;
        for (int block = (n - 1) >> 4; block >= 0; block--) {
            int at = base(b, head + block) >>> 2;
            long w0 = BlockOverflow.matches(tags[at] ^ pattern);
            long w1 = BlockOverflow.matches(tags[at + 1] ^ pattern);
            long w2 = BlockOverflow.matches(tags[at + 2] ^ pattern);
            long w3 = BlockOverflow.matches(tags[at + 3] ^ pattern);
            if ((w0 | w1 | w2 | w3) != 0) {
                int word = w3 != 0 ? 3 : w2 != 0 ? 2 : w1 != 0 ? 1 : 0;
                long mask = word == 3 ? w3 : word == 2 ? w2 : word == 1 ? w1 : w0;
                return (at + word + 1) * 4 - (Long.numberOfLeadingZeros(mask) >>> 4);
            }
        }
        return 0;
    }

    private long ticks(int slot) {
        return (Integer.toUnsignedLong(arena.high[slot]) << 16) | arena.low[slot];
    }

    private void store(int slot, long ticks) {
        arena.high[slot] = (int) (ticks >>> 16);
        arena.low[slot] = (char) ticks;
    }

    @Override
    long deadline(int index) {
        return origin + (ticks(index - 1) >>> 8);
    }

    @Override
    int residue(int index) {
        return (arena.low[index - 1] & 255) * QUANTUM;
    }

    private boolean expired(int first, int n, long now, long part) {
        int last = first + Math.min(n, LANES);
        return !less(now, part, deadline(last), residue(last));
    }

    @Override
    boolean append(int code, long deadline, int residue, long now, long part) {
        // The virtual clock is bounded by FixedPointQuota.MAX plus a grant.
        // Carry before checking the 40-bit range, including at an origin slide.
        int fraction = (residue + QUANTUM - 1) / QUANTUM;
        deadline += fraction >>> 8;
        if (deadline < now || deadline - now >= (1L << 40)) {
            return false;
        }
        if (deadline - origin >= (1L << 40)) {
            translate(now);
            origin = now;
        }
        int b = (code >>> 16) & (BUCKETS - 1);
        int head = directory[b] >>> 8;
        int n = directory[b] & 255;
        if (n % LANES == 0) {
            int id;
            if (n > 0 && expired(base(b, head), n, now, part)) {
                int old = address(b, head);
                id = directory[old];
                directory[old] = 0;
                head = (head + 1) & 7;
                n -= LANES;
            } else {
                if (n == 8 * LANES || arena.first == 0) {
                    return false;
                }
                id = arena.borrow();
                if (id == 0) {
                    return false;
                }
            }
            int tags = (id - 1) * 4;
            java.util.Arrays.fill(arena.tags, tags, tags + 4, 0L);
            directory[address(b, head + n / LANES)] = (char) id;
        }
        int at = base(b, head + n / LANES) + n % LANES;
        store(at, ((deadline - origin) << 8) | (fraction & 255));
        arena.tags[at >>> 2] |= (long) (char) code << ((at & 3) * 16);
        directory[b] = (char) ((head << 8) | (n + 1));
        return true;
    }

    @Override
    void sweep(long now, long part) {
        int b = cursor++ & (BUCKETS - 1);
        int head = directory[b] >>> 8;
        int n = directory[b] & 255;
        int count = 0;
        while (n > 0 && expired(base(b, head + count), n, now, part)) {
            count++;
            n = Math.max(0, n - LANES);
        }
        if (count > 0) {
            directory[b] = (char) ((((head + count) & 7) << 8) | n);
            arena.release(directory, b, head, count);
        }
    }

    private void translate(long now) {
        // Clamp before scaling to handle an arbitrarily long idle interval.
        long shift = Math.min(now - origin, 1L << 40) << 8;
        for (int b = 0; b < BUCKETS; b++) {
            int head = directory[b] >>> 8;
            int n = directory[b] & 255;
            for (int j = 0; j < n; j += LANES) {
                int at = base(b, head + j / LANES);
                int end = at + Math.min(n - j, LANES);
                for (int i = at; i < end; i++) {
                    store(i, Math.max(0L, ticks(i) - shift));
                }
            }
        }
    }

    @Override
    void rebase(long now) {
        translate(now);
        origin = 0;
    }
}
