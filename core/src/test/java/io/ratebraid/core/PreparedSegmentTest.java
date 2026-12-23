package io.ratebraid.core;

import org.junit.jupiter.api.Test;

import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PreparedSegmentTest {
    private static LifecycleExactTier tier() {
        return new LifecycleExactTier(16, true, new SharedExactMemory(8, 4, true), 4);
    }

    private static void put(LifecycleExactTier tier, long key, long due, int part) {
        assertTrue(tier.commitSegmented(key, tier.starts(key), due, part, 0, 0));
    }

    @Test
    void siblingSweepMovesPreparedTailBeforeCommit() {
        var tier = tier();
        for (int i = 0; i < 8; i++) {
            put(tier, i, i == 5 ? 5 : 20, i);
        }
        int tail = tier.prepareSlot(7, tier.starts(7), 5, 5);
        long snapshot = tier.version();
        assertEquals(7, tail);
        assertFalse(tier.reclaimOne(5, 5)); // moved a lane without releasing a page
        assertEquals(5, tier.find(7, 5, 5));
        assertTrue(tier.commitPrepared(7, tier.starts(7), 30, 19, 5, 5, tail, snapshot));
        assertEquals(30, tier.deadline(5));
        assertEquals(19, tier.residue(5));
        assertEquals(20, tier.deadline(6));
    }

    @Test
    void refreshExpiredSharedLinkEvenIfPrivateSpaceOpened() {
        var tier = tier();
        for (int i = 0; i < 5; i++) {
            put(tier, i, 10, i);
        }
        int slot = tier.prepareSlot(4, tier.starts(4), 10, 4);
        assertTrue(slot < 0);
        assertEquals(-1, tier.find(4, 10, 4));
        assertTrue(tier.commitPrepared(4, tier.starts(4), 11, 7, 10, 4, slot, tier.version()));
        assertEquals(4, tier.find(4, 10, 4));
        assertEquals(7, tier.residue(4));
        assertEquals(1, tier.liveSharedSlots(10, 4));
    }

    @Test
    void useRemainingSpaceAndRecheckAfterSiblingInsertion() {
        var tier = tier();
        for (int i = 0; i < 9; i++) {
            put(tier, i, 10, 0);
        }
        assertTrue(tier.underPressure());
        long before = tier.version();
        int miss = tier.prepareSlot(9, tier.starts(9), 1, 0);
        put(tier, 9, 10, 0);
        assertTrue(tier.commitPrepared(9, tier.starts(9), 11, 0, 1, 0, miss, before));
        assertEquals(6, tier.liveSharedSlots(1, 0));
        put(tier, 10, 10, 0);
        put(tier, 11, 10, 0);
        assertFalse(tier.commitSegmented(12, tier.starts(12), 10, 0, 1, 0));
        assertEquals(8, tier.liveSharedSlots(1, 0));
    }

    @Test
    void preparedBatchMatchesFullSearchAcrossExpiryAndPageReuse() {
        var fast = tier();
        var full = tier();
        var rng = new SplittableRandom(1904);
        int[] keys = new int[5];
        int[] slots = new int[5];
        // The four private slots form a single set. Twelve total entries
        // cannot reach the chain cap, so the two salts cannot affect placement.
        for (int time = 0; time < 5000; time++) {
            int part = rng.nextInt(100);
            long before = fast.version();
            for (int i = 0; i < keys.length; i++) {
                keys[i] = rng.nextInt(24);
                slots[i] = fast.prepareSlot(keys[i], fast.starts(keys[i]), time, part);
            }
            for (int i = 0; i < keys.length; i++) {
                int key = keys[i];
                int due = time + 1 + rng.nextInt(6);
                int residue = rng.nextInt(100);
                assertEquals(full.commitSegmented(key, full.starts(key), due, residue, time, part),
                        fast.commitPrepared(key, fast.starts(key), due, residue, time, part, slots[i], before));
            }
            if (time % 4 == 0) {
                assertEquals(full.reclaimOne(time, part), fast.reclaimOne(time, part));
            }
            for (int key = 0; key < 24; key++) {
                int slot = full.find(key, time, part);
                assertEquals(slot, fast.find(key, time, part));
                if (slot >= 0) {
                    assertEquals(full.deadline(slot), fast.deadline(slot));
                    assertEquals(full.residue(slot), fast.residue(slot));
                }
            }
        }
    }
}
