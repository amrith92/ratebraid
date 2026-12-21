package io.ratebraid.core;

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
    private long version;
    private final long firstSalt = ThreadLocalRandom.current().nextLong();
    private final long secondSalt = ThreadLocalRandom.current().nextLong();

    LifecycleExactTier(int capacity, boolean fractional) {
        keys = new long[capacity];
        deadlines = new long[capacity];
        residues = fractional ? new int[capacity] : null;
        sets = (capacity - 1) / 4 + 1;
        setMask = Integer.bitCount(sets) == 1 ? sets - 1 : -1;
    }

    private int start(long key, long salt) {
        long hash = PrimitiveHotCache.mix(key ^ salt);
        // Range reduction without integer division for non-power-of-two tiers.
        return (setMask >= 0 ? (int) hash & setMask : (int) (((hash & 0xffffffffL) * sets) >>> 32)) * 4;
    }

    long starts(long key) {
        return ((long) start(key, firstSalt) << 32) | (start(key, secondSalt) & 0xffffffffL);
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
        int a = (int) (starts >>> 32);
        int b = (int) starts;
        int slot = findSet(key, a, now, remainder);
        return slot >= 0 || a == b ? slot : findSet(key, b, now, remainder);
    }

    private int findSet(long key, int start, long now, long remainder) {
        for (int i = start; i < Math.min(start + 4, keys.length); i++) {
            if (keys[i] == key && live(i, now, remainder)) {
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
        for (int i = a; i < Math.min(a + 4, keys.length); i++) {
            if (!live(i, now, remainder)) {
                return i;
            }
            if (less(deadline(i), residue(i), deadline(victim), residue(victim))) {
                victim = i;
            }
        }
        if (b != a) {
            for (int i = b; i < Math.min(b + 4, keys.length); i++) {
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
        for (int i = alternate; i < Math.min(alternate + 4, keys.length); i++) {
            if (!live(i, now, remainder)) {
                put(i, victimKey, deadline(slot), residue(slot));
                return true;
            }
        }
        return false;
    }

    long key(int slot) {
        return keys[slot];
    }

    long deadline(int slot) {
        return deadlines[slot];
    }

    int residue(int slot) {
        return residues == null ? 0 : residues[slot];
    }

    void put(int slot, long key, long deadline, int residue) {
        version++;
        keys[slot] = key;
        deadlines[slot] = deadline;
        if (residues != null) {
            residues[slot] = residue;
        }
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
    }
}
