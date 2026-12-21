package io.ratebraid.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Placement and exact authority are checked independently of the sketch. */
class LifecycleExactTierTest {
    private static long choose(LifecycleExactTier tier, long start, boolean dual) {
        for (long k = start; k < start + 10000; k++) {
            long choices = tier.starts(k);
            if ((choices >>> 32) == 0 && (int) choices == (dual ? 4 : 0)) {
                return k;
            }
        }
        throw new AssertionError("could not find test placement");
    }

    @Test
    void relocateIntoExpiredAlternateWithoutChangingDeadline() {
        var tier = new LifecycleExactTier(8, true);
        long victim = choose(tier, 0, true);
        long incoming = choose(tier, 10001, false);
        tier.put(0, victim, 10, 100);
        for (int i = 1; i < 4; i++) {
            tier.put(i, choose(tier, 20000L * i, false), 11 + i, 0);
        }
        // The alternate contains old data; exactly expired entries can be reclaimed.
        tier.put(4, choose(tier, 90001, true), 5, 90);
        long starts = tier.starts(incoming);
        long version = tier.version();
        assertEquals(-1, tier.find(incoming, starts, 5, 90));
        int slot = tier.selectAbsent(starts, 5, 90);
        assertEquals(0, slot);
        assertTrue(tier.relocateVictim(slot, 5, 90));
        tier.put(slot, incoming, 7, 300);
        assertEquals(version + 2, tier.version());
        int relocated = tier.find(victim, 5, 90);
        assertEquals(4, relocated);
        assertEquals(10, tier.deadline(relocated));
        assertEquals(100, tier.residue(relocated));
        assertEquals(0, tier.find(incoming, 5, 90));
        assertEquals(-1, tier.find(victim, 10, 100));
        tier.rebase(8);
        assertEquals(4, tier.find(victim, 0, 0));
        assertEquals(2, tier.deadline(relocated));
        assertEquals(100, tier.residue(relocated));
    }

    @Test
    void noAlternateMeansNoMutation() {
        var tier = new LifecycleExactTier(4, false);
        for (int i = 0; i < 4; i++) {
            tier.put(i, i, 10 + i, 0);
        }
        long version = tier.version();
        assertFalse(tier.relocateVictim(0, 1, 0));
        assertEquals(version, tier.version());
        assertEquals(0, tier.find(0, 1, 0));
    }
}
