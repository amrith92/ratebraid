package io.ratebraid.core;

import java.util.concurrent.ThreadLocalRandom;

import static io.ratebraid.core.LifecycleExactTier.less;

/**
 * Single-permit spill records in owner-locked circular FIFOs. A grant always
 * expires one permit after the clamped owner clock. Whole groups therefore
 * expire in insertion order, including after saturating rebase.
 */
final class FineOverflow extends SpillQueue {
    private static final int BUCKETS = 32;
    private static final int MAX_RECORDS = 64;
    private final Arena arena;
    // High half is the node count. Low half is the newest node, pointing to the oldest.
    private final int[] tails = new int[BUCKETS];
    private final long salt = ThreadLocalRandom.current().nextLong();
    private int cursor;

    FineOverflow(Arena arena) {
        this.arena = arena;
    }

    static final class Arena extends Pool {
        private final long[] deadlines;
        private final int[] residues;
        // Exactly one array is allocated. The low 16 bits always hold the link.
        private final int[] singles;
        private final long[] groups;
        private volatile int free;

        Arena(int slots) {
            this(slots, false);
        }

        Arena(int slots, boolean grouped) {
            if (slots < 1 || slots > Character.MAX_VALUE || grouped && slots % 3 != 0) {
                throw new IllegalArgumentException("invalid overflow geometry");
            }
            deadlines = new long[slots + 1];
            residues = new int[slots + 1];
            singles = grouped ? null : new int[slots + 1];
            groups = grouped ? new long[slots / 3 + 1] : null;
            int nodes = grouped ? slots / 3 : slots;
            for (int i = 1; i < nodes; i++) {
                write(i, i + 1);
            }
            free = 1;
        }

        @Override
        FineOverflow stripe() {
            return new FineOverflow(this);
        }

        private long read(int node) {
            return groups == null ? Integer.toUnsignedLong(singles[node]) : groups[node];
        }

        private void write(int node, long word) {
            if (groups == null) {
                singles[node] = (int) word;
            } else {
                groups[node] = word;
            }
        }

        private void link(int node, int next) {
            write(node, (read(node) & ~0xffffL) | next);
        }

        private synchronized int borrow() {
            int node = free;
            if (node != 0) {
                free = (char) read(node);
            }
            return node;
        }

        // Only a detached prefix is transferred. The borrower overwrites
        // all tags before publishing and initializes payloads lane by lane.
        private synchronized void release(int first, int last) {
            write(last, free);
            free = first;
        }
    }

    @Override
    int fingerprint(long key) {
        long hash = PrimitiveHotCache.mix(key ^ salt);
        int tag = (char) hash;
        return ((int) (hash >>> 32) << 16) | (tag == 0 ? 1 : tag);
    }

    private int start(int node) {
        return arena.groups == null ? node : 3 * node - 2;
    }

    private static int lastLane(long word) {
        return word >>> 32 == 0 ? 0 : word >>> 48 == 0 ? 1 : 2;
    }

    int find(long key) {
        return lookup(fingerprint(key));
    }

    @Override
    int lookup(int code) {
        int tail = (char) tails[(code >>> 16) & (BUCKETS - 1)];
        if (tail == 0) {
            return 0;
        }
        int tag = (char) code;
        // Check the newest node first. An older expired duplicate must
        // never hide a newer matching lane. No deadline reads on a miss.
        int hit = 0;
        int node = tail;
        do {
            long word = arena.read(node);
            if ((char) (word >>> 16) == tag) {
                hit = start(node);
            }
            if (arena.groups != null) {
                if ((char) (word >>> 32) == tag) {
                    hit = start(node) + 1;
                }
                if ((char) (word >>> 48) == tag) {
                    hit = start(node) + 2;
                }
            }
            if (node == tail && hit != 0) {
                return hit;
            }
            node = (char) word;
        } while (node != tail);
        return hit;
    }

    @Override
    long deadline(int index) {
        return arena.deadlines[index];
    }

    @Override
    int residue(int index) {
        return arena.residues[index];
    }

    private boolean expired(int node, long word, long now, long part) {
        int last = start(node) + lastLane(word);
        return !less(now, part, deadline(last), residue(last));
    }

    boolean store(long key, long deadline, int residue, long now, long part) {
        return append(fingerprint(key), deadline, residue, now, part);
    }

    // Re-read endpoints under the owner lock. Other members of the same
    // transaction may already have appended to this bucket.
    @Override
    boolean append(int code, long deadline, int residue, long now, long part) {
        int b = (code >>> 16) & (BUCKETS - 1);
        int tail = (char) tails[b];
        int count = tails[b] >>> 16;
        int tag = (char) code;
        long word = arena.read(tail);
        int head = (char) word;
        int node;
        if (tail != 0) {
            int lane = lastLane(word);
            int at = start(tail) + lane;
            if ((char) (word >>> (16 + lane * 16)) == tag) {
                if (less(deadline(at), residue(at), deadline, residue)) {
                    set(at, deadline, residue);
                }
                return true;
            }
            if (arena.groups != null && lane < 2 && !expired(tail, word, now, part)) {
                set(at + 1, deadline, residue);
                arena.write(tail, word | ((long) tag << (32 + lane * 16)));
                return true;
            }
        }
        if (head != 0 && expired(head, arena.read(head), now, part)) {
            // Rotate the oldest node directly to the tail, keeping the ring intact.
            node = head;
            head = (char) arena.read(node);
        } else {
            int bound = arena.groups == null ? MAX_RECORDS : MAX_RECORDS / 3;
            if (count == bound || arena.free == 0) {
                return false;
            }
            node = arena.borrow();
            if (node == 0) {
                return false;
            }
            if (tail == 0) {
                head = node;
            } else {
                arena.link(tail, node);
            }
            count++;
        }
        set(start(node), deadline, residue);
        arena.write(node, ((long) tag << 16) | head);
        tails[b] = (count << 16) | node;
        return true;
    }

    private void set(int at, long deadline, int residue) {
        arena.deadlines[at] = deadline;
        arena.residues[at] = residue;
    }

    @Override
    void sweep(long now, long part) {
        int b = cursor++ & (BUCKETS - 1);
        int tail = (char) tails[b];
        if (tail == 0) {
            return;
        }
        int first = (char) arena.read(tail);
        int node = first;
        int last = 0;
        int remaining = tails[b] >>> 16;
        do {
            long word = arena.read(node);
            if (!expired(node, word, now, part)) {
                break;
            }
            remaining--;
            last = node;
            node = (char) word;
        } while (remaining != 0);
        if (last != 0) {
            if (remaining == 0) {
                tails[b] = 0;
            } else {
                arena.link(tail, node);
                tails[b] = (remaining << 16) | tail;
            }
            arena.release(first, last);
        }
    }

    @Override
    void rebase(long origin) {
        for (int bucket : tails) {
            int node = (char) bucket;
            for (int n = bucket >>> 16; n > 0; n--) {
                long word = arena.read(node);
                int first = start(node);
                int last = first + lastLane(word);
                for (int i = first; i <= last; i++) {
                    if (deadline(i) < origin) {
                        arena.residues[i] = 0;
                    }
                    arena.deadlines[i] = Math.max(0, deadline(i) - origin);
                }
                node = (char) word;
            }
        }
    }
}
