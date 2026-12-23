package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicIntegerArray;

public final class CompactingTagIndexTest {
    private static final int SLOTS = 1 << 20;

    private static void check(boolean condition) {
        if (!condition) {
            throw new AssertionError();
        }
    }

    private static RatebraidLimiter.Builder oneStripe() {
        return RatebraidLimiter.builder().withPolicies(List.of()).withMaxPolicies(2)
                .withSketch(4, 32).withShardCapacity(16).withSegmentedExactMemory(4, 4, 4)
                .withStagedAdmission(1, 1000);
    }

    @Test
    void compactingUsesSharedPagesByDefaultAndPreservesExplicitPlacement() {
        verifyPlacement(oneStripe().withCompactingTagIndex(16).build(), true);
        verifyPlacement(oneStripe().withCompactingTagIndex(16, false).build(), true);
        verifyPlacement(oneStripe().withRetryAwareTagIndex(16, 8).withCompactingTagIndex(16).build(), true);
        verifyPlacement(oneStripe().withCompactingTagIndex(16).withCompactingTagIndex(16, true).build(), false);
        verifyPlacement(oneStripe().withCompactingTagIndex(16).withRetryAwareTagIndex(16, 8).build(), false);
    }

    private static void verifyPlacement(RatebraidLimiter limiter, boolean shared) {
        var account = limiter.bind(new LimitPolicy("account", 1, 1, 60));
        // One spill suffices to distinguish direct placement without relying on tag collisions.
        int grants = shared ? 8 : 5;
        var root = limiter.bindPinned(new LimitPolicy("service", grants, grants, 60), 1);
        var batch = limiter.newBatch();
        // One private set holds four keys. Keys five through eight fit in one borrowed page.
        for (int key = 1; key <= grants; key++) {
            batch.add(account, key);
            batch.add(root, 1);
            check(batch.checkNanos(0) == 0);
            check(limiter.liveSharedExactSlots() == (shared ? Math.max(0, key - 4) : 0));
            batch.add(account, key);
            batch.add(root, 1);
            check(batch.checkNanos(0) > 0);
        }
        check(limiter.availableSharedExactPages() == (shared ? 0 : 1));
        // Rejected repeats did not debit the root. Only the distinct grants exhausted it.
        check(root.checkNanos(1, 0) > 0);
        check(limiter.reclaimSharedExactMemory(999_999_999L, 2) == 0);
        check(limiter.reclaimSharedExactMemory(1_000_000_000L, 2) == (shared ? 1 : 0));
        check(limiter.availableSharedExactPages() == 1);
        check(account.checkNanos(5, 1_000_000_000L) == 0);
    }

    @Test
    void compactingFloorHandlesSignBitEarlierInsertAndFractionalTie() {
        var q = new IndexedOverflow.Arena(16, false, true).stripe();
        long early = 1L << 39;
        long late = (1L << 40) - 1;
        for (int tag = 1; tag <= 15; tag++) {
            check(q.append(tag, late, 0, 0, 0));
        }
        check(q.append(16, early, 1, 0, 0));
        check(!q.append(17, late, 0, early - 1, 999999999));
        check(!q.append(17, late, 0, early, IndexedOverflow.QUANTUM - 1));
        check(q.append(17, late, 0, early, IndexedOverflow.QUANTUM));
        check(q.lookup(16) == 0);
        for (int tag = 1; tag <= 15; tag++) {
            check(q.deadline(q.lookup(tag)) == late);
        }
        // Rebase changes the origin. The old positive bound no longer applies.
        q.rebase(late - 1);
        check(!q.append(18, 2, 0, 0, 0));
        check(q.append(18, 2, 0, 1, 0));
        check(q.lookup(17) == 0);
        check(q.deadline(q.lookup(18)) == 2);
    }

    @Test
    void sweepAfterRenewalAndTranslationReleasesOnlyExpiredBlocks() {
        var arena = new IndexedOverflow.Arena(16, false, true);
        var q = arena.stripe();
        var other = arena.stripe();
        long first = 1L << 38;
        long second = first + (1L << 39);
        check(q.append(1, first, 0, 0, 0));
        check(q.append(1, second, 0, 0, 0));
        check(q.append(2, first + (1L << 40), 0, first + 1, 0));
        for (int i = 0; i < 32; i++) {
            q.sweep(second, 0);
        }
        check(!other.append(3, 100, 0, 0, 0));
        check(q.deadline(q.lookup(2)) == first + (1L << 40));
        for (int i = 0; i < 32; i++) {
            q.sweep(first + (1L << 40), 0);
        }
        check(other.append(3, 100, 0, 0, 0));
        check(q.lookup(1) == 0 && q.lookup(2) == 0);
    }

    @Test
    void wideBlockHandoff() {
        IndexedOverflow.Arena.validate(1 << 29, true);
        for (int invalid : new int[] {0, 15, SLOTS + 1, (1 << 29) + 16}) {
            try {
                IndexedOverflow.Arena.validate(invalid, true);
                throw new AssertionError("accepted " + invalid);
            } catch (IllegalArgumentException expected) {
                // Invalid sizes must fail before allocation.
            }
        }
        var arena = new IndexedOverflow.Arena(SLOTS, true, true);
        var q = new IndexedOverflow[32];
        for (int i = 0; i < q.length; i++) {
            q[i] = arena.stripe();
            for (int b = 0; b < 256; b++) {
                for (int j = 1; j <= 128; j++) {
                    int code = b << 16 | j;
                    check(q[i].append(code, 1000 + i, 0, 0, 0));
                    check(q[i].lookup(code) == i * 32768 + b * 128 + j);
                }
            }
        }
        var waiting = arena.stripe();
        check(!waiting.append(1, 2000, 0, 0, 0));
        var last = q[31];
        int code = (255 << 16) | 113;
        check(last.lookup(code) == SLOTS - 15);
        check(last.append(code, 3000, 1, 1031, 0));
        check(last.append(code, 2000, 0, 1031, 0));
        check(last.lookup(code) == SLOTS - 15);
        check(last.deadline(last.lookup(code)) == 3000);
        check(last.residue(last.lookup(code)) == IndexedOverflow.QUANTUM);
        for (int i = 0; i < 256; i++) {
            last.sweep(3000, IndexedOverflow.QUANTUM - 1);
        }
        check(last.lookup(code) == SLOTS - 15);
        check(last.lookup((255 << 16) | 112) == 0);
        last.rebase(3000);
        check(last.deadline(last.lookup(code)) == 0);
        for (int i = 0; i < 256; i++) {
            last.sweep(0, IndexedOverflow.QUANTUM);
        }
        check(last.lookup(code) == 0);
        check(waiting.append(777, 9999, 0, 0, 0));
        check(waiting.lookup(777) == SLOTS - 15);
        check(waiting.lookup(113) == 0);
        for (int i = 0; i < 31; i++) {
            check(q[i].deadline(q[i].lookup(code)) == 1000 + i);
        }
    }

    @Test
    void composedRace() throws Exception {
        var limiter = RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4, 512)
                .withShardCapacity(16384).withSegmentedExactMemory(1024, 1024, 64)
                .withCompactingTagIndex(SLOTS, true).withStagedAdmission(4, 2000).build();
        var key = limiter.bind(new LimitPolicy("key", 1.0 / 64, 1, 60));
        var root = limiter.bindPinned(new LimitPolicy("root", 1, 30000, 60), 1);
        var witness = limiter.bindPinned(new LimitPolicy("witness", 1, 20000, 60), 2);
        var seen = new AtomicIntegerArray(40001);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(4);
        var jobs = new ArrayList<Future<Integer>>();
        try {
            for (int worker = 0; worker < 4; worker++) {
                int offset = worker * 10000;
                jobs.add(pool.submit(() -> {
                    var batch = limiter.newBatch();
                    start.await();
                    int grants = 0;
                    for (int i = 0; i < 40000; i++) {
                        int id = 1 + (offset + i) % 40000;
                        batch.add(key, id);
                        batch.add(root, 1);
                        if (batch.checkNanos(0) == 0) {
                            check(seen.incrementAndGet(id) == 1);
                            grants++;
                        }
                    }
                    return grants;
                }));
            }
            start.countDown();
            int grants = 0;
            for (var job : jobs) {
                grants += job.get(90, java.util.concurrent.TimeUnit.SECONDS);
            }
            check(grants == 30000);
            var batch = limiter.newBatch();
            int retried = 0;
            for (int id = 1; id <= 40000; id++) {
                batch.add(key, id);
                batch.add(witness, 2);
                if (batch.checkNanos(0) == 0) {
                    check(seen.get(id) == 0);
                    retried++;
                }
            }
            check(retried >= 9900);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void everyLiveSubsetOfOnePhysicalBlock() {
        int quantum = IndexedOverflow.QUANTUM;
        var q = new IndexedOverflow.Arena(16, true, true).stripe();
        for (int mask = 0; mask < 65536; mask++) {
            long now = 8L * mask;
            for (int i = 0; i < 16; i++) {
                // Distinct high-bit tags and fractional deadlines test the packed copy.
                int residue = (mask & (1 << i)) == 0 ? 0 : (i + 1) * quantum;
                check(q.append(65535 - i, now + 1, residue, now, 0));
            }
            check(q.append(17, now + 3, 0, now + 1, 0) == (mask != 65535));
            int kept = 0;
            for (int i = 0; i < 16; i++) {
                int hit = q.lookup(65535 - i);
                if ((mask & (1 << i)) == 0) {
                    check(hit == 0);
                } else {
                    check(hit == ++kept);
                    check(q.deadline(hit) == now + 1 && q.residue(hit) == (i + 1) * quantum);
                }
            }
            check(q.lookup(17) == (kept == 16 ? 0 : kept + 1));
            for (int b = 0; b < 32; b++) {
                q.sweep(now + 4, 0);
            }
        }
    }

    @Test
    void renewAndCompactAcrossWrappedBlocks() {
        var arena = new IndexedOverflow.Arena(128, true, true);
        var q = arena.stripe();
        for (int i = 1; i <= 128; i++) {
            check(q.append(i, i <= 48 ? 10 : 20, 0, 0, 0));
        }
        q.sweep(10, 0);
        for (int i = 129; i <= 176; i++) {
            check(q.append(i, 30, 0, 10, 0));
        }
        for (int i = 49; i <= 128; i += 4) {
            check(q.append(i, 40, 1, 20, 0));
        }
        check(q.append(177, 40, 0, 20, 0));
        for (int i = 49; i <= 176; i++) {
            int hit = q.lookup(i);
            if (i >= 129) {
                check(hit > 0 && q.deadline(hit) == 30);
            } else if (i % 4 == 1) {
                check(hit > 0 && q.deadline(hit) == 40 && q.residue(hit) == IndexedOverflow.QUANTUM);
            } else {
                check(hit == 0);
            }
        }
        var peer = arena.stripe();
        for (int i = 1; i <= 48; i++) {
            check(peer.append(i, 99, 0, 20, 0));
        }
        check(!peer.append(49, 99, 0, 20, 0));
        check(q.lookup(177) != 0);
    }

    @Test
    void builderAndBothDirectionsOfRejection() {
        try {
            RatebraidLimiter.builder().withIndexedOverflow(SLOTS, true);
            throw new AssertionError("changed legacy limit");
        } catch (IllegalArgumentException expected) {
            // Existing indexed FIFO retains its 16-bit ID bound.
        }
        var builder = RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4, 32)
                .withShardCapacity(16).withSegmentedExactMemory(4, 4, 4).withCompactingTagIndex(16, true);
        try {
            builder.build();
            throw new AssertionError("missing staging");
        } catch (IllegalArgumentException expected) {
            // No fallback to an unstaged configuration.
        }
        var limiter = builder.withStagedAdmission(2, 1200).build();
        var key = limiter.bind(new LimitPolicy("key", 1, 1, 60));
        var root = limiter.bindPinned(new LimitPolicy("root", 1, 1, 60), 1);
        var tx = limiter.newBatch();
        check(root.checkNanos(1, 0) == 0);
        tx.add(key, 1);
        tx.add(root, 1);
        check(tx.checkNanos(0) > 0);
        check(key.checkNanos(1, 500000000) == 0);
        tx.add(key, 1);
        tx.add(root, 1);
        check(tx.checkNanos(1000000000) > 0);
        check(root.checkNanos(1, 1000000000) == 0);
        RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4, 32)
                .withShardCapacity(16).withSegmentedExactMemory(4, 4, 4)
                .withCompactingTagIndex(16, true).withIndexedOverflow(16, true).build();
    }


    @Test
    void pressureSearchAndOriginTranslation() {
        // Borrow both blocks for bucket zero, then renew non-contiguous lanes.
        var q = new IndexedOverflow.Arena(32, true, true).stripe();
        long limit = 1L << 40;
        for (int i = 1; i <= 32; i++) {
            check(q.append(i, limit - 10, 0, limit - 20, 0));
        }
        for (int i = 1; i <= 32; i += 2) {
            check(q.append(i, limit + 30, 999999999, limit - 10, 0));
        }
        // A different bucket requires a whole block. The live entries can fit in one.
        check(q.append(65537, limit + 2, 0, limit, 0));
        for (int i = 1; i <= 32; i++) {
            int hit = q.lookup(i);
            if (i % 2 == 1) {
                check(hit > 0 && q.deadline(hit) == limit + 31 && q.residue(hit) == 0);
            } else {
                check(hit == 0);
            }
        }
        check(q.lookup(65537) != 0 && q.lookup(65538) == 0);
    }

    @Test
    void failedPlacementStillChargesTheGrantedKey() {
        var limiter = RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4, 32)
                .withShardCapacity(16).withSegmentedExactMemory(4, 4, 4)
                .withCompactingTagIndex(16, true).withStagedAdmission(2, 1200).build();
        var key = limiter.bind(new LimitPolicy("key", 1, 1, 60));
        var root = limiter.bindPinned(new LimitPolicy("root", 1, 256, 60), 1);
        var tx = limiter.newBatch();
        int grants = 0;
        for (int id = 1; id <= 128; id++) {
            tx.add(key, id);
            tx.add(root, 1);
            tx.add(key, id);
            if (tx.checkNanos(0) == 0) {
                grants++;
                check(key.checkNanos(id, 0) > 0);
            }
        }
        // Four private entries plus sixteen tags cannot hold all these debts.
        check(grants > 20);
        for (int i = grants; i < 256; i++) {
            check(root.checkNanos(1, 0) == 0);
        }
        check(root.checkNanos(1, 0) > 0);
    }

}
