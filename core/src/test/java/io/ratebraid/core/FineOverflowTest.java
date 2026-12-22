package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static io.ratebraid.core.FixedPointQuota.ONE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FineOverflowTest {
    private RatebraidLimiter.Builder builder(int slots) {
        return RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4, 32)
                .withShardCapacity(16).withSegmentedExactMemory(4, 4, 4).withFineGrainedOverflow(slots);
    }

    @Test
    void expiryIsIndividualEvenWithANewerSpillAndRejectedComposition() {
        var limiter = builder(2).build();
        var a = limiter.bind(new LimitPolicy("a", .25, 1, 60));
        var b = limiter.bind(new LimitPolicy("b", 1, 2, 60));
        for (int i = 1; i <= 9; i++) {
            assertEquals(0, a.checkNanos(i, 1));
        }
        // Select a distinct tag without depending on a random salt.
        int later = 10;
        while (a.checkNanos(later, 101) != 0) {
            assertTrue(++later < 100);
        }
        var batch = limiter.newBatch();
        batch.add(a, 9);
        batch.add(b, 9);
        assertEquals(1, batch.checkNanos(4 * ONE));
        assertEquals(0, b.checkNanos(9, 4 * ONE));
        assertEquals(0, b.checkNanos(9, 4 * ONE));
        assertEquals(0, a.checkNanos(9, 4 * ONE + 1));
        assertEquals(100, a.checkNanos(later, 4 * ONE + 1));
        assertEquals(0, a.checkNanos(later, 4 * ONE + 101));
    }

    @Test
    void collisionsAndRebaseRetainTheLastFractionAndIsolateOwners() {
        var pool = new FineOverflow.Arena(1);
        var a = new FineOverflow(pool);
        var b = new FineOverflow(pool);
        assertTrue(a.store(1, ONE, 7, 0, 7));
        assertTrue(a.store(1, ONE, 8, 0, 8));
        assertTrue(a.store(1, ONE, 6, 0, 6));
        assertEquals(0, b.find(1));
        a.rebase(ONE);
        for (int i = 0; i < 64; i++) {
            a.sweep(0, 7);
        }
        assertEquals(8, a.residue(a.find(1)));
        assertTrue(!b.store(1, ONE, 0, 0, 0));
        for (int i = 0; i < 64; i++) {
            a.sweep(0, 8);
        }
        assertTrue(b.store(1, ONE, 0, 0, 0));
        assertEquals(0, a.find(1));
        assertEquals(ONE, b.deadline(b.find(1)));
    }

    @Test
    void observationsExpireIndependentlyOfDebt() {
        var limiter = builder(8).withSliceWindow(Duration.ofNanos(10)).build();
        var a = limiter.bind(new LimitPolicy("a", .25, 1, 60));
        assertEquals(0, a.checkNanos(71, 9));
        assertEquals(1, limiter.sketchEstimate(71));
        assertEquals(4 * ONE - 1, a.checkNanos(71, 10));
        assertEquals(0, limiter.sketchEstimate(71));
        assertEquals(0, a.checkNanos(71, 4 * ONE + 9));
        assertEquals(1, limiter.sketchEstimate(71));
        assertThrows(IllegalArgumentException.class, () -> builder(0));
        assertThrows(IllegalArgumentException.class, () -> builder(65536));
        assertThrows(IllegalArgumentException.class, () -> RatebraidLimiter.builder()
                .withFineGrainedOverflow(5).build());
    }

    @Test
    void concurrentOwnersReuseTinyArenaWithoutEarlyRefill() throws Exception {
        runConcurrent(builder(31).build());
        runConcurrent(builder(30).withGroupedOverflow(30).build());
        runConcurrent(builder(32).withBlockOverflow(32).build());
        runConcurrent(builder(32).withCompactOverflow(32).build());
        runConcurrent(builder(32).withIndexedOverflow(32, false).build());
        runConcurrent(builder(32).withIndexedOverflow(32, true).build());
    }

    private void runConcurrent(RatebraidLimiter limiter) throws Exception {
        var workers = Executors.newFixedThreadPool(4);
        var futures = new ArrayList<Future<Integer>>();
        try {
            for (int thread = 0; thread < 4; thread++) {
                int seed = thread;
                var a = limiter.bind(new LimitPolicy("owner" + seed, 2.5, 1, 60));
                futures.add(workers.submit(() -> {
                    var last = new HashMap<Long, Long>();
                    var random = new SplittableRandom(seed);
                    long now = Long.MAX_VALUE - ONE;
                    int accepted = 0;
                    for (int i = 0; i < 100_000; i++) {
                        now += random.nextInt(600_000);
                        long key = random.nextLong(1, 2500);
                        if (a.checkNanos(key, now) == 0) {
                            Long old = last.put(key, now);
                            assertTrue(old == null || now - old >= 400_000_000L);
                            accepted++;
                        }
                    }
                    return accepted;
                }));
            }
            for (var future : futures) {
                assertTrue(future.get() > 1000);
            }
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void groupedExpiryWaitsForTheLastLaneButLookupUsesEachDeadline() {
        var pool = new FineOverflow.Arena(6, true);
        var a = new FineOverflow(pool);
        var b = new FineOverflow(pool);
        for (int tag = 1; tag <= 6; tag++) {
            assertTrue(a.append(tag, ONE, tag, 0, tag));
            assertEquals(tag, a.residue(a.lookup(tag)));
        }
        assertTrue(!a.append(7, 2 * ONE, 2, ONE, 2));
        a.sweep(ONE, 2);
        assertTrue(!b.append(7, ONE, 1, 0, 1));
        assertTrue(a.append(7, 2 * ONE, 3, ONE, 3));
        assertEquals(0, a.lookup(1));
        assertEquals(0, a.lookup(2));
        assertEquals(0, a.lookup(3));
        assertEquals(4, a.residue(a.lookup(4)));
        assertTrue(a.append(8, 2 * ONE, 4, ONE, 4));
        assertTrue(a.append(9, 2 * ONE, 5, ONE, 5));
        a.rebase(ONE);
        for (int i = 0; i < 32; i++) {
            a.sweep(ONE, 4);
        }
        assertTrue(b.append(1, ONE, 2, 0, 2));
        assertEquals(0, b.lookup(5));
        assertEquals(0, b.lookup(6));
        assertEquals(5, a.residue(a.lookup(9)));
        assertEquals(0, a.lookup(4));
    }

    @Test
    void aRepeatedFingerprintAlwaysFindsTheNewestLaneAndPrefixReleaseIsExclusive() {
        for (boolean grouped : new boolean[]{false, true}) {
            var pool = new FineOverflow.Arena(12, grouped);
            var a = new FineOverflow(pool);
            var b = new FineOverflow(pool);
            for (int j = 0; j < 12; j++) {
                int tag = j % 3 == 1 ? 65535 : j + 1;
                assertTrue(a.append(tag, ONE, j, 0, j));
            }
            assertEquals(10, a.residue(a.lookup(65535)));
            a.sweep(ONE, 8);
            assertEquals(10, a.residue(a.lookup(65535)));
            for (int j = 1; j <= 9; j++) {
                assertTrue(b.append(j, ONE, j, 0, j));
            }
            assertTrue(!b.append(10, ONE, 10, 0, 10));
            assertEquals(0, a.lookup(1));
            assertEquals(0, b.lookup(65535));
            assertEquals(11, a.residue(a.lookup(12)));
        }
    }

    @Test
    void groupedRejectDoesNotConsumeTheRemainingConstraint() {
        assertThrows(IllegalArgumentException.class, () -> builder(6).withGroupedOverflow(5));
        var limiter = builder(6).withGroupedOverflow(6).build();
        var a = limiter.bind(new LimitPolicy("grouped", .25, 1, 60));
        var b = limiter.bind(new LimitPolicy("independent", 1, 1, 60));
        for (int i = 1; i <= 9; i++) {
            assertEquals(0, a.checkNanos(i, 1));
        }
        var batch = limiter.newBatch();
        batch.add(b, 99);
        batch.add(a, 9);
        assertEquals(1, batch.checkNanos(4 * ONE));
        assertEquals(0, b.checkNanos(99, 4 * ONE));
        assertEquals(0, a.checkNanos(9, 4 * ONE + 1));
        assertTrue(a.checkNanos(9, 4 * ONE + 1) > 0);
    }

    @Test
    void laneMaskExhaustiveWithAdjacentZerosAndHighBits() {
        for (long x = 0; x < 65536; x++) {
            for (int lane = 0; lane < 4; lane++) {
                long word = 0x00018000ffff0000L & ~(0xffffL << (16 * lane));
                word |= x << (16 * lane);
                long wanted = 0;
                for (int j = 0; j < 4; j++) {
                    if ((char) (word >>> (16 * j)) == 0) {
                        wanted |= 0x8000L << (16 * j);
                    }
                }
                assertEquals(wanted, BlockOverflow.matches(word));
            }
        }
    }

    @Test
    void blockRingWrapsAndKeepsTheNewestDuplicateAcrossWords() {
        var a = new BlockOverflow.Arena(128).stripe();
        for (int j = 1; j <= 128; j++) {
            assertTrue(a.append(j, ONE, j, 0, j));
            assertEquals(j, a.residue(a.lookup(j)));
        }
        assertTrue(!a.append(129, 2 * ONE, 15, ONE, 15));
        for (int j = 16; j <= 128; j++) {
            assertTrue(a.append(65535, 2 * ONE, j, ONE, j));
            assertEquals(j, a.residue(a.lookup(65535)));
        }
        assertEquals(0, a.lookup(128));
        assertEquals(128, a.residue(a.lookup(65535)));
        a.rebase(2 * ONE);
        a.sweep(0, 127);
        assertEquals(128, a.residue(a.lookup(65535)));
        for (int j = 0; j < 8; j++) {
            a.sweep(0, 128);
        }
        assertEquals(0, a.lookup(65535));
    }

    @Test
    void blockPrefixHandoffClearsStaleTagsAndRejectsOnlyAfterAllChecks() {
        var pool = new BlockOverflow.Arena(32);
        var a = pool.stripe();
        var b = pool.stripe();
        for (int j = 1; j <= 17; j++) {
            assertTrue(a.append(j, ONE, j, 0, j));
        }
        a.sweep(ONE, 16);
        assertTrue(b.append(18, ONE, 0, 0, 0));
        assertEquals(17, a.residue(a.lookup(17)));
        assertEquals(0, b.lookup(16));
        assertEquals(0, a.lookup(18));
        assertThrows(IllegalArgumentException.class, () -> builder(32).withBlockOverflow(31));
        var limiter = builder(32).withBlockOverflow(32).build();
        var first = limiter.bind(new LimitPolicy("route", .25, 1, 60));
        var second = limiter.bind(new LimitPolicy("tenant", 1, 1, 60));
        for (int j = 1; j <= 9; j++) {
            assertEquals(0, first.checkNanos(j, 1));
        }
        var batch = limiter.newBatch();
        batch.add(second, 33);
        batch.add(first, 9);
        assertEquals(1, batch.checkNanos(4 * ONE));
        assertEquals(0, second.checkNanos(33, 4 * ONE));
        assertEquals(0, first.checkNanos(9, 4 * ONE + 1));
        assertTrue(first.checkNanos(9, 4 * ONE + 1) > 0);
    }

    @Test
    void packedDeadlinesSlideExactlyAndReuseOnlyExpiredBlocks() {
        int tick = 3_906_250;
        var pool = new CompactOverflow.Arena(64);
        var a = pool.stripe();
        var b = pool.stripe();
        long edge = 1L << 40;
        assertTrue(!a.append(1, ONE, tick - 1, 0, 0));
        for (int i = 0; i < 32; i++) {
            assertTrue(a.append(i, edge - 1, tick * i, edge - 1 - ONE, 0));
        }
        assertTrue(a.append(65535, edge, tick * 255, edge - ONE, 0));
        assertEquals(edge - 1, a.deadline(a.lookup(0)));
        assertEquals(tick * 31, a.residue(a.lookup(31)));
        assertEquals(tick * 255, a.residue(a.lookup(65535)));
        a.sweep(edge - 1, tick * 30);
        assertTrue(!b.append(32, ONE, 0, 0, 0));
        for (int i = 0; i < 8; i++) {
            a.sweep(edge - 1, tick * 31);
        }
        assertTrue(b.append(32, ONE, 0, 0, 0));
        assertEquals(0, b.lookup(31));
        assertEquals(0, a.lookup(0));
        a.rebase(edge);
        assertEquals(0, a.deadline(a.lookup(65535)));
        assertEquals(tick * 255, a.residue(a.lookup(65535)));
        assertTrue(a.append(65535, ONE, 0, 0, 0));
        assertEquals(ONE, a.deadline(a.lookup(65535)));
        assertThrows(IllegalArgumentException.class, () -> builder(1).withCompactOverflow(31));
        assertThrows(IllegalArgumentException.class, () -> builder(1).withStagedAdmission(0, 1000));
        assertThrows(IllegalArgumentException.class, () -> RatebraidLimiter.builder()
                .withStagedAdmission(1, 500).build());
    }

    @Test
    void stagedDecisionJoinsClockAndRejectsWithoutTouchingOtherBudgets() {
        var limiter = builder(32).withCompactOverflow(32).withStagedAdmission(2, 1200).build();
        var root = limiter.bindPinned(new LimitPolicy("aggregate", 1, 2, 60), 1);
        var child = limiter.bind(new LimitPolicy("account", 1, 1, 60));
        var batch = limiter.newBatch();
        assertEquals(0, root.checkNanos(1, 9 * ONE));
        batch.add(root, 1);
        batch.add(child, 3);
        batch.add(child, 3);
        assertEquals(0, batch.checkNanos(ONE));
        assertEquals(1, child.checkNanos(3, 10 * ONE - 1));
        batch.add(root, 1);
        batch.add(child, 4);
        assertTrue(batch.checkNanos(9 * ONE) > 0);
        assertEquals(0, child.checkNanos(4, 9 * ONE));
        assertEquals(0, child.checkNanos(3, 10 * ONE));
        batch.add(root, 1);
        batch.add(child, 3);
        assertTrue(batch.checkNanos(10 * ONE) > 0);
        assertEquals(0, root.checkNanos(1, 10 * ONE));
        assertTrue(root.checkNanos(1, 10 * ONE) > 0);
    }

    @Test
    void stagedRootAndKeyObserversAgreeUnderContention() throws Exception {
        for (int budget : new int[]{1200, 4000}) {
            var limiter = RatebraidLimiter.builder().withPolicies(List.of()).withShardCapacity(8192)
                    .withSketch(4, 1024).withSegmentedExactMemory(8192, 2048, 64)
                    .withCompactOverflow(4096).withStagedAdmission(4, budget).build();
            var root = limiter.bindPinned(new LimitPolicy("aggregate", 1, 1500, 60), 1);
            var child = limiter.bind(new LimitPolicy("key", .015625, 1, 60));
            var executor = Executors.newFixedThreadPool(4);
            var barrier = new java.util.concurrent.CyclicBarrier(4);
            var results = new ArrayList<Future<List<Long>>>();
            try {
                for (int w = 0; w < 4; w++) {
                    int worker = w;
                    results.add(executor.submit(() -> {
                        var granted = new ArrayList<Long>();
                        var tx = limiter.newBatch();
                        barrier.await();
                        for (int i = 0; i < 3000; i++) {
                            long key = 1 + (i + worker * 517) % 3000;
                            tx.add(root, 1);
                            tx.add(child, key);
                            if ((i & 1) == 1) {
                                tx.add(root, 1);
                            }
                            if (tx.checkNanos(1) == 0) {
                                granted.add(key);
                            }
                        }
                        return granted;
                    }));
                }
                var seen = new java.util.HashSet<Long>();
                for (var f : results) {
                    for (long key : f.get(60, java.util.concurrent.TimeUnit.SECONDS)) {
                        assertTrue(seen.add(key));
                    }
                }
                assertEquals(1500, seen.size());
                assertTrue(root.checkNanos(1, 1) > 0);
                for (long key = 1; key <= 3000; key++) {
                    assertTrue((child.checkNanos(key, 1) > 0) == seen.contains(key));
                }
            } finally {
                executor.shutdownNow();
            }
        }
    }

    @Test
    void indexedRingReuseAndUnsignedDeadlineHalves() {
        var arena = new IndexedOverflow.Arena(128, true);
        var q = arena.stripe();
        var peer = arena.stripe();
        int tick = IndexedOverflow.QUANTUM;
        long last = (1L << 40) - 1;
        for (int i = 0; i < 128; i++) {
            int code = (31 << 16) | (i % 17 + 1);
            assertTrue(q.append(code, last, i * tick, last - ONE, i * tick));
            assertEquals(last, q.deadline(q.lookup(code)));
            assertEquals(i * tick, q.residue(q.lookup(code)));
        }
        int tag = (31 << 16) | 65535;
        assertTrue(!q.append(tag, last + ONE, 14 * tick, last, 14 * tick));
        assertTrue(q.append(tag, last + ONE, 15 * tick, last, 15 * tick));
        assertEquals(last + ONE, q.deadline(q.lookup(tag)));
        assertEquals(15 * tick, q.residue(q.lookup(tag)));
        for (int i = 0; i < 32; i++) {
            q.sweep(last, 127 * tick);
        }
        assertTrue(peer.append(1, ONE, 0, 0, 0));
        for (int i = 2; i <= 17; i++) {
            assertEquals(0, peer.lookup(i));
        }
        assertEquals(last + ONE, q.deadline(q.lookup(tag)));
        q.rebase(last);
        assertEquals(ONE, q.deadline(q.lookup(tag)));
        assertEquals(15 * tick, q.residue(q.lookup(tag)));
        assertThrows(IllegalArgumentException.class, () -> builder(16).withIndexedOverflow(17, true));
    }

    @Test
    void directSpillRetainsEveryDebitInOneStripeAndRejectsAtomically() {
        var limiter = builder(16).withIndexedOverflow(256, true).withStagedAdmission(2, 1200).build();
        var a = limiter.bind(new LimitPolicy("a", .015625, 1, 60));
        var root = limiter.bindPinned(new LimitPolicy("root", 1, 2, 60), 1);
        var batch = limiter.newBatch();
        int pages = limiter.availableSharedExactPages();
        for (int i = 1; i <= 12; i++) {
            batch.add(a, i);
        }
        batch.add(root, 1);
        assertEquals(0, batch.checkNanos(1));
        assertEquals(pages, limiter.availableSharedExactPages());
        assertEquals(0, limiter.liveSharedExactSlots());
        batch.add(a, 12);
        batch.add(root, 1);
        assertTrue(batch.checkNanos(1) > 0);
        assertEquals(0, root.checkNanos(1, 1));
        for (int i = 1; i <= 12; i++) {
            assertTrue(a.checkNanos(i, 64 * ONE) > 0);
        }
        assertEquals(0, a.checkNanos(12, 64 * ONE + 1));
        assertTrue(a.checkNanos(12, 64 * ONE + 1) > 0);
    }

    @Test
    void directRequestRetainsSharedExactPlacementForOffGridRates() {
        var limiter = builder(16).withIndexedOverflow(16, true).build();
        var a = limiter.bind(new LimitPolicy("off-grid", .1, 1, 60));
        for (int i = 1; i <= 8; i++) {
            assertEquals(0, a.checkNanos(i, 1));
        }
        assertEquals(4, limiter.liveSharedExactSlots());
        for (int i = 1; i <= 8; i++) {
            assertTrue(a.checkNanos(i, 10 * ONE) > 0);
        }
        for (int i = 1; i <= 8; i++) {
            assertEquals(0, a.checkNanos(i, 10 * ONE + 1));
        }
    }

    @Test
    void indexedCeilingNeverTruncatesAndCarriesBeforeOriginSlide() {
        var q = new IndexedOverflow.Arena(16, true).stripe();
        int tick = IndexedOverflow.QUANTUM;
        long edge = 1L << 40;
        int[] parts = {0, 1, tick - 1, tick, tick + 1, 255 * tick, 255 * tick + 1, 999999999};
        for (int j = 0; j < parts.length; j++) {
            int part = parts[j];
            assertTrue(q.append(j + 1, edge - 1, part, edge - 1 - ONE, part));
        }
        for (int j = 0; j < parts.length; j++) {
            int at = q.lookup(j + 1);
            long excess = (q.deadline(at) - (edge - 1)) * ONE + q.residue(at) - parts[j];
            assertTrue(excess >= 0 && excess < tick);
        }
        assertEquals(edge, q.deadline(q.lookup(8)));
        assertEquals(0, q.residue(q.lookup(8)));
    }
}
