package io.ratebraid.core;

import java.util.concurrent.ThreadLocalRandom;

import static io.ratebraid.core.LifecycleExactTier.less;

/**
 * A stripe owns its chains under the ledger lock. Tags can cause denials,
 * never admissions. The last resort on a full chain or arena is the existing
 * rotating filter. Index zero terminates each list.
 */
final class FineOverflow {
    private static final int BUCKETS = 64;
    private static final int MAX_CHAIN = 32;
    private final Arena arena;
    private final char[] heads = new char[BUCKETS];
    private final long salt = ThreadLocalRandom.current().nextLong();
    private int cursor;

    FineOverflow(Arena arena) {
        this.arena = arena;
    }

    static final class Arena {
        private final long[] deadlines;
        private final int[] residues;
        private final char[] tags;
        private final char[] links;
        private volatile char free;

        Arena(int slots) {
            if (slots < 1 || slots > Character.MAX_VALUE) {
                throw new IllegalArgumentException("fine overflow needs 1..65535 slots");
            }
            deadlines = new long[slots + 1];
            residues = new int[slots + 1];
            tags = new char[slots + 1];
            links = new char[slots + 1];
            for (int i = 1; i < slots; i++) {
                links[i] = (char) (i + 1);
            }
            free = 1;
        }

        private synchronized char borrow() {
            char index = free;
            if (index != 0) {
                free = links[index];
            }
            return index;
        }

        private synchronized void release(char index) {
            tags[index] = 0;
            deadlines[index] = 0;
            residues[index] = 0;
            links[index] = free;
            free = index;
        }
    }

    private static int bucket(long hash) {
        return (int) (hash >>> 32) & (BUCKETS - 1);
    }

    // Each chain contains at most one entry per tag. All matches are
    // checked alongside the fallback filter, including after a failed insert.
    int find(long key) {
        long hash = PrimitiveHotCache.mix(key ^ salt);
        for (char i = heads[bucket(hash)]; i != 0; i = arena.links[i]) {
            if (arena.tags[i] == (char) hash) {
                return i;
            }
        }
        return 0;
    }

    long deadline(int index) {
        return arena.deadlines[index];
    }

    int residue(int index) {
        return arena.residues[index];
    }

    boolean store(long key, long deadline, int residue, long now, long part) {
        long hash = PrimitiveHotCache.mix(key ^ salt);
        int b = bucket(hash);
        char slot = 0;
        int length = 0;
        for (char i = heads[b]; i != 0; i = arena.links[i]) {
            length++;
            if (arena.tags[i] == (char) hash) {
                // Two different keys in one atomic batch may have the same tag.
                // Their single-permit deadlines coincide. Keep the max anyway.
                if (!less(deadline(i), residue(i), deadline, residue)) {
                    return true;
                }
                slot = i;
                break;
            }
            if (!less(now, part, deadline(i), residue(i))) {
                slot = i;
            }
        }
        if (slot == 0) {
            if (length == MAX_CHAIN || arena.free == 0) {
                return false;
            }
            slot = arena.borrow();
            if (slot == 0) {
                return false;
            }
            arena.links[slot] = heads[b];
            heads[b] = slot;
        }
        arena.tags[slot] = (char) hash;
        arena.deadlines[slot] = deadline;
        arena.residues[slot] = residue;
        return true;
    }

    // One bounded chain. Unlink under the owner lock before publishing a slot.
    void sweep(long now, long part) {
        int b = cursor++ & (BUCKETS - 1);
        char before = 0;
        char i = heads[b];
        while (i != 0) {
            char next = arena.links[i];
            if (!less(now, part, deadline(i), residue(i))) {
                if (before == 0) {
                    heads[b] = next;
                } else {
                    arena.links[before] = next;
                }
                arena.release(i);
            } else {
                before = i;
            }
            i = next;
        }
    }

    void rebase(long origin) {
        for (char head : heads) {
            for (char i = head; i != 0; i = arena.links[i]) {
                if (deadline(i) < origin) {
                    arena.residues[i] = 0;
                }
                arena.deadlines[i] = Math.max(0, deadline(i) - origin);
            }
        }
    }
}
