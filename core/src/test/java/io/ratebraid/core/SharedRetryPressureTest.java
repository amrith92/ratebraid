package io.ratebraid.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class SharedRetryPressureTest {
    private IndexedOverflow stripe(int slots) {
        return new IndexedOverflow.LocalArena(slots, 8, 0, 0, false).stripe();
    }

    @Test
    void clockAndOwnerSurviveEveryFloorCode() {
        for (int owner : new int[]{0, Integer.MIN_VALUE}) {
            for (int epoch : new int[]{0, 1, 7, 8, 8191}) {
                int flags = owner | 0x680;
                int original = IndexedOverflow.retryEpoch(flags | 0x3ffff800, epoch);
                assertEquals(0, IndexedOverflow.retryBound(original));
                int shift = epoch < 8 ? 18 : 28;
                for (long start = 0; start < (1L << 34); start += 1L << shift) {
                    int h = IndexedOverflow.retryFloor(original, start + (1L << shift) - 1);
                    assertEquals(flags, h & 0x800007ff);
                    assertEquals(start, IndexedOverflow.retryBound(h));
                    assertEquals((long) epoch << 33, IndexedOverflow.retryOffset(h));
                }
            }
        }
    }

    @Test
    void repeatedSlidesCrossFormatBoundaryAndFullTranslation() {
        var q = stripe(16);
        for (int i = 0; i < 16; i++) {
            assertTrue(q.append(1 + i, 1, 0, 0, 0));
        }
        for (int epoch : new int[]{2, 4, 6, 8, 10, 8191, 8193}) {
            long t = (long) epoch << 33;
            for (int i = 1; i <= 16; i++) {
                assertTrue(q.append(i, t + 10, 0, t, 0));
            }
            assertFalse(q.append(17, t + 11, 0, t + 9, 0));
            for (int i = 1; i <= 16; i++) {
                assertEquals(t + 10, q.deadlineFor(i, q.lookup(i)));
            }
        }
    }

    @Test
    void earlierInsertAndFractionalTieDoNotReleaseALiveLane() {
        var q = stripe(16);
        long early = 1L << 30, late = (1L << 34) - 1;
        for (int i = 1; i <= 15; i++) {
            assertTrue(q.append(i, late, 0, 0, 0));
        }
        assertTrue(q.append(16, early, 1, 0, 0));
        assertFalse(q.append(17, late, 0, early - 1, 999_999_999));
        assertFalse(q.append(17, late, 0, early, IndexedOverflow.QUANTUM - 1));
        assertTrue(q.append(17, late, 0, early, IndexedOverflow.QUANTUM));
        assertEquals(0, q.lookup(16));
        for (int i = 1; i <= 15; i++) {
            assertEquals(late, q.deadlineFor(i, q.lookup(i)));
        }
        q.rebase(late - 1);
        assertFalse(q.append(18, 2, 0, 0, 0));
        assertTrue(q.append(18, 2, 0, 1, 0));
    }

    @Test
    void localSlideDoesNotKeepAnOldRelativeFloor() {
        var q = stripe(16);
        long horizon = 1L << 34;
        for (int i = 1; i <= 16; i++) {
            assertTrue(q.append(i, horizon - 1, 0, 0, 0));
        }
        // The next deadline forces a bucket clock translation before expiry.
        assertFalse(q.append(17, horizon + 1, 0, horizon - 2, 0));
        assertTrue(q.append(17, horizon + 1, 0, horizon - 1, 0));
        assertEquals(horizon + 1, q.deadlineFor(17, q.lookup(17)));
        assertEquals(0, q.lookup(1));
    }

    @Test
    void multiBlockCompactionPreservesEveryLiveWitnessAndResidue() {
        var q = stripe(128);
        for (int i = 1; i <= 128; i++) {
            assertTrue(q.appendKey(i, i, i % 3 == 0 ? 100 : 1L << 30, 0, 0, 0));
        }
        assertTrue(q.appendKey(129, 129, 1L << 30, 0, 100, 0));
        for (int i = 1; i <= 128; i++) {
            if (i % 3 == 0) {
                assertEquals(0, q.lookup(i));
            } else {
                int handle = q.lookup(i);
                assertNotEquals(0, handle);
                assertEquals(1L << 30, q.deadlineFor(i, handle));
                assertEquals(0, q.residue(handle));
            }
        }
    }
}
