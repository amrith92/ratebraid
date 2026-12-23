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
        segments = pool == null || pool.links == null ? null : new SegmentedExactTier(pool, pages, capacity);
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
        return Math.max(-1, prepareSlot(key, starts, now, remainder));
    }

    // An expired shared record has no live debt but still owns a chain link.
    // Distinguish it from absence so commit can refresh it in place.
    private static final int EXPIRED_SHARED = -2;

    int prepareSlot(long key, long starts, long now, long remainder) {
        int a = (int) (starts >>> 32);
        int b = (int) starts;
        int slot = findSet(key, a, now, remainder);
        if (slot < 0 && a != b) {
            slot = findSet(key, b, now, remainder);
        }
        if (slot < 0 && segments != null) {
            int index = segments.lookup(key);
            if (index >= 0) {
                return live(keys.length + index, now, remainder) ? keys.length + index : EXPIRED_SHARED;
            }
        }
        return slot;
    }

    boolean segmented() {
        return segments != null;
    }

    // Caller has established a miss. Earlier writes in this batch
    // may have consumed free slots, so test expiry again under the lock.
    boolean insertPrivate(long key, long starts, long next, int residue, long now, long remainder) {
        int a = (int) (starts >>> 32);
        int b = (int) starts;
        for (int pass = 0; pass < (a == b ? 1 : 2); pass++) {
            int start = pass == 0 ? a : b;
            for (int i = start; i < start + 4; i++) {
                if (!less(now, remainder, deadlines[i], residues == null ? 0 : residues[i])) {
                    return put(i, key, next, residue);
                }
            }
        }
        return false;
    }

    // Prepare and commit share a stripe lock and the same joined time. A sibling
    // commit can change the packed prefix. Fall back on any such change or on
    // expired shared matches, which still need their existing link refreshed.
    boolean commitPrepared(long key, long starts, long next, int residue, long now, long remainder,
                           int slot, long preparedVersion) {
        if (preparedVersion != version || slot == EXPIRED_SHARED) {
            return commitSegmented(key, starts, next, residue, now, remainder);
        }
        if (slot >= 0) {
            return put(slot, key, next, residue);
        }
        return insertAbsent(key, starts, next, residue, now, remainder);
    }

    /** Full re-resolution under the owner lock, including expired shared matches. */
    boolean commitSegmented(long key, long starts, long next, int residue, long now, long remainder) {
        int a = (int) (starts >>> 32);
        int b = (int) starts;
        int slot = findSet(key, a, now, remainder);
        if (slot < 0 && a != b) {
            slot = findSet(key, b, now, remainder);
        }
        if (slot >= 0) {
            return put(slot, key, next, residue);
        }
        int index = segments.lookup(key);
        if (index >= 0) {
            return put(keys.length + index, key, next, residue);
        }
        return insertAbsent(key, starts, next, residue, now, remainder);
    }

    private boolean insertAbsent(long key, long starts, long next, int residue, long now, long remainder) {
        // Shared placement never evicts a live private victim. Check for the
        // first reusable slot in the same order without ranking live deadlines.
        if (insertPrivate(key, starts, next, residue, now, remainder)) {
            return true;
        }
        // Even an unsuccessful append may sweep and move the last record.
        version++;
        return segments.append(key, next, residue, now, remainder);
    }

    int liveSharedSlots(long now, long remainder) {
        if (pages == null) {
            return 0;
        }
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
        return pool != null && pool.exhausted();
    }

    /** Translate both representations by the same virtual-clock origin. */
    void rebase(long now) {
        version++;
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
