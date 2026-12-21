package io.ratebraid.api;

import io.ratebraid.core.adaptive.StaticQuotaPlan;
import io.ratebraid.core.policy.CompiledPolicySet;
import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConservedOwnerTest {
    @TempDir
    Path state;
    private final StaticQuotaPlan plan = StaticQuotaPlan.weighted(Map.of("one", 1L));
    private final CompiledPolicySet policies = new CompiledPolicySet(List.of(new LimitPolicy("p", 1, 1, 1)));

    private static class Request implements Ratebraid.RequestContext {
        public String ip() {
            return "127.0.0.1";
        }

        public String route() {
            return "/";
        }
    }

    private ConservedOwner open(long epoch) throws IOException {
        return ConservedOwner.open(state, "one", epoch, plan, policies);
    }

    // Runs with only the JDK and test class directory, in a separate process.
    public static class Probe {
        public static void main(String[] args) throws IOException {
            try (var file = FileChannel.open(Path.of(args[0]), StandardOpenOption.WRITE)) {
                System.exit(file.tryLock() == null ? 2 : 0);
            }
        }
    }

    private int probe() throws Exception {
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", Path.of(Probe.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
                Probe.class.getName(), state.resolve("one.epoch").toString()).inheritIO().start();
        assertTrue(child.waitFor(10, TimeUnit.SECONDS));
        return child.exitValue();
    }

    @Test
    void duplicateStaleRestartAndCorruption() throws Exception {
        var first = open(7);
        try (first) {
            assertTrue(first.checkNanos(new Request()) > 0);
            assertThrows(IllegalStateException.class, () -> open(8));
            assertEquals(2, probe());
        }
        assertEquals(0, probe());
        first.close();
        assertEquals(Long.MAX_VALUE, first.checkNanos(new Request()));
        assertThrows(IllegalArgumentException.class, () -> open(6));
        assertThrows(IllegalArgumentException.class, () -> open(7));
        try (var next = open(8)) {
            assertTrue(next.checkNanos(new Request()) > 0);
        }
        for (int bytes : List.of(0, 15, 16, 17)) {
            Files.write(state.resolve("one.epoch"), new byte[bytes]);
            assertThrows(IOException.class, () -> open(9));
        }
    }

    @Test
    void expiryDuringAdmissionIsTerminal() throws IOException {
        var clock = new AtomicLong(1);
        try (var owner = ConservedOwner.acquire(state, "one", 1, plan, policies, clock::get, 0, 2)) {
            assertEquals(Long.MAX_VALUE, owner.checkNanos(new Request() {
                public String ip() {
                    assertThrows(IllegalStateException.class, owner::close);
                    clock.set(2);
                    return super.ip();
                }
            }));
            clock.set(1);
            assertFalse(owner.active());
        }
        assertThrows(IllegalArgumentException.class, () -> ConservedOwner.leased(
                state, "one", 2, plan, policies, System.nanoTime(), Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> ConservedOwner.leased(
                state, "one", 2, plan, policies, System.nanoTime(), Duration.ofMinutes(6)));
        try (var owner = ConservedOwner.leased(state, "one", 2, plan, policies,
                System.nanoTime(), Duration.ofMinutes(1))) {
            assertTrue(owner.active());
        }
        assertThrows(IllegalArgumentException.class, () -> ConservedOwner.open(state, "../one", 3, plan, policies));
    }

    @Test
    void closeDrainsDecision() throws Exception {
        var threads = Executors.newFixedThreadPool(2);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var closing = new CountDownLatch(1);
        try (var owner = open(1)) {
            var decision = threads.submit(() -> owner.checkNanos(new Request() {
                public String ip() {
                    entered.countDown();
                    try {
                        assertTrue(release.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                    return super.ip();
                }
            }));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var retired = threads.submit(() -> {
                closing.countDown();
                owner.close();
                return true;
            });
            assertTrue(closing.await(5, TimeUnit.SECONDS));
            assertFalse(retired.isDone());
            assertThrows(IllegalStateException.class, () -> open(2));
            release.countDown();
            assertTrue(decision.get(5, TimeUnit.SECONDS) < Long.MAX_VALUE);
            assertTrue(retired.get(5, TimeUnit.SECONDS));
            assertFalse(owner.active());
        } finally {
            release.countDown();
            threads.shutdownNow();
        }
    }
}
