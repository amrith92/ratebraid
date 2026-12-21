package io.ratebraid.core;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RoutePairWaitTest {
    @Test
    void busyRouteJoinsQueueAndReturnsOnlyWithOwnership() throws Exception {
        var route = new PermitLedger(Duration.ofSeconds(1), 0, true, false);
        var worker = new AtomicReference<Thread>();
        var pool = Executors.newSingleThreadExecutor();
        try {
            route.lock.lock();
            try {
                var waiting = pool.submit(() -> {
                    worker.set(Thread.currentThread());
                    route.acquireRoutePair();
                    try {
                        return route.lock.isHeldByCurrentThread();
                    } finally {
                        route.lock.unlock();
                    }
                });
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!route.lock.hasQueuedThreads() && System.nanoTime() - deadline < 0) {
                    Thread.sleep(1);
                }
                assertTrue(route.lock.hasQueuedThreads());
                assertTrue(route.lock.hasQueuedThread(worker.get()));
                assertFalse(waiting.isDone());
                route.lock.unlock();
                assertTrue(waiting.get(5, TimeUnit.SECONDS));
                assertFalse(route.lock.isLocked());
            } finally {
                if (route.lock.isHeldByCurrentThread()) {
                    route.lock.unlock();
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
