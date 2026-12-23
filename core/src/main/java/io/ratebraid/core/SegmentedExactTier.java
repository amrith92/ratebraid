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
    private int size;
    private int cursor;

    SegmentedExactTier(SharedExactMemory pool, int[] pages, int capacity) {
        this.pool = pool;
        this.pages = pages;
        this.capacity = capacity;
        if (capacity > Character.MAX_VALUE) {
            throw new IllegalArgumentException("segmented capacity exceeds 65535 per stripe");
        }
        heads = new char[Integer.highestOneBit(Math.max(1, capacity / 8))];
    }

    private int bucket(long key) {
        return (int) PrimitiveHotCache.mix(key ^ salt) & (heads.length - 1);
    }

    private int address(int slot) {
        return pages[slot >>> pool.pageShift] + (slot & pool.pageMask);
    }

    // An expired match can be refreshed in place, but never supplies credit.
    int lookup(long key) {
        int link = heads[bucket(key)];
        while (link != 0) {
            int at = address(link - 1);
            if (pool.keys[at] == key) {
                return link - 1;
            }
            link = pool.links[at];
        }
        return -1;
    }

    /** Caller has rechecked the key under lock, including expired records. */
    boolean append(long key, long deadline, int residue, long now, long remainder) {
        if (size == capacity || (size & pool.pageMask) == 0 && pool.exhausted()) {
            sweep(now, remainder, Math.min(4, pool.pageSlots));
        }
        // Recheck after sweeping. A partial page remains writable even if
        // the pool is empty. Only borrow() can transfer an available page.
        if (size == capacity || ((size & pool.pageMask) == 0 && pool.exhausted())) {
            return false;
        }
        int hash = bucket(key);
        int length = 0;
        for (int link = heads[hash]; link != 0; link = pool.links[address(link - 1)]) {
            if (++length == MAX_CHAIN) {
                return false;
            }
        }
        if ((size & pool.pageMask) == 0) {
            int base = pool.borrow();
            if (base < 0) {
                return false;
            }
            pages[size >>> pool.pageShift] = base;
        }
        int at = address(size);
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
        if ((last & pool.pageMask) == 0) {
            pages[last >>> pool.pageShift] = -1;
            pool.release(tail);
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
