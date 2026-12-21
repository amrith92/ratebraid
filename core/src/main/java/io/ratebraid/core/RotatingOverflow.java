package io.ratebraid.core;

import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;

import static io.ratebraid.core.LifecycleExactTier.less;

/**
 * Two stripe-private Bloom filters for static, single-permit overflow.
 * Under the ledger lock, a spill at virtual time t always expires at t + ONE.
 * Keep writing a bank for one permit interval from its first spill. Its last
 * deadline bounds all its members. Never erase a bank with a live deadline.
 */
final class RotatingOverflow {
    private final long salt = ThreadLocalRandom.current().nextLong();
    private Bank current;
    private Bank previous;
    private long rotateAt;
    private int rotatePart;

    RotatingOverflow(int depth, int width, boolean fractional) {
        long cells = (long) depth * width;
        long words = Math.max(1, Math.multiplyExact(cells, fractional ? 12 : 8) / 16);
        current = new Bank(Math.toIntExact(words));
        previous = new Bank(Math.toIntExact(words));
    }

    Bank match(long key, long now, long part) {
        if (!current.live(now, part)) {
            return null;
        }
        long hash = PrimitiveHotCache.mix(key ^ salt);
        if (current.contains(hash)) {
            return current;
        }
        return previous.live(now, part) && previous.contains(hash) ? previous : null;
    }

    void spill(long key, long now, long part) {
        long deadline = now + FixedPointQuota.ONE;
        if (!less(now, part, rotateAt, rotatePart) || !current.live(now, part)) {
            // The previous bank stopped accepting spills no later than the
            // current bank's first insertion. Check expiry even at an exact tie.
            if (!previous.live(now, part)) {
                Bank reuse = previous;
                previous = current;
                current = reuse;
                Arrays.fill(current.bits, 0L);
                rotateAt = deadline;
                rotatePart = (int) part;
            }
        }
        current.add(PrimitiveHotCache.mix(key ^ salt));
        current.deadline = deadline;
        current.residue = (int) part;
    }

    void rebase(long origin) {
        current.rebase(origin);
        previous.rebase(origin);
        if (rotateAt < origin) {
            rotatePart = 0;
        }
        rotateAt = Math.max(0, rotateAt - origin);
    }

    static final class Bank {
        private final long[] bits;
        private long deadline;
        private int residue;

        Bank(int words) {
            bits = new long[words];
        }

        long deadline() {
            return deadline;
        }

        int residue() {
            return residue;
        }

        private boolean live(long now, long part) {
            return less(now, part, deadline, residue);
        }

        private void rebase(long origin) {
            if (deadline < origin) {
                residue = 0;
            }
            deadline = Math.max(0, deadline - origin);
        }

        private int word(long hash) {
            return (int) (((hash >>> 32) * bits.length) >>> 32);
        }

        private boolean contains(long hash) {
            for (int i = 0; i < 3; i++) {
                if ((bits[word(hash)] & (1L << hash)) == 0) {
                    return false;
                }
                hash = PrimitiveHotCache.mix(hash + 0x9e3779b97f4a7c15L);
            }
            return true;
        }

        private void add(long hash) {
            for (int i = 0; i < 3; i++) {
                bits[word(hash)] |= 1L << hash;
                hash = PrimitiveHotCache.mix(hash + 0x9e3779b97f4a7c15L);
            }
        }
    }
}
