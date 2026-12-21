package io.ratebraid.api;

import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PinnedBucketTest {
    @Test
    void exactGridOnly() {
        assertThrows(IllegalArgumentException.class, () -> Ratebraid.pinned(3, Duration.ofSeconds(1), 1, false));
        assertThrows(IllegalArgumentException.class, () -> Ratebraid.pinned(0, Duration.ofSeconds(1), 1, false));
        assertThrows(IllegalArgumentException.class, () -> Ratebraid.pinned(1, Duration.ZERO, 1, true));
        assertThrows(IllegalArgumentException.class, () -> Ratebraid.pinned(1, Duration.ofNanos(-1), 1, false));
        assertThrows(IllegalArgumentException.class, () -> Ratebraid.pinned(1, Duration.ofNanos(1), 0, false));
        assertThrows(IllegalArgumentException.class,
                () -> Ratebraid.pinned(1, Duration.ofNanos(Long.MAX_VALUE), 2, false));
        assertThrows(IllegalArgumentException.class,
                () -> Ratebraid.pinned(1, Duration.ofSeconds(Long.MAX_VALUE), 1, true));
        assertEquals(0, Ratebraid.pinned(1, Duration.ofDays(1), 1, false).checkNanos());
    }

    @Test
    void matchesConservationLedgerAcrossWrap() {
        var rng = new SplittableRandom(8381);
        for (boolean empty : new boolean[]{true, false}) {
            for (int rate : new int[]{1, 25, 10_000, 1_000_000_000}) {
                for (int burst : new int[]{1, 5, 32}) {
                    var time = new AtomicLong(Long.MAX_VALUE - 50);
                    var bucket = new PinnedBucket(rate, Duration.ofSeconds(1), burst, empty, time::get);
                    var ledger = RatebraidLimiter.builder().withPolicies(List.of()).withConservationLedger()
                            .withEmptyStart(empty).build().bindPinned(new LimitPolicy("route", rate, burst, 1), 1);
                    long tick = 1_000_000_000 / rate;
                    for (int i = 0; i < 20_000; i++) {
                        assertEquals(ledger.checkNanos(1, time.get()), bucket.checkNanos());
                        long advance = switch (rng.nextInt(16)) {
                            case 0 -> tick * burst * 3;
                            case 1 -> tick - 1;
                            case 2 -> tick;
                            case 3 -> 1;
                            default -> rng.nextLong(tick);
                        };
                        time.addAndGet(advance);
                    }
                }
            }
        }
    }

    @Test
    void refreshesAfterConcurrentGrantBeforeReturningRetry() {
        var clock = new AtomicLong(0);
        var bucket = new PinnedBucket[1];
        bucket[0] = new PinnedBucket(1, Duration.ofNanos(10), 1, false, () -> {
            long sampled = clock.get();
            if (sampled == 1) {
                clock.set(6);
                assertEquals(0, bucket[0].checkNanos());
                clock.set(9);
            }
            return sampled;
        });
        clock.set(1);
        assertEquals(7, bucket[0].checkNanos());
        clock.set(16);
        assertEquals(0, bucket[0].checkNanos());
    }

    @Test
    void appendsToConcurrentEligibleScheduleAcrossSignedWrap() {
        var clock = new AtomicLong(Long.MAX_VALUE - 6);
        var bucket = new PinnedBucket[1];
        bucket[0] = new PinnedBucket(1, Duration.ofNanos(10), 3, false, () -> {
            long sampled = clock.get();
            if (sampled == Long.MAX_VALUE - 5) {
                clock.set(Long.MAX_VALUE - 2);
                assertEquals(0, bucket[0].checkNanos());
            }
            return sampled;
        });
        clock.set(Long.MAX_VALUE - 5);
        assertEquals(0, bucket[0].checkNanos());
        assertEquals(0, bucket[0].checkNanos());
        assertEquals(10, bucket[0].checkNanos());
    }

    @Test
    void eightWritersRaceOnEveryRefill() throws Exception {
        var time = new AtomicLong(0);
        var bucket = new PinnedBucket(1, Duration.ofNanos(10), 3, false, time::get);
        var before = new CyclicBarrier(8);
        var after = new CyclicBarrier(8, () -> time.addAndGet(10));
        var workers = Executors.newFixedThreadPool(8);
        var results = new ArrayList<Future<long[]>>();
        try {
            for (int i = 0; i < 8; i++) {
                results.add(workers.submit(() -> {
                    var retries = new long[500];
                    for (int j = 0; j < retries.length; j++) {
                        before.await(10, TimeUnit.SECONDS);
                        retries[j] = bucket.checkNanos();
                        after.await(10, TimeUnit.SECONDS);
                    }
                    return retries;
                }));
            }
            var grants = new int[500];
            for (var result : results) {
                long[] retries = result.get(30, TimeUnit.SECONDS);
                for (int j = 0; j < grants.length; j++) {
                    if (retries[j] == 0) {
                        grants[j]++;
                    } else {
                        assertEquals(10, retries[j]);
                    }
                }
            }
            for (int j = 0; j < grants.length; j++) {
                assertEquals(j == 0 ? 3 : 1, grants[j]);
            }
        } finally {
            workers.shutdownNow();
        }
    }
}
