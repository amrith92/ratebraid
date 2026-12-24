package io.ratebraid.exposure;

import io.ratebraid.exposure.EscrowPlan.Budget;
import io.ratebraid.exposure.ExposureLedger.Charge;
import io.ratebraid.exposure.ExposureLedger.Intent;
import io.ratebraid.exposure.ExposureLedger.Usage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static io.ratebraid.exposure.ExposureAuthority.Mode.FIXED;
import static io.ratebraid.exposure.ExposureLedger.Outcome.COMMITTED;
import static io.ratebraid.exposure.ExposureLedger.Outcome.DECLINED;
import static io.ratebraid.exposure.ExposureLedger.Outcome.HELD;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HybridEscrowTest {
    private final KeyPairGenerator generator = KeyPairGenerator.getInstance("Ed25519");
    private final KeyPair left = generator.generateKeyPair();
    private final KeyPair right = generator.generateKeyPair();
    private final EscrowPlan plan = new EscrowPlan("hybrid", List.of(left.getPublic(), right.getPublic()),
            List.of(new Budget("x", "tokens", 20, FIXED), new Budget("y", "work", 20, FIXED)));

    HybridEscrowTest() throws Exception {
    }

    private Intent job(String id, long x, long y) {
        while (plan.home(id) != 0) {
            id += "x";
        }
        return new Intent(id, "bound", List.of(new Charge("x", "tokens", x), new Charge("y", "work", y)));
    }

    @Test
    void lostReplyReopensWithOneDebit(@TempDir Path dir) throws Exception {
        Path a = dir.resolve("a");
        Path b = dir.resolve("b");
        var first = WeightedEscrow.initialize(a, plan, 0, "west");
        var second = WeightedEscrow.initialize(b, plan, 1, "east");
        var intent = job("transfer", 16, 13);
        try (var x = WeightedEscrow.open(a, plan, 0, first);
             var y = WeightedEscrow.open(b, plan, 1, second)) {
            var h = new HybridEscrow(x, 1, miss -> {
                assertTrue(y.fund(miss, 1, right.getPrivate()).isPresent());
                throw new SQLException("lost response");
            });
            assertThrows(SQLException.class, () -> h.reserve(intent));
            assertEquals(10, x.balance("x").available());
            assertEquals(4, y.balance("x").available());
            assertTrue(x.status(intent).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> h.reserve(job("transfer", 11, 12)));
        }
        try (var x = WeightedEscrow.open(a, plan, 0, first);
             var y = WeightedEscrow.open(b, plan, 1, second)) {
            var calls = new AtomicInteger();
            var h = new HybridEscrow(x, 1, miss -> {
                calls.incrementAndGet();
                return y.fund(miss, 8, right.getPrivate());
            });
            assertEquals(HELD, h.reserve(intent));
            assertEquals(HELD, h.reserve(intent));
            assertEquals(1, calls.get());
            assertEquals(16, x.balance("x").held());
            assertEquals(4, y.balance("x").available());
            assertEquals(1, y.outbox(null, 10).size());
            assertEquals(COMMITTED, h.settle(intent,
                    List.of(new Usage("x", "tokens", 12), new Usage("y", "work", 8))));
            assertEquals(COMMITTED, h.reserve(intent));
            assertEquals(8, x.balance("x").available() + y.balance("x").available());
            assertEquals(12, x.balance("y").available() + y.balance("y").available());
        }
    }

    @Test
    void refusalAndLocalHitsAreFinalWithoutPartialFunding(@TempDir Path dir) throws Exception {
        Path a = dir.resolve("a");
        Path b = dir.resolve("b");
        var first = WeightedEscrow.initialize(a, plan, 0, "west");
        var second = WeightedEscrow.initialize(b, plan, 1, "east");
        try (var x = WeightedEscrow.open(a, plan, 0, first);
             var y = WeightedEscrow.open(b, plan, 1, second)) {
            var calls = new AtomicInteger();
            var h = new HybridEscrow(x, 1, miss -> {
                calls.incrementAndGet();
                return y.fund(miss, 1, right.getPrivate());
            });
            var hit = job("hit", 2, 1);
            assertEquals(HELD, h.reserve(hit));
            h.release(hit);
            assertEquals(0, calls.get());
            var large = job("large", 11, 21);
            assertEquals(DECLINED, h.reserve(large));
            assertEquals(DECLINED, h.reserve(large));
            assertEquals(1, calls.get());
            assertEquals(10, y.balance("x").available());
            assertEquals(10, x.balance("x").available());
            assertTrue(y.outbox(null, 5).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> new HybridEscrow(x, 0, h.peer()));
        }
    }

    @Test
    void duplicateCallsAndConcurrentLocalSpend(@TempDir Path dir) throws Exception {
        Path a = dir.resolve("a");
        Path b = dir.resolve("b");
        var first = WeightedEscrow.initialize(a, plan, 0, "west");
        var second = WeightedEscrow.initialize(b, plan, 1, "east");
        try (var x = WeightedEscrow.open(a, plan, 0, first);
             var y = WeightedEscrow.open(b, plan, 1, second)) {
            var h = new HybridEscrow(x, 1, miss -> y.fund(miss, 1, right.getPrivate()));
            var intent = job("shared", 13, 11);
            var pool = Executors.newFixedThreadPool(2);
            try {
                var one = pool.submit(() -> h.reserve(intent));
                var two = pool.submit(() -> h.reserve(intent));
                assertEquals(HELD, one.get(10, TimeUnit.SECONDS));
                assertEquals(HELD, two.get(10, TimeUnit.SECONDS));
            } finally {
                pool.shutdownNow();
            }
            assertEquals(1, y.outbox(null, 5).size());
            h.release(intent);
            var race = new HybridEscrow(x, 1, miss -> {
                assertEquals(HELD, x.reserve(job("other", 3, 1)));
                return y.fund(miss, 1, right.getPrivate());
            });
            assertEquals(DECLINED, race.reserve(job("racing", 20, 11)));
            assertEquals(3, x.balance("x").held());
            assertEquals(17, x.balance("x").available() + y.balance("x").available());
        }
    }

    @Test
    void pendingPullSurvivesHandoffAtBothEnds(@TempDir Path dir) throws Exception {
        Path a = dir.resolve("a");
        Path b = dir.resolve("b");
        var first = WeightedEscrow.initialize(a, plan, 0, "west");
        var second = WeightedEscrow.initialize(b, plan, 1, "east");
        var intent = job("handoff", 15, 12);
        try (var x = WeightedEscrow.open(a, plan, 0, first);
             var y = WeightedEscrow.open(b, plan, 1, second)) {
            var fake = new WeightedEscrow.Transfer(1, 0, "pull.fake", intent.charges());
            assertThrows(IllegalArgumentException.class, () -> y.send(fake, right.getPrivate()));
            WeightedAdmission old = new HybridEscrow(x, 1, miss -> {
                var ticket = y.fund(miss, 1, right.getPrivate()).orElseThrow();
                assertEquals(ticket, y.send(ticket.transfer(), right.getPrivate()));
                throw new SQLException("lost response");
            });
            assertThrows(SQLException.class, () -> old.reserve(intent));
            assertTrue(old.status(intent).isEmpty());
            try (var u = WeightedEscrow.open(a, plan, 0, x.handoff("nextWest"));
                 var v = WeightedEscrow.open(b, plan, 1, y.handoff("nextEast"))) {
                assertThrows(IllegalStateException.class, () -> old.reserve(intent));
                WeightedAdmission next = new HybridEscrow(u, 1, miss -> v.fund(miss, 1, right.getPrivate()));
                assertEquals(HELD, next.reserve(intent));
                assertEquals(COMMITTED, next.commit(intent));
                assertEquals(COMMITTED, next.status(intent).orElseThrow());
                assertEquals(2, next.settled(intent).orElseThrow().size());
                assertEquals(5, v.balance("x").available());
                assertEquals(1, v.outbox(null, 5).size());
            }
        }
    }

    private Intent donorJob(String id) {
        while (plan.home(id) != 1) {
            id += "x";
        }
        return new Intent(id, "bound", List.of(new Charge("x", "tokens", 10)));
    }

    @Test
    void skipsAreFinalAndProbeRecoversByCount(@TempDir Path dir) throws Exception {
        Path a = dir.resolve("a");
        Path b = dir.resolve("b");
        var first = WeightedEscrow.initialize(a, plan, 0, "west");
        var second = WeightedEscrow.initialize(b, plan, 1, "east");
        var calls = new AtomicInteger();
        try (var x = WeightedEscrow.open(a, plan, 0, first);
             var y = WeightedEscrow.open(b, plan, 1, second)) {
            var h = new HybridEscrow(x, 1, miss -> {
                calls.incrementAndGet();
                return y.fund(miss, 1, right.getPrivate());
            });
            assertThrows(IllegalArgumentException.class, () -> new MissSuppression(h, 0, Duration.ofMillis(5)));
            assertThrows(IllegalArgumentException.class, () -> new MissSuppression(h, 1, Duration.ZERO));
            var gate = new MissSuppression(h, 2, Duration.ofMillis(5), () -> 0L);
            var busy = donorJob("busy");
            assertEquals(HELD, y.reserve(busy));
            assertEquals(DECLINED, gate.reserve(job("start", 12, 8)));
            y.release(busy);
            var skipped = job("skipped", 12, 8);
            assertEquals(DECLINED, gate.reserve(skipped));
            assertEquals(DECLINED, gate.reserve(skipped));
            assertEquals(DECLINED, gate.status(skipped).orElseThrow());
            assertThrows(IllegalArgumentException.class, () -> gate.reserve(job("skipped", 13, 8)));
            var local = job("hit", 1, 1);
            assertEquals(HELD, gate.reserve(local));
            gate.release(local);
            assertEquals(DECLINED, gate.reserve(job("larger", 13, 12)));
            assertEquals(1, calls.get());
            assertEquals(2, gate.suppressed());
            assertEquals(10, x.balance("y").available());
            assertTrue(y.outbox(null, 1).isEmpty());
            var next = job("next", 12, 8);
            assertEquals(HELD, gate.reserve(next));
            assertEquals(2, calls.get());
            assertEquals(COMMITTED, gate.commit(next));
            assertEquals(2, gate.settled(next).orElseThrow().size());
            assertEquals(DECLINED, gate.reserve(skipped));
            assertEquals(2, calls.get());
        }
    }

    @Test
    void expiresAtDeadlineAndIgnoresDelayedReplies(@TempDir Path dir) throws Exception {
        Path a = dir.resolve("a");
        Path b = dir.resolve("b");
        var first = WeightedEscrow.initialize(a, plan, 0, "west");
        var second = WeightedEscrow.initialize(b, plan, 1, "east");
        var now = new AtomicLong(Long.MAX_VALUE - 3);
        var calls = new AtomicInteger();
        try (var x = WeightedEscrow.open(a, plan, 0, first);
             var y = WeightedEscrow.open(b, plan, 1, second)) {
            var h = new HybridEscrow(x, 1, miss -> {
                if (calls.incrementAndGet() == 1) {
                    now.addAndGet(10);
                }
                return y.fund(miss, 1, right.getPrivate());
            });
            var gate = new MissSuppression(h, 15, Duration.ofNanos(10), now::get);
            var busy = donorJob("busy");
            y.reserve(busy);
            assertEquals(DECLINED, gate.reserve(job("slow", 12, 8)));
            assertEquals(DECLINED, gate.reserve(job("fresh", 12, 8)));
            assertEquals(2, calls.get());
            y.release(busy);
            now.addAndGet(9);
            assertEquals(DECLINED, gate.reserve(job("early", 12, 8)));
            now.incrementAndGet();
            var ok = job("deadline", 12, 8);
            assertEquals(HELD, gate.reserve(ok));
            assertEquals(COMMITTED, gate.settle(ok, List.of(new Usage("x", "tokens", 11), new Usage("y", "work", 7))));
            assertEquals(3, calls.get());
            assertEquals(1, gate.suppressed());
        }
    }

    @Test
    void pendingNeverSuppressedAndSmallerDeficitsProbe(@TempDir Path dir) throws Exception {
        Path a = dir.resolve("a");
        Path b = dir.resolve("b");
        var first = WeightedEscrow.initialize(a, plan, 0, "west");
        var second = WeightedEscrow.initialize(b, plan, 1, "east");
        var calls = new AtomicInteger();
        try (var x = WeightedEscrow.open(a, plan, 0, first);
             var y = WeightedEscrow.open(b, plan, 1, second)) {
            var h = new HybridEscrow(x, 1, miss -> {
                var result = y.fund(miss, 1, right.getPrivate());
                if (calls.incrementAndGet() == 1) {
                    throw new SQLException("lost response");
                }
                return result;
            });
            var gate = new MissSuppression(h, 15, Duration.ofSeconds(10));
            var pending = job("lost", 18, 10);
            assertThrows(SQLException.class, () -> gate.reserve(pending));
            assertEquals(DECLINED, gate.reserve(job("short", 15, 10)));
            assertEquals(DECLINED, gate.reserve(job("skip", 18, 10)));
            assertEquals(HELD, gate.reserve(pending));
            assertEquals(1, y.outbox(null, 10).size());
            assertEquals(DECLINED, gate.reserve(job("new", 5, 1)));
            assertEquals(HELD, gate.reserve(job("smaller", 2, 1)));
            assertEquals(5, calls.get());
            assertEquals(1, gate.suppressed());
        }
    }

    @Test
    void onlyNewestRefusalArmsAndAllDimensionsMustMatch(@TempDir Path dir) throws Exception {
        Path a = dir.resolve("a");
        var first = WeightedEscrow.initialize(a, plan, 0, "west");
        try (var x = WeightedEscrow.open(a, plan, 0, first)) {
            var h = new HybridEscrow(x, 1, miss -> {
                throw new AssertionError("unexpected RPC");
            });
            var gate = new MissSuppression(h, 15, Duration.ofSeconds(1), () -> 0L);
            var v = job("both", 2, 3).charges();
            var stale = gate.begin(v);
            var current = gate.begin(v);
            gate.completed(stale, true);
            assertTrue(gate.begin(v) != null);
            gate.completed(current, true);
            var latest = gate.begin(v);
            gate.completed(latest, true);
            assertTrue(gate.begin(List.of(new Charge("x", "tokens", 2))) != null);
            var onlyY = gate.begin(List.of(new Charge("y", "work", 2)));
            gate.completed(onlyY, true);
            assertTrue(gate.begin(v) == null);
            assertTrue(gate.begin(List.of(new Charge("y", "other", 3))) != null);
            assertEquals(1, gate.suppressed());
        }
    }

    @Test
    void sustainedDenialsAndRecoveryAtSeveralArrivalRates(@TempDir Path dir) throws Exception {
        for (int spacing : List.of(0, 1, 5, 30)) {
            Path a = dir.resolve("a" + spacing);
            Path b = dir.resolve("b" + spacing);
            var first = WeightedEscrow.initialize(a, plan, 0, "west");
            var second = WeightedEscrow.initialize(b, plan, 1, "east");
            var time = new AtomicLong();
            var calls = new AtomicInteger();
            try (var x = WeightedEscrow.open(a, plan, 0, first);
                 var y = WeightedEscrow.open(b, plan, 1, second)) {
                var h = new HybridEscrow(x, 1, miss -> {
                    calls.incrementAndGet();
                    return y.fund(miss, 8, right.getPrivate());
                });
                var gate = new MissSuppression(h, 15, Duration.ofMillis(25), time::get);
                var busy = donorJob("held");
                assertEquals(HELD, y.reserve(busy));
                for (int i = 0; i < 257; i++) {
                    assertEquals(DECLINED, gate.reserve(job("no" + i, 12, 8)));
                }
                assertEquals(17, calls.get());
                assertEquals(240, gate.suppressed());
                y.release(busy);
                int expected = spacing == 0 ? 16 : Math.min(16, (25 + spacing - 1) / spacing);
                for (int i = 1; i <= expected; i++) {
                    time.addAndGet(TimeUnit.MILLISECONDS.toNanos(spacing));
                    assertEquals(i == expected ? HELD : DECLINED, gate.reserve(job("yes" + i, 12, 8)));
                }
                assertEquals(18, calls.get());
                assertEquals(12, x.balance("x").held());
                assertEquals(8, x.balance("x").available() + y.balance("x").available());
                System.out.println("RECOVERY_CSV," + spacing + ",257,17,240," + expected);
            }
        }
    }
}
