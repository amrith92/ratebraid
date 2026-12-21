package io.ratebraid.core;

import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Bounded exact-first virtual deadlines. Two independently salted sets of
 * up to four slots, no tombstones or allocation after construction.
 * Owned by the enclosing PermitLedger lock. A logically expired slot is
 * reusable without any eager sweep. Live replacement requires the caller to
 * publish the displaced deadline to overflow BEFORE overwriting its slot.
 */
final class LifecycleExactTier {
    private final long[] keys;
    private final long[] deadlines;
    private final int[] residues;
    private final int sets;
    private final int setMask;
    private final SharedExactMemory pool;
    private final int[] pages;
    private final int logicalSize;
    private final int sharedSets;
    private final SegmentedExactTier segments;
    private int reclaimCursor;
    private long version;
    private final long firstSalt = ThreadLocalRandom.current().nextLong();
    private final long secondSalt = ThreadLocalRandom.current().nextLong();

    LifecycleExactTier(int capacity, boolean fractional) {
        this(capacity, fractional, null, capacity);
    }

    LifecycleExactTier(int capacity, boolean fractional, SharedExactMemory pool, int reserve) {
        this(capacity, fractional, pool, reserve, null);
    }

    LifecycleExactTier(int capacity, boolean fractional, SharedExactMemory pool, int reserve,
                       SharedExactMemory.PageBudget budget) {
        this.pool = pool;
        if (pool != null && (reserve < 4 || reserve % 4 != 0 || capacity < 4)) {
            throw new IllegalArgumentException("invalid shared exact geometry");
        }
        int local = pool == null ? capacity : reserve;
        keys = new long[local];
        deadlines = new long[local];
        residues = fractional ? new int[local] : null;
        sets = (local - 1) / 4 + 1;
        setMask = Integer.bitCount(sets) == 1 ? sets - 1 : -1;
        sharedSets = pool == null ? 0 : (capacity - 1) / 4 + 1;
        logicalSize = Math.addExact(local, Math.multiplyExact(sharedSets, 4));
        pages = pool == null ? null : new int[(sharedSets - 1) / (pool.pageSlots / 4) + 1];
        segments = pool == null || pool.links == null ? null
                : new SegmentedExactTier(pool, pages, capacity, budget);
        if (pages != null) {
            Arrays.fill(pages, -1);
        }
    }

    private int start(long key, long salt) {
        long hash = PrimitiveHotCache.mix(key ^ salt);
        // Range reduction without integer division for non-power-of-two tiers.
        return (setMask >= 0 ? (int) hash & setMask : (int) (((hash & 0xffffffffL) * sets) >>> 32)) * 4;
    }

    long starts(long key) {
        int second;
        if (pages == null || segments != null) {
            second = start(key, secondSalt);
        } else {
            long hash = PrimitiveHotCache.mix(key ^ secondSalt);
            second = keys.length + (int) (((hash & 0xffffffffL) * sharedSets) >>> 32) * 4;
        }
        return ((long) start(key, firstSalt) << 32) | (second & 0xffffffffL);
    }

    long version() {
        return version;
    }

    static boolean less(long a, long ar, long b, long br) {
        return a < b || a == b && ar < br;
    }

    boolean live(int slot, long now, long remainder) {
        return less(now, remainder, deadline(slot), residue(slot));
    }

    int find(long key, long now, long remainder) {
        return find(key, starts(key), now, remainder);
    }

    int find(long key, long starts, long now, long remainder) {
        int position = locate(key, starts, now, remainder);
        return position >= 0 && (position < keys.length || live(position, now, remainder)) ? position : -1;
    }

    // Caller holds the stripe through prepare and commit. Retain the
    // position of a recovered shared record for replacement only.
    int locate(long key, long starts, long now, long remainder) {
        int a = (int) (starts >>> 32);
        int b = (int) starts;
        int slot = findSet(key, a, now, remainder);
        if (slot < 0 && a != b) {
            slot = findSet(key, b, now, remainder);
        }
        if (slot < 0 && segments != null) {
            int index = segments.lookup(key);
            return index >= 0 ? keys.length + index : index;
        }
        return slot;
    }

    boolean segmented() {
        return segments != null;
    }

    boolean commitSegmented(long key, long starts, long next, int residue, long now, long remainder) {
        return commitPrepared(key, starts, next, residue, now, remainder, version,
                locate(key, starts, now, remainder));
    }

    boolean commitPrepared(long key, long starts, long next, int residue, long now, long remainder,
                           long preparedVersion, int position) {
        // Earlier targets may have moved the tail, changed a chain or
        // refreshed an expired key. Reuse is limited to this transaction.
        if (preparedVersion != version) {
            position = locate(key, starts, now, remainder);
        }
        if (position >= 0) {
            return put(position, key, next, residue);
        }
        int a = (int) (starts >>> 32);
        int b = (int) starts;
        int free = recovered(a, now, remainder);
        if (free < 0 && a != b) {
            free = recovered(b, now, remainder);
        }
        if (free >= 0) {
            return put(free, key, next, residue);
        }
        // A failed append can still compact the prefix.
        version++;
        return segments.append(key, next, residue, now, remainder, ~position);
    }

    // Segmented private reserves consist entirely of full four-way sets.
    private int recovered(int start, long now, long remainder) {
        for (int slot = start; slot < start + 4; slot++) {
            long deadline = deadlines[slot];
            if (deadline < now || deadline == now && (residues == null || residues[slot] <= remainder)) {
                return slot;
            }
        }
        return -1;
    }

    int liveSharedSlots(long now, long remainder) {
        int live = 0;
        for (int base : pages) {
            if (base >= 0) {
                for (int i = base; i < base + pool.pageSlots; i++) {
                    if (less(now, remainder, pool.deadlines[i], pool.residues[i])) {
                        live++;
                    }
                }
            }
        }
        return live;
    }

    private int findSet(long key, int start, long now, long remainder) {
        for (int i = start; i < Math.min(start + 4, logicalSize); i++) {
            if (key(i) == key && live(i, now, remainder)) {
                return i;
            }
        }
        return -1;
    }

    /** Existing live key first, then a recovered slot, then earliest deadline. */
    int select(long key, long starts, long now, long remainder) {
        int existing = find(key, starts, now, remainder);
        return existing >= 0 ? existing : selectAbsent(starts, now, remainder);
    }

    /** Only for an unchanged prepared-miss snapshot, or after a fresh miss. */
    int selectAbsent(long starts, long now, long remainder) {
        int a = (int) (starts >>> 32);
        int b = (int) starts;
        int victim = a;
        for (int i = a; i < Math.min(a + 4, logicalSize); i++) {
            if (!live(i, now, remainder)) {
                return i;
            }
            if (less(deadline(i), residue(i), deadline(victim), residue(victim))) {
                victim = i;
            }
        }
        if (b != a) {
            for (int i = b; i < Math.min(b + 4, logicalSize); i++) {
                if (!live(i, now, remainder)) {
                    return i;
                }
                if (less(deadline(i), residue(i), deadline(victim), residue(victim))) {
                    victim = i;
                }
            }
        }
        return victim;
    }

    /**
     * Relocate the selected live victim into an expired slot in its other set.
     * No recursive displacement, no spill, no extra persistent state.
     * The caller overwrites the source before releasing its enclosing lock.
     */
    boolean relocateVictim(int slot, long now, long remainder) {
        long victimKey = key(slot);
        long choices = starts(victimKey);
        int a = (int) (choices >>> 32);
        int b = (int) choices;
        int source = slot & ~3;
        int alternate = source == a ? b : a;
        if (alternate == source) {
            return false;
        }
        for (int i = alternate; i < Math.min(alternate + 4, logicalSize); i++) {
            if (!live(i, now, remainder)) {
                return put(i, victimKey, deadline(slot), residue(slot));
            }
        }
        return false;
    }

    private int physical(int slot) {
        int offset = slot - keys.length;
        int page = pages[offset >>> pool.pageShift];
        return page < 0 ? -1 : page + (offset & pool.pageMask);
    }

    long key(int slot) {
        if (slot < keys.length) {
            return keys[slot];
        }
        int address = physical(slot);
        return address < 0 ? 0L : pool.keys[address];
    }

    long deadline(int slot) {
        if (slot < keys.length) {
            return deadlines[slot];
        }
        int address = physical(slot);
        return address < 0 ? 0L : pool.deadlines[address];
    }

    int residue(int slot) {
        if (slot < keys.length) {
            return residues == null ? 0 : residues[slot];
        }
        int address = physical(slot);
        return address < 0 ? 0 : pool.residues[address];
    }

    /** Returns false only if a new shared page could not be borrowed. */
    boolean put(int slot, long key, long deadline, int residue) {
        if (slot < keys.length) {
            keys[slot] = key;
            deadlines[slot] = deadline;
            if (residues != null) {
                residues[slot] = residue;
            }
        } else {
            int offset = slot - keys.length;
            int page = offset >>> pool.pageShift;
            if (pages[page] < 0) {
                int base = pool.borrow();
                if (base < 0) {
                    return false;
                }
                pages[page] = base;
            }
            int address = pages[page] + (offset & pool.pageMask);
            if (segments != null) {
                segments.written(deadline);
            }
            pool.keys[address] = key;
            pool.deadlines[address] = deadline;
            pool.residues[address] = residue;
        }
        version++;
        return true;
    }

    /** One logical page per check, at most 64 comparisons. Called under owner lock. */
    boolean reclaimOne(long now, long remainder) {
        if (segments != null) {
            version++;
            return segments.sweep(now, remainder, pool.pageSlots);
        }
        if (pages == null) {
            return false;
        }
        int page = reclaimCursor;
        reclaimCursor = (page + 1) % pages.length;
        int base = pages[page];
        if (base < 0) {
            return false;
        }
        for (int i = base; i < base + pool.pageSlots; i++) {
            if (less(now, remainder, pool.deadlines[i], pool.residues[i])) {
                return false;
            }
        }
        // Remove the logical address before returning cleared storage.
        pages[page] = -1;
        version++;
        pool.release(base);
        return true;
    }

    boolean underPressure() {
        return segments != null ? segments.underPressure() : pool != null && pool.exhausted();
    }

    /** Translate both representations by the same virtual-clock origin. */
    void rebase(long now) {
        version++;
        if (segments != null) {
            segments.rebase(now);
        }
        for (int i = 0; i < deadlines.length; i++) {
            if (deadlines[i] < now && residues != null) {
                residues[i] = 0;
            }
            deadlines[i] = Math.max(0L, deadlines[i] - now);
        }
        if (pages != null) {
            for (int base : pages) {
                if (base >= 0) {
                    for (int i = base; i < base + pool.pageSlots; i++) {
                        if (pool.deadlines[i] < now) {
                            pool.residues[i] = 0;
                        }
                        pool.deadlines[i] = Math.max(0L, pool.deadlines[i] - now);
                    }
                }
            }
        }
    }
}
