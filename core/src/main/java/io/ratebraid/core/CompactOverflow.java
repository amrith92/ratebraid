package io.ratebraid.core;

import java.util.concurrent.ThreadLocalRandom;

import static io.ratebraid.core.LifecycleExactTier.less;

/**
 * Single-permit FIFO. Each word contains a 16-bit tag and 48 exact owner-relative
 * ticks. One tick is 1/256 nano-permit. An unrepresentable record goes to the
 * rotating bank, never to an earlier rounded deadline. Access under the owner lock.
 */
final class CompactOverflow extends SpillQueue {
    private static final int LANES = 32;
    private static final int QUANTUM = 3_906_250;
    private static final long MASK = (1L << 48) - 1;
    private final Arena arena;
    // Eight (head << 10 | size) headers, then eight physical block IDs per bucket.
    private final char[] directory = new char[72];
    private final long salt = ThreadLocalRandom.current().nextLong();
    private long origin;
    private int cursor;

    static final class Arena extends Pool {
        private final long[] words;
        private int first = 1;

        Arena(int slots) {
            validate(slots);
            words = new long[slots];
            for (int i = 1; i < slots / LANES; i++) {
                words[(i - 1) * LANES] = i + 1;
            }
        }

        static void validate(int slots) {
            if (slots < LANES || slots % LANES != 0 || slots / LANES > Character.MAX_VALUE) {
                throw new IllegalArgumentException("compact overflow needs 1..65535 whole blocks of 32");
            }
        }

        @Override
        CompactOverflow stripe() {
            return new CompactOverflow(this);
        }

        private synchronized int borrow() {
            int id = first;
            if (id != 0) {
                first = (int) words[(id - 1) * LANES];
            }
            return id;
        }

        private synchronized void release(char[] dir, int bucket, int head, int count) {
            for (int j = 0; j < count; j++) {
                int at = address(bucket, head + j);
                int id = dir[at];
                dir[at] = 0;
                words[(id - 1) * LANES] = first;
                first = id;
            }
        }
    }

    private CompactOverflow(Arena arena) {
        this.arena = arena;
    }

    private static int address(int bucket, int block) {
        return 8 + 8 * bucket + (block & 7);
    }

    private int base(int bucket, int block) {
        return (directory[address(bucket, block)] - 1) * LANES;
    }

    @Override
    int fingerprint(long key) {
        long hash = PrimitiveHotCache.mix(key ^ salt);
        return (int) hash;
    }

    @Override
    int lookup(int code) {
        int b = (code >>> 16) & 7;
        int head = directory[b] >>> 10;
        int n = directory[b] & 1023;
        long tag = (long) (char) code << 48;
        // Never inspect the unoccupied suffix, even after a handoff.
        while (n > 0) {
            int block = (n - 1) / LANES;
            int at = base(b, head + block);
            for (int i = n - block * LANES - 1; i >= 0; i--) {
                if ((arena.words[at + i] & ~MASK) == tag) {
                    return at + i + 1;
                }
            }
            n = block * LANES;
        }
        return 0;
    }

    @Override
    long deadline(int index) {
        return origin + ((arena.words[index - 1] & MASK) >>> 8);
    }

    @Override
    int residue(int index) {
        return (int) (arena.words[index - 1] & 255) * QUANTUM;
    }

    private boolean expired(int first, int n, long now, long part) {
        int last = first + Math.min(n, LANES);
        return !less(now, part, deadline(last), residue(last));
    }

    @Override
    boolean append(int code, long deadline, int residue, long now, long part) {
        if (residue % QUANTUM != 0 || deadline < now || deadline - now >= (1L << 40)) {
            return false;
        }
        if (deadline - origin >= (1L << 40)) {
            translate(now);
            origin = now;
        }
        int b = (code >>> 16) & 7;
        int head = directory[b] >>> 10;
        int n = directory[b] & 1023;
        if (n % LANES == 0) {
            int id;
            if (n > 0 && expired(base(b, head), n, now, part)) {
                int old = address(b, head);
                id = directory[old];
                directory[old] = 0;
                head = (head + 1) & 7;
                n -= LANES;
            } else {
                if (n == 8 * LANES) {
                    return false;
                }
                id = arena.borrow();
                if (id == 0) {
                    return false;
                }
            }
            directory[address(b, head + n / LANES)] = (char) id;
        }
        int at = base(b, head + n / LANES) + n % LANES;
        arena.words[at] = ((long) code << 48) | ((deadline - origin) << 8) | (residue / QUANTUM);
        directory[b] = (char) ((head << 10) | (n + 1));
        return true;
    }

    @Override
    void sweep(long now, long part) {
        int b = cursor++ & 7;
        int head = directory[b] >>> 10;
        int n = directory[b] & 1023;
        int count = 0;
        while (n > 0 && expired(base(b, head + count), n, now, part)) {
            count++;
            n = Math.max(0, n - LANES);
        }
        if (count > 0) {
            directory[b] = (char) ((((head + count) & 7) << 10) | n);
            arena.release(directory, b, head, count);
        }
    }

    private void translate(long now) {
        // Clamp before scaling to handle an arbitrarily long idle interval.
        long shift = Math.min(now - origin, 1L << 40) << 8;
        for (int b = 0; b < 8; b++) {
            int head = directory[b] >>> 10;
            int n = directory[b] & 1023;
            for (int j = 0; j < n; j += LANES) {
                int at = base(b, head + j / LANES);
                int end = at + Math.min(n - j, LANES);
                for (int i = at; i < end; i++) {
                    long word = arena.words[i];
                    arena.words[i] = (word & ~MASK) | Math.max(0L, (word & MASK) - shift);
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
