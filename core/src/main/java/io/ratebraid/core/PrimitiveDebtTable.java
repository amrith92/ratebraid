package io.ratebraid.core;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Two independently salted sets, up to 32 slots per set. There is no probe chain to break when a
 * fully refilled entry is overwritten. The enclosing PermitLedger holds the stripe lock throughout
 * planning and commit.
 */
final class PrimitiveDebtTable {
    static final int FULL = Integer.MIN_VALUE;
    private static final int WAYS = 32;
    private final long[] keys;
    private final long[] deadlines;
    private final int[] fractions;
    private final byte[] used;
    private final long saltA = ThreadLocalRandom.current().nextLong();
    private final long saltB = ThreadLocalRandom.current().nextLong();
    long writes;
    long reclaims;

    PrimitiveDebtTable(int slots, boolean fractional) {
        keys = new long[slots];
        deadlines = new long[slots];
        fractions = fractional ? new int[slots] : null;
        used = new byte[1 + (slots - 1) / WAYS];
    }

    private int set(long key, long salt) {
        return Math.floorMod(PrimitiveHotCache.mix(key ^ salt), used.length);
    }

    private int find(long key, int set) {
        int base = set * WAYS;
        for (int offset = 0; offset < used[set]; offset++) {
            if (keys[base + offset] == key) {
                return base + offset;
            }
        }
        return -1;
    }

    boolean contains(long key) {
        return find(key, set(key, saltA)) >= 0 || find(key, set(key, saltB)) >= 0;
    }

    // A hit is nonnegative. A tentative insertion is the complement of
    // its slot. No state changes on a probe, including a rejected batch.
    int locate(long key, long now, long part) {
        int a = set(key, saltA);
        int hit = find(key, a);
        if (hit >= 0) {
            return hit;
        }
        int b = set(key, saltB);
        if (a != b) {
            hit = find(key, b);
            if (hit >= 0) {
                return hit;
            }
        }
        if (used[b] < used[a]) {
            int swap = a;
            a = b;
            b = swap;
        }
        int slot = available(a, now, part);
        if (slot == FULL) {
            return a == b ? FULL : available(b, now, part);
        }
        // Once both sets have filled, high-water marks cannot tell how
        // much live work remains. Compare reclaimable slots to avoid
        // concentrating churn in the first set.
        if (a != b && used[a] == WAYS && used[b] == WAYS) {
            int alternative = available(b, now, part);
            if (alternative != FULL
                    && freeAfter(~alternative, now, part) > freeAfter(~slot, now, part)) {
                return alternative;
            }
        }
        return slot;
    }

    private int freeAfter(int first, long now, long part) {
        int count = 0;
        int end = first - first % WAYS + WAYS;
        for (int i = first + 1; i < end; i++) {
            if (expired(i, now, part)) {
                count++;
            }
        }
        return count;
    }

    private int available(int set, long now, long part) {
        int base = set * WAYS;
        int count = used[set];
        if (count < WAYS && count < keys.length - base) {
            return ~(base + count);
        }
        for (int offset = 0; offset < count; offset++) {
            if (expired(base + offset, now, part)) {
                return ~(base + offset);
            }
        }
        return FULL;
    }

    long deadline(int i) {
        return deadlines[i];
    }

    int fraction(int i) {
        return fractions == null ? 0 : fractions[i];
    }

    private boolean expired(int i, long now, long part) {
        return deadlines[i] < now || (deadlines[i] == now && fraction(i) <= part);
    }

    boolean commit(int plan, long key, long next, int residue, long now, long part) {
        if (plan == FULL) {
            return false;
        }
        int i = plan >= 0 ? plan : ~plan;
        int set = i / WAYS;
        // A sibling commit may already have taken the planned slot. Never
        // overwrite its live debt. The caller spills this debit instead.
        if (i % WAYS == used[set]) {
            used[set]++;
        } else if (keys[i] != key) {
            if (!expired(i, now, part)) {
                return false;
            }
            reclaims++;
        }
        keys[i] = key;
        deadlines[i] = next;
        if (fractions != null) {
            fractions[i] = residue;
        }
        writes++;
        return true;
    }

    void rebase(long origin) {
        for (int set = 0; set < used.length; set++) {
            int base = set * WAYS;
            for (int offset = 0; offset < used[set]; offset++) {
                int i = base + offset;
                if (deadlines[i] < origin && fractions != null) {
                    fractions[i] = 0;
                }
                deadlines[i] = Math.max(0L, deadlines[i] - origin);
            }
        }
    }
}
