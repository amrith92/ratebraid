package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Regression witnesses for the indexed storage model in formal/pool. */
class IndexedExpiryCertificateTest {
    @Test
    void everyOccupiedPrefixAndExclusiveBoundaryHandoff() {
        var pool = new IndexedOverflow.Arena(4096, true);
        var q = pool.stripe();
        var other = pool.stripe();
        int checks = 0;
        for (int b = 0; b < 32; b++) {
            for (int j = 1; j <= 128; j++) {
                assertTrue(q.append(b << 16 | j, 1000000000L + j, j, j, j), "reachable lane");
                for (int k = 1; k <= j; k++) {
                    int i = q.lookup(b << 16 | k);
                    assertTrue(i > 0 && q.deadline(i) == 1000000000L + k &&
                            q.residue(i) == 3906250, "stored deadline");
                    checks++;
                }
                assertTrue(q.lookup(b << 16 | 65535) == 0, "unused tag");
            }
            assertTrue(!q.append(b << 16 | 129, 1000000129L, 0, 129, 0), "full bucket");
        }
        assertTrue(!other.append(1, 1000000000L, 0, 0, 0), "exclusive arena");
        // Last deadline in each first block has a fractional residue.
        for (int j = 0; j < 32; j++) {
            q.sweep(1000000016L, 3906249);
        }
        assertTrue(!other.append(1, 1000000000L, 0, 0, 0), "premature release");
        for (int j = 0; j < 32; j++) {
            q.sweep(1000000016L, 3906250);
        }
        for (int b = 0; b < 32; b++) {
            assertTrue(q.lookup(b << 16 | 16) == 0 && q.lookup(b << 16 | 17) != 0, "live prefix boundary");
            assertTrue(other.append(b << 16 | 65535, 1000000000L, 0, 0, 0), "handoff");
            assertTrue(other.lookup(b << 16 | 16) == 0, "stale tag");
        }
        assertEquals(264192, checks);
    }

    @Test
    void distinctIdentitiesCanShareOneSpillWitness() {
        var q = new IndexedOverflow.Arena(16, true).stripe();
        int[] first = new int[1 << 21];
        for (int k = 1; k <= first.length + 1; k++) {
            int code = q.fingerprint(k);
            int identifier = code & (first.length - 1);
            if (first[identifier] != 0) {
                int previous = q.fingerprint(first[identifier]);
                assertTrue(q.append(previous, 1000000000L, 0, 0, 0), "witness append");
                assertTrue(q.lookup(code) != 0 && q.deadline(q.lookup(code)) == 1000000000L, "alias");
                assertTrue(first[identifier] < k);
                return;
            }
            first[identifier] = k;
        }
        throw new AssertionError("finite observation bound");
    }

    @Test
    void composedHistoriesAcrossClockWrap() {
        histories(false, false);
        histories(true, false);
    }

    @Test
    void compactingHistoriesAcrossClockWrap() {
        histories(false, true);
        histories(true, true);
    }

    private static void histories(boolean direct, boolean compacting) {
        var builder = RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4, 32)
                .withShardCapacity(16).withSegmentedExactMemory(4, 4, 4).withStagedAdmission(2, 1200);
        var l = (compacting ? builder.withCompactingTagIndex(128, direct)
                : builder.withIndexedOverflow(128, direct)).build();
        var a = l.bind(new LimitPolicy("aligned", .015625, 1, 60));
        var b = l.bind(new LimitPolicy("minute", 1.0 / 60, 1, 60));
        var root = l.bindPinned(new LimitPolicy("root", 1, 1, 60), 1);
        var tx = l.newBatch();
        long[] left = new long[1024], right = new long[1024];
        long clock = 1, rootDue = 0;
        int grants = 0, denials = 0;
        var rng = new SplittableRandom(4631);
        for (int i = 0; i < 200000; i++) {
            int x = rng.nextInt(left.length), y = rng.nextInt(right.length);
            clock += rng.nextLong(2100000000L);
            long now = Long.MAX_VALUE - 512000000000L + clock;
            tx.add(a, x + 1);
            tx.add(root, 1);
            tx.add(b, y + 1);
            if (i % 2 == 0) {
                tx.add(a, x + 1);
            }
            boolean granted = tx.checkNanos(now) == 0;
            if (granted) {
                assertTrue(clock >= left[x] && clock >= right[y] && clock >= rootDue, "unsafe transaction");
                left[x] = clock + 64000000000L;
                right[y] = clock + 60000002401L;
                rootDue = clock + 1000000000L;
                grants++;
            } else {
                // A rejected transaction cannot consume a ready aggregate.
                boolean ready = root.checkNanos(1, now) == 0;
                assertTrue(ready == (clock >= rootDue), "partial aggregate debit");
                if (ready) {
                    rootDue = clock + 1000000000L;
                }
                denials++;
            }
        }
        assertTrue(grants > 0 && denials > 0, "vacuous history");
        assertEquals(200000, grants + denials);
    }
}
