package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AsyncPairTest {
    private static final long ONE = LocalPermitEscrow.ONE;

    private static RatebraidLimiter.Builder builder(int n, LongSupplier clock) {
        return RatebraidLimiter.builder().withPolicies(List.of()).withMaxPolicies(2).withAsyncPairEscrow(n)
                .withEscrowClock(clock).withShardCapacity(1024).withSketch(4, 4096);
    }

    private static long check(RatebraidLimiter.AdmissionBatch batch, RatebraidLimiter.Budget route,
                              RatebraidLimiter.Budget user, long key) {
        batch.add(user, key);
        batch.add(route, 42);
        return batch.checkNanos(Long.MAX_VALUE);
    }

    @Test
    void exhaustedWorkerNeverBorrowsAndTransferPreservesAllUnspentCredit() {
        var time = new AtomicLong(Long.MAX_VALUE - ONE / 2);
        var l = builder(4, time::get).build();
        var route = l.bindPinned(new LimitPolicy("route", 32, 32, 60), 42);
        var user = l.bind(new LimitPolicy("user", 1, 64, 60));
        var batch = l.newBatch(0);
        time.addAndGet(ONE);
        for (int i = 0; i < 8; i++) {
            assertEquals(0, check(batch, route, user, 1));
        }
        for (int i = 0; i < 100; i++) {
            assertTrue(check(batch, route, user, 1) > 0);
        }
        assertEquals(0, l.escrowWorkerVisits());
        l.rebalancePairEscrow();
        long visits = l.escrowWorkerVisits();
        assertTrue(visits >= 8 && visits <= 12);
        assertEquals(29 * ONE, l.escrowBalances()[0].cap());
        for (int i = 0; i < 21; i++) {
            assertEquals(0, check(batch, route, user, 1));
        }
        assertTrue(check(batch, route, user, 1) > 0);
        for (int worker = 1; worker < 4; worker++) {
            assertEquals(0, check(l.newBatch(worker), route, user, 1));
        }
        assertEquals(visits, l.escrowWorkerVisits());
        assertEquals(0, l.escrowStats().slowAllowed());
        for (int i = 0; i < 32; i++) {
            assertEquals(0, user.checkNanos(1, 0));
        }
        assertTrue(user.checkNanos(1, 0) > 0);
    }

    @Test
    void unevenFundedCallsAndExhaustedKeysCannotMoveOwnership() {
        var time = new AtomicLong();
        var l = builder(4, time::get).build();
        var route = l.bindPinned(new LimitPolicy("route", 32, 32, 60), 42);
        var user = l.bind(new LimitPolicy("user", 1, 8, 60));
        time.set(ONE);
        var batch = l.newBatch(3);
        for (int i = 0; i < 8; i++) {
            assertEquals(0, check(batch, route, user, 1));
        }
        for (int i = 0; i < 1000; i++) {
            assertTrue(check(batch, route, user, 1) > 0);
        }
        var before = l.escrowBalances();
        l.rebalancePairEscrow();
        assertArrayEquals(before, l.escrowBalances());
        assertEquals(4, l.escrowWorkerVisits());
        assertEquals(0, l.escrowStats().rebalances());
    }

    @Test
    void stalledMaintenanceWriterDoesNotBlockLocalSuccessOrDenial() throws Exception {
        var time = new AtomicLong();
        var armed = new AtomicBoolean();
        var parked = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var l = builder(4, () -> {
            if (armed.compareAndSet(true, false)) {
                parked.countDown();
                try {
                    if (!proceed.await(15, TimeUnit.SECONDS)) {
                        throw new AssertionError("maintenance stalled");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(ex);
                }
            }
            return time.get();
        }).build();
        var route = l.bindPinned(new LimitPolicy("route", 32, 32, 60), 42);
        var user = l.bind(new LimitPolicy("user", 1, 64, 60));
        time.set(ONE);
        var pool = Executors.newFixedThreadPool(2);
        try {
            armed.set(true);
            var pass = pool.submit(l::rebalancePairEscrow);
            assertTrue(parked.await(5, TimeUnit.SECONDS));
            var work = pool.submit(() -> {
                var batch = l.newBatch(0);
                for (int i = 0; i < 8; i++) {
                    assertEquals(0, check(batch, route, user, 1));
                }
                assertTrue(check(batch, route, user, 1) > 0);
                assertEquals(0, check(l.newBatch(1), route, user, 1));
            });
            work.get(5, TimeUnit.SECONDS);
            assertFalse(pass.isDone());
            proceed.countDown();
            pass.get(5, TimeUnit.SECONDS);
        } finally {
            proceed.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void migratingFractionalOwnershipTracksAnIndependentPooledEnvelope() {
        var time = new AtomicLong(Long.MAX_VALUE - ONE / 2);
        var random = new SplittableRandom(874);
        for (int n : new int[]{2, 5, 8, 64}) {
            var l = builder(n, time::get).build();
            var route = l.bindPinned(new LimitPolicy("route", 101.125, 512, 60), 42);
            var user = l.bind(new LimitPolicy("user", 1_000_000, 1_000_000, 60));
            var batches = new RatebraidLimiter.AdmissionBatch[n];
            for (int i = 0; i < n; i++) {
                batches[i] = l.newBatch(i);
            }
            long available = 0;
            for (int k = 0; k < 500; k++) {
                long delta = random.nextLong(100_000_000) / 8 * 8;
                time.addAndGet(delta);
                available = Math.min(512 * ONE, available + delta / 8 * 809);
                long before = l.escrowWorkerVisits();
                for (int j = 0; j < 20; j++) {
                    int worker = j == 0 ? random.nextInt(n) : k % n;
                    if (check(batches[worker], route, user, k) == 0) {
                        available -= ONE;
                        assertTrue(available >= 0);
                    }
                }
                assertEquals(before, l.escrowWorkerVisits());
                l.rebalancePairEscrow();
                assertTrue(l.escrowWorkerVisits() - before <= 3L * n);
                long rate = 0;
                long cap = 0;
                for (var cell : l.escrowBalances()) {
                    rate += cell.rate();
                    cap += cell.cap();
                    assertTrue(cell.credit() >= 0 && cell.credit() <= cell.cap());
                }
                assertEquals(101_125_000_000L, rate);
                assertEquals(512 * ONE, cap);
            }
        }
    }

    @Test
    void overlappingPassesAndAliasedWorkersDebitTheSameAccountExactlyOnce() throws Exception {
        var time = new AtomicLong();
        var l = builder(8, time::get).build();
        var route = l.bindPinned(new LimitPolicy("route", 4096, 4096, 60), 42);
        var user = l.bind(new LimitPolicy("user", 1, 8192, 60));
        time.set(ONE);
        var pool = Executors.newFixedThreadPool(10);
        var start = new CyclicBarrier(10);
        var tasks = new ArrayList<Future<Integer>>();
        try {
            for (int i = 0; i < 10; i++) {
                int w = i;
                tasks.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    if (w >= 8) {
                        for (int k = 0; k < 300; k++) {
                            l.rebalancePairEscrow();
                        }
                        return 0;
                    }
                    var batch = l.newBatch(w % 3);
                    int granted = 0;
                    for (int k = 0; k < 2000; k++) {
                        if (check(batch, route, user, 1) == 0) {
                            granted++;
                        }
                    }
                    return granted;
                }));
            }
            int count = 0;
            for (var task : tasks) {
                count += task.get(20, TimeUnit.SECONDS);
            }
            assertTrue(count > 0 && count <= 4096);
            for (int i = count; i < 8192; i++) {
                assertEquals(0, user.checkNanos(1, 0));
            }
            assertTrue(user.checkNanos(1, 0) > 0);
            assertEquals(count, l.escrowStats().fastAllowed());
            assertEquals(0, l.escrowStats().slowAllowed());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void repeatedDisjointSamplesRestoreEqualSharesUntilTheHotSlotStabilizes() {
        var time = new AtomicLong();
        var l = builder(4, time::get).build();
        var route = l.bindPinned(new LimitPolicy("route", 32, 32, 60), 42);
        var user = l.bind(new LimitPolicy("user", 1000, 1000, 60));
        int[] trace = {0, 1, 2, 3, 3};
        for (int epoch = 0; epoch < trace.length; epoch++) {
            time.addAndGet(ONE);
            int w = trace[epoch];
            var batch = l.newBatch(w);
            for (int i = 0; i < 40; i++) {
                check(batch, route, user, 1);
            }
            l.rebalancePairEscrow();
            boolean unstable = epoch == 2 || epoch == 3;
            for (int i = 0; i < 4; i++) {
                long expected = unstable ? 8 : (i == w ? 29 : 1);
                var cell = l.escrowBalances()[2 * i];
                assertEquals(expected * ONE, cell.rate());
                assertEquals(expected * ONE, cell.cap());
            }
        }
    }

    @Test
    void staticScopeAndBuilderReset() {
        assertThrows(IllegalArgumentException.class,
                () -> builder(4, () -> 0).withLeasedQuotaShare(1).build());
        var l = builder(4, () -> 0).withCertifiedPairEscrow(4).build();
        assertThrows(IllegalStateException.class, l::rebalancePairEscrow);
        var tiny = builder(4, () -> 0).build().bindPinned(new LimitPolicy("small", 20, 4, 60), 42);
        assertFalse(tiny.isEscrowed(42));
    }
}
