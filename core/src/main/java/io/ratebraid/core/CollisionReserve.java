package io.ratebraid.core;

/**
 * One table per stripe, protected by the same lock as the tags. A mark
 * affects only placement of a subsequent authorised grant. The key and
 * deadline remain authoritative even if a newer mark replaces the hint.
 */
final class CollisionReserve {
    private static final int WAYS = 8;
    private final int[] hints;
    private final long[] keys;
    final long[] due;
    final int[] residues;
    private final int groupMask;

    CollisionReserve(int size, int buckets) {
        hints = new int[size];
        keys = new long[size];
        due = new long[size];
        residues = new int[size];
        groupMask = ((buckets - 1) << 16) | 0xffff;
    }

    private int start(int code) {
        int group = code & groupMask;
        return ((group ^ (group >>> 16)) * 0x9e3779b9 >>> 3) & (keys.length - WAYS);
    }

    int owner(long key, int code) {
        int begin = start(code);
        for (int j = begin; j < begin + WAYS; j++) {
            if (keys[j] == key && (due[j] != 0 || residues[j] != 0)) {
                return j;
            }
        }
        return -1;
    }

    private boolean free(int i, long now, long part) {
        return due[i] < now || (due[i] == now && residues[i] <= part);
    }

    void mark(int code, long now, long part) {
        int group = code & groupMask;
        int begin = start(code);
        int candidate = -1;
        for (int i = begin; i < begin + WAYS; i++) {
            if (hints[i] == group) {
                return;
            }
            if (hints[i] == 0) {
                candidate = i;
                break;
            }
            if (free(i, now, part)) {
                candidate = i;
            }
        }
        if (candidate >= 0) {
            hints[candidate] = group;
        }
    }

    // A zero deadline and residue cannot identify an owner. In that state
    // the unused key word holds the end of a hint's protection period. This
    // stops another group from stealing a pending slot just before renewal.
    // The caller holds the stripe lock. A hint never grants a permit.
    void markPending(int code, long now, long part, long protectThrough) {
        int group = code & groupMask;
        int begin = start(code);
        int candidate = -1;
        for (int i = begin; i < begin + WAYS; i++) {
            if (!free(i, now, part)) {
                continue;
            }
            if (hints[i] == group) {
                return;
            }
            if (hints[i] == 0) {
                candidate = i;
                break;
            }
            if (due[i] != 0 || residues[i] != 0 || keys[i] < now) {
                candidate = i;
            }
        }
        if (candidate >= 0) {
            hints[candidate] = group;
            keys[candidate] = protectThrough;
            due[candidate] = 0;
            residues[candidate] = 0;
        }
    }

    // Recheck at commit. Even within a batch a sibling can have used an
    // expired slot. Returning false leaves the ordinary insertion path intact.
    boolean commit(long key, int code, long next, int residue, long now, long part) {
        int begin = start(code);
        int group = code & groupMask;
        int slot = -1;
        for (int i = begin; i < begin + WAYS; i++) {
            if (keys[i] == key && (due[i] != 0 || residues[i] != 0)) {
                slot = i;
                break;
            }
            if (hints[i] == group && free(i, now, part)) {
                slot = i;
            }
        }
        if (slot < 0 || !free(slot, now, part)) {
            return false;
        }
        keys[slot] = key;
        due[slot] = next;
        residues[slot] = residue;
        return true;
    }

    void rebase(long now) {
        for (int i = 0; i < due.length; i++) {
            if (due[i] == 0 && residues[i] == 0) {
                // Only unowned words can hold a relative protection time.
                keys[i] = Math.max(0L, keys[i] - now);
                continue;
            }
            if (due[i] < now || (due[i] == now && residues[i] == 0)) {
                keys[i] = 0;
                residues[i] = 0;
            }
            due[i] = Math.max(0L, due[i] - now);
        }
    }
}
