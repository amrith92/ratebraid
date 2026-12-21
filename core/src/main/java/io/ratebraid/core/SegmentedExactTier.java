package io.ratebraid.core;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Packed owner-local prefix of borrowed pages. Links encode logical slot + 1
 * (zero terminates a chain). Only the owning ledger lock may follow a link.
 * A bounded chain that cannot grow sends the incoming debit to local overflow.
 */
final class SegmentedExactTier {
    private static final int MAX_CHAIN = 32;
    private final SharedExactMemory pool;
    private final int[] pages;
    private final char[] heads;
    private final long salt = ThreadLocalRandom.current().nextLong();
    private final int capacity;
    private final SharedExactMemory.PageBudget budget;
    private long earliest = Long.MAX_VALUE;
    private int size;
    private int cursor;

    SegmentedExactTier(SharedExactMemory pool, int[] pages, int capacity, SharedExactMemory.PageBudget budget) {
        this.budget = budget;
        this.pool = pool;
        this.pages = pages;
        this.capacity = capacity;
        if (capacity > Character.MAX_VALUE) {
            throw new IllegalArgumentException("segmented capacity exceeds 65535 per stripe");
        }
        heads = new char[Integer.highestOneBit(Math.max(1, capacity / (budget == null ? 8 : 4)))];
    }

    boolean underPressure() {
        return pool.exhausted() || budget != null && budget.exhausted();
    }

    // A lower bound is sufficient. Never skip at equality, where a
    // fractional residue decides expiry. A stale low value only costs work.
    void written(long deadline) {
        earliest = Math.min(earliest, deadline);
    }

    void rebase(long now) {
        earliest = Math.max(0L, earliest - now);
    }

    private int bucket(long key) {
        return (int) PrimitiveHotCache.mix(key ^ salt) & (heads.length - 1);
    }

    private int address(int slot) {
        return pages[slot >>> pool.pageShift] + (slot & pool.pageMask);
    }

    // Return the index even for an expired match. A miss encodes the
    // traversed chain length as its bitwise complement (-1 through -33).
    int lookup(long key) {
        int length = 0;
        int link = heads[bucket(key)];
        while (link != 0) {
            int at = address(link - 1);
            if (pool.keys[at] == key) {
                return link - 1;
            }
            link = pool.links[at];
            length++;
        }
        return ~length;
    }

    /** Caller has rechecked the key under lock, including expired records. */
    boolean append(long key, long deadline, int residue, long now, long remainder, int length) {
        if (size == capacity || (size & pool.pageMask) == 0 && underPressure()) {
            int before = size;
            sweep(now, remainder, Math.min(4, pool.pageSlots));
            // Deletion can only shorten chains. Recount a previously full
            // chain if compaction might now allow an insertion.
            if (length == MAX_CHAIN && size < before) {
                length = ~lookup(key);
            }
        }
        if (size == capacity || length >= MAX_CHAIN) {
            return false;
        }
        int hash = bucket(key);
        if ((size & pool.pageMask) == 0) {
            if (underPressure()) {
                return false;
            }
            int base = pool.borrow(budget);
            if (base < 0) {
                return false;
            }
            pages[size >>> pool.pageShift] = base;
        }
        int at = address(size);
        written(deadline);
        pool.keys[at] = key;
        pool.deadlines[at] = deadline;
        pool.residues[at] = residue;
        pool.links[at] = heads[hash];
        heads[hash] = (char) ++size;
        return true;
    }

    private void replaceLink(int slot, int at, char replacement) {
        int hash = bucket(pool.keys[at]);
        int link = heads[hash];
        if (link == slot + 1) {
            heads[hash] = replacement;
            return;
        }
        while (link != 0) {
            int prev = address(link - 1);
            if (pool.links[prev] == slot + 1) {
                pool.links[prev] = replacement;
                return;
            }
            link = pool.links[prev];
        }
        throw new IllegalStateException("unindexed exact record");
    }

    private boolean removeExpired(int slot, int at) {
        replaceLink(slot, at, pool.links[at]);
        int last = size - 1;
        int tail = address(last);
        if (slot != last) {
            // Unlink first. The tail may be the predecessor of the hole, or vice versa.
            replaceLink(last, tail, (char) (slot + 1));
            pool.keys[at] = pool.keys[tail];
            pool.deadlines[at] = pool.deadlines[tail];
            pool.residues[at] = pool.residues[tail];
            pool.links[at] = pool.links[tail];
        }
        size = last;
        if (last == 0) {
            earliest = Long.MAX_VALUE;
        }
        if ((last & pool.pageMask) == 0) {
            pages[last >>> pool.pageShift] = -1;
            pool.release(tail, budget);
            return true;
        }
        pool.keys[tail] = 0;
        pool.deadlines[tail] = 0;
        pool.residues[tail] = 0;
        pool.links[tail] = 0;
        return false;
    }

    /** Descend through the prefix, visiting at most one page worth of records. */
    boolean sweep(long now, long remainder, int checks) {
        if (now < earliest) {
            return false;
        }
        for (int i = 0; i < checks && size != 0; i++) {
            if (cursor == 0 || cursor > size) {
                cursor = size;
            }
            int slot = --cursor;
            int at = address(slot);
            if (!LifecycleExactTier.less(now, remainder, pool.deadlines[at], pool.residues[at])
                    && removeExpired(slot, at)) {
                return true;
            }
        }
        return false;
    }
}
