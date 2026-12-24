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
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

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
}
