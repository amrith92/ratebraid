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
        return (setMask >= 0 ? (int) hash & setMask : Math.floorMod(hash, sets)) * 4;
    }

    static boolean less(long a, long ar, long b, long br) {
        return a < b || a == b && ar < br;
    }

    boolean live(int slot, long now, long remainder) {
        return less(now, remainder, deadline(slot), residue(slot));
    }

    int find(long key, long now, long remainder) {
        int a = start(key, firstSalt), b = start(key, secondSalt);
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
    int select(long key, long now, long remainder) {
        int a = start(key, firstSalt), b = start(key, secondSalt);
        int existing = findSet(key, a, now, remainder);
        if (existing < 0 && b != a) {
            existing = findSet(key, b, now, remainder);
        }
        if (existing >= 0) {
            return existing;
        }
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
        keys[slot] = key;
        deadlines[slot] = deadline;
        if (residues != null) {
            residues[slot] = residue;
        }
    }

    /** Translate both representations by the same virtual-clock origin. */
    void rebase(long now) {
        for (int i = 0; i < deadlines.length; i++) {
            if (deadlines[i] < now && residues != null) {
                residues[i] = 0;
            }
            deadlines[i] = Math.max(0L, deadlines[i] - now);
        }
    }
}
