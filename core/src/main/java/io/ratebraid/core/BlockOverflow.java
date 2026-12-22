package io.ratebraid.core;

import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;

import static io.ratebraid.core.LifecycleExactTier.less;

/**
 * Eight circular directories of eight independently addressable blocks.
 * Four adjacent metadata words hold sixteen fingerprints per block.
 * Only the newest block may be partially filled. All unused tags are zero.
 */
final class BlockOverflow extends SpillQueue {
    private static final int MASK = 7;
    private static final int LANES = 16;
    private static final long LOW = 0x7fff7fff7fff7fffL;
    private final Arena arena;
    // Eight (head << 8 | length) headers followed by eight block ids per bucket.
    private final char[] directory = new char[8 + 8 * 8];
    private final long salt = ThreadLocalRandom.current().nextLong();
    private int cursor;

    static final class Arena extends Pool {
        private final long[] tags;
        private final long[] deadlines;
        private final int[] residues;
        private volatile int free;

        Arena(int slots) {
            if (slots < LANES || slots > Character.MAX_VALUE || slots % LANES != 0) {
                throw new IllegalArgumentException("block overflow requires 16..65520 slots in whole blocks");
            }
            deadlines = new long[slots];
            residues = new int[slots];
            tags = new long[slots / 4];
            for (int id = 1; id < slots / LANES; id++) {
                tags[4 * (id - 1)] = id + 1;
            }
            free = 1;
        }

        @Override
        BlockOverflow stripe() {
            return new BlockOverflow(this);
        }

        private synchronized int borrow() {
            int id = free;
            if (id != 0) {
                free = (int) tags[4 * (id - 1)];
            }
            return id;
        }

        // Caller detached the prefix while holding its stripe lock.
        private synchronized void release(char[] dir, int b, int head, int count) {
            int first = free;
            for (int i = 0; i < count; i++) {
                int pos = address(b, head + i);
                int id = dir[pos];
                dir[pos] = 0;
                tags[4 * (id - 1)] = first;
                first = id;
            }
            free = first;
        }
    }

    BlockOverflow(Arena arena) {
        this.arena = arena;
    }

    @Override
    int fingerprint(long key) {
        long hash = PrimitiveHotCache.mix(key ^ salt);
        int tag = (char) hash;
        return ((int) (hash >>> 32) << 16) | (tag == 0 ? 1 : tag);
    }

    private static int address(int bucket, int index) {
        return 8 + 8 * bucket + (index & MASK);
    }

    private int base(int bucket, int index) {
        return LANES * (directory[address(bucket, index)] - 1);
    }

    // No carry escapes a lane. A high bit is set precisely for each zero XOR lane.
    static long matches(long x) {
        return ~(((x & LOW) + LOW) | x | LOW);
    }

    @Override
    int lookup(int code) {
        int bucket = (code >>> 16) & MASK;
        int header = directory[bucket];
        int head = header >>> 8;
        int size = header & 255;
        long pattern = (char) code * 0x0001000100010001L;
        long[] tags = arena.tags;
        for (int i = (size - 1) >> 4; i >= 0; i--) {
            int at = base(bucket, head + i) >>> 2;
            long a = matches(tags[at] ^ pattern);
            long b = matches(tags[at + 1] ^ pattern);
            long c = matches(tags[at + 2] ^ pattern);
            long d = matches(tags[at + 3] ^ pattern);
            if ((a | b | c | d) != 0) {
                int word = d != 0 ? 3 : c != 0 ? 2 : b != 0 ? 1 : 0;
                long mask = word == 3 ? d : word == 2 ? c : word == 1 ? b : a;
                // Return a one-based index of the newest matching deadline.
                return (at + word + 1) * 4 - (Long.numberOfLeadingZeros(mask) >>> 4);
            }
        }
        return 0;
    }

    @Override
    long deadline(int index) {
        return arena.deadlines[index - 1];
    }

    @Override
    int residue(int index) {
        return arena.residues[index - 1];
    }

    private boolean expired(int base, int count, long now, long part) {
        int last = base + Math.min(count, LANES) - 1;
        return !less(now, part, arena.deadlines[last], arena.residues[last]);
    }

    @Override
    boolean append(int code, long deadline, int residue, long now, long part) {
        int b = (code >>> 16) & MASK;
        int head = directory[b] >>> 8;
        int size = directory[b] & 255;
        int at;
        if ((size & 15) != 0) {
            at = base(b, head + size / LANES) + (size & 15);
        } else {
            int id;
            if (size > 0 && expired(base(b, head), size, now, part)) {
                int old = address(b, head);
                id = directory[old];
                directory[old] = 0;
                head = (head + 1) & MASK;
                size -= LANES;
            } else {
                if (size == 8 * LANES || arena.free == 0) {
                    return false;
                }
                id = arena.borrow();
                if (id == 0) {
                    return false;
                }
            }
            directory[address(b, head + size / LANES)] = (char) id;
            at = (id - 1) * LANES;
            Arrays.fill(arena.tags, at / 4, at / 4 + 4, 0L);
        }
        arena.deadlines[at] = deadline;
        arena.residues[at] = residue;
        arena.tags[at >>> 2] |= (long) (char) code << ((at & 3) * 16);
        directory[b] = (char) ((head << 8) | (size + 1));
        return true;
    }

    @Override
    void sweep(long now, long part) {
        int b = cursor++ & MASK;
        int head = directory[b] >>> 8;
        int size = directory[b] & 255;
        int count = 0;
        while (size > 0 && expired(base(b, head + count), size, now, part)) {
            count++;
            size = Math.max(0, size - LANES);
        }
        if (count != 0) {
            directory[b] = (char) ((((head + count) & MASK) << 8) | size);
            arena.release(directory, b, head, count);
        }
    }

    @Override
    void rebase(long origin) {
        for (int b = 0; b <= MASK; b++) {
            int head = directory[b] >>> 8;
            int size = directory[b] & 255;
            for (int offset = 0; offset < size; offset += LANES) {
                int first = base(b, head + offset / LANES);
                int end = first + Math.min(LANES, size - offset);
                for (int i = first; i < end; i++) {
                    if (arena.deadlines[i] < origin) {
                        arena.residues[i] = 0;
                    }
                    arena.deadlines[i] = Math.max(0, arena.deadlines[i] - origin);
                }
            }
        }
    }
}
