package io.ratebraid.exposure;

import io.ratebraid.exposure.EscrowPlan.Budget;
import io.ratebraid.exposure.ExposureLedger.Charge;
import io.ratebraid.exposure.ExposureLedger.Fence;
import io.ratebraid.exposure.ExposureLedger.Intent;
import io.ratebraid.exposure.ExposureLedger.Usage;
import io.ratebraid.exposure.WeightedEscrow.Ticket;
import io.ratebraid.exposure.WeightedEscrow.Transfer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static io.ratebraid.exposure.ExposureAuthority.Mode.FIXED;
import static io.ratebraid.exposure.ExposureAuthority.Mode.RENEWABLE;
import static io.ratebraid.exposure.ExposureLedger.Outcome.COMMITTED;
import static io.ratebraid.exposure.ExposureLedger.Outcome.DECLINED;
import static io.ratebraid.exposure.ExposureLedger.Outcome.HELD;
import static io.ratebraid.exposure.ExposureLedger.Outcome.RELEASED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WeightedEscrowTest {
    @TempDir
    Path directory;
    private Path a;
    private Path b;
    private KeyPair issuer;
    private KeyPair left;
    private KeyPair right;
    private EscrowPlan plan;
    private Fence first;
    private Fence second;

    @BeforeEach
    void setup() throws Exception {
        a = directory.resolve("a.db");
        b = directory.resolve("b.db");
        var generator = KeyPairGenerator.getInstance("Ed25519");
        issuer = generator.generateKeyPair();
        left = generator.generateKeyPair();
        right = generator.generateKeyPair();
        plan = new EscrowPlan("fleet", List.of(left.getPublic(), right.getPublic()), List.of(
                new Budget("tokens", "token", 101, RENEWABLE), new Budget("gpu", "work", 40, FIXED),
                new Budget("bill", "paise", Long.MAX_VALUE, FIXED)), issuer.getPublic());
        first = WeightedEscrow.initialize(a, plan, 0, "A");
        second = WeightedEscrow.initialize(b, plan, 1, "B");
    }

    private static List<Charge> costs(long tokens) {
        return List.of(new Charge("gpu", "work", 5), new Charge("tokens", "token", tokens),
                new Charge("bill", "paise", 10));
    }

    private Intent request(int shard, long amount) {
        String id = "request";
        while (plan.home(id) != shard) {
            id += "x";
        }
        return new Intent(id, "binding", costs(amount));
    }

    @Test
    void lostTicketHandoffAndInboxReplay() throws Exception {
        var transfer = new Transfer(0, 1, "move", costs(25));
        Intent p = request(1, 70);
        Fence next;
        try (var sender = WeightedEscrow.open(a, plan, 0, first);
             var stale = WeightedEscrow.open(a, plan, 0, first)) {
            sender.send(transfer, left.getPrivate());
            assertEquals(26, sender.balance("tokens").available());
            next = sender.handoff("C");
            assertThrows(IllegalStateException.class, () -> stale.send(transfer, left.getPrivate()));
            assertThrows(IllegalStateException.class, () -> stale.reserve(request(0, 1)));
        }
        Ticket ticket;
        try (var sender = WeightedEscrow.open(a, plan, 0, next)) {
            assertEquals(List.of(transfer), sender.outbox(null, 1));
            assertTrue(sender.outbox("move", 1).isEmpty());
            ticket = sender.send(sender.outbox(null, 1).get(0), left.getPrivate());
            assertEquals(26, sender.balance("tokens").available());
            assertThrows(IllegalArgumentException.class, () -> sender.receive(ticket));
            assertThrows(IllegalArgumentException.class, () -> sender.reserve(p));
            assertThrows(IllegalArgumentException.class, () ->
                    sender.send(new Transfer(0, 1, "move", costs(26)), left.getPrivate()));
        }
        Fence successor;
        try (var receiver = WeightedEscrow.open(b, plan, 1, second)) {
            assertThrows(GeneralSecurityException.class, () ->
                    receiver.receive(new Ticket(new Transfer(0, 1, "move", costs(24)), ticket.signature())));
            assertEquals(50, receiver.balance("tokens").available());
            assertTrue(receiver.receive(ticket));
            assertEquals(HELD, receiver.reserve(p));
            successor = receiver.handoff("D");
        }
        try (var receiver = WeightedEscrow.open(b, plan, 1, successor)) {
            assertFalse(receiver.receive(ticket));
            assertEquals(HELD, receiver.status(p).orElseThrow());
            assertEquals(COMMITTED, receiver.commit(p));
            assertEquals(COMMITTED, receiver.commit(p));
            assertEquals(5, receiver.balance("tokens").available());
            assertEquals(20, receiver.balance("gpu").available());
            assertEquals(10, receiver.balance("bill").spent());
        }
    }

    @Test
    void onlyFreeRightsCanMoveAndRenewalHasOneIssuer() throws Exception {
        try (var sender = WeightedEscrow.open(a, plan, 0, first);
             var receiver = WeightedEscrow.open(b, plan, 1, second)) {
            var p = request(0, 50);
            assertEquals(HELD, sender.reserve(p));
            var t = new Transfer(0, 1, "move", costs(2));
            assertThrows(IllegalArgumentException.class, () -> sender.send(t, left.getPrivate()));
            assertTrue(sender.outbox(null, 10).isEmpty());
            assertEquals(15, sender.balance("gpu").available());
            assertEquals(Long.MAX_VALUE, sender.balance("bill").authorized() + receiver.balance("bill").authorized());
            assertEquals(RELEASED, sender.release(p));
            var extra = new Charge("tokens", "token", 5);
            var grant = WeightedEscrow.approve(plan, "g", extra, issuer.getPrivate());
            assertThrows(IllegalStateException.class, () -> receiver.renew(grant));
            assertThrows(GeneralSecurityException.class, () ->
                    sender.renew(WeightedEscrow.approve(plan, "x", extra, left.getPrivate())));
            assertTrue(sender.renew(grant));
            assertFalse(sender.renew(grant));
            var fixed = WeightedEscrow.approve(plan, "x", new Charge("gpu", "work", 1), issuer.getPrivate());
            assertThrows(IllegalArgumentException.class, () -> sender.renew(fixed));
            assertThrows(ArithmeticException.class, () ->
                    sender.renew(WeightedEscrow.approve(plan, "overflow",
                            new Charge("tokens", "token", Long.MAX_VALUE - 60), issuer.getPrivate())));
            assertEquals(56, sender.balance("tokens").available());
            assertTrue(receiver.receive(sender.send(t, left.getPrivate())));
            assertEquals(DECLINED, receiver.reserve(request(1, 53)));
            assertEquals(25, receiver.balance("gpu").available());
            assertTrue(sender.receive(receiver.send(new Transfer(1, 0, "move", costs(2)), right.getPrivate())));
            assertEquals(56, sender.balance("tokens").available());
        }
    }

    @Test
    void abruptProcessExitBeforeAndAfterCommit() throws Exception {
        var binary = Path.of(System.getProperty("java.home"), "bin", "java");
        for (String point : List.of("partial", "committed")) {
            var child = new ProcessBuilder(binary.toString(), "-cp", System.getProperty("escrow.test.classpath"),
                    CrashWriter.class.getName(), a.toString(), first.book(), point).inheritIO().start();
            try {
                assertTrue(child.waitFor(30, TimeUnit.SECONDS));
                assertEquals(73, child.exitValue());
            } finally {
                child.destroyForcibly();
            }
            try (var reopened = WeightedEscrow.open(a, plan, 0, first)) {
                int delta = point.equals("partial") ? 0 : 1;
                assertEquals(51 - delta, reopened.balance("tokens").available());
                assertEquals(20 - delta, reopened.balance("gpu").available());
                assertEquals(delta, reopened.balance("tokens").held());
                assertEquals(delta, reopened.balance("gpu").held());
            }
        }
    }

    @Test
    void wrongStoreAndDuplicateBootstrapFailClosed() throws Exception {
        assertThrows(IOException.class, () -> WeightedEscrow.initialize(a, plan, 0, "new"));
        assertThrows(IllegalArgumentException.class, () -> WeightedEscrow.open(a, plan, 1, first));
        assertThrows(IllegalStateException.class, () -> WeightedEscrow.open(b, plan, 0, first));
        assertThrows(IllegalArgumentException.class, () -> new Transfer(0, 0, "self", costs(1)));
        assertThrows(IllegalArgumentException.class, () ->
                new EscrowPlan("fleet", List.of(left.getPublic(), left.getPublic()), plan.budgets()));
    }

    @Test
    void refundCanMoveAndSurvivesHandoffAndDelayedDelivery() throws Exception {
        var job = request(0, 50);
        var usage = List.of(new Usage("bill", "paise", 9), new Usage("gpu", "work", 2),
                new Usage("tokens", "token", 45));
        Ticket ticket;
        Fence next;
        try (var hot = WeightedEscrow.open(a, plan, 0, first);
             var cold = WeightedEscrow.open(b, plan, 1, second)) {
            assertEquals(HELD, hot.reserve(job));
            assertEquals(COMMITTED, hot.settle(job, usage));
            assertEquals(COMMITTED, hot.reserve(job));
            var x = hot.sample(1, null);
            var y = cold.sample(1, null);
            assertEquals(45, x.meters().get("tokens").demand());
            assertEquals(0, hot.sample(2, x).meters().get("tokens").demand());
            assertThrows(IllegalArgumentException.class, () -> DemandBalancer.propose(x, cold.sample(2, null)));
            assertTrue(hot.redistribute(x, y, left.getPrivate()).isEmpty());
            ticket = cold.redistribute(y, x, right.getPrivate()).orElseThrow();
            assertTrue(cold.redistribute(y, x, right.getPrivate()).isEmpty());
            assertEquals(6, hot.balance("tokens").available());
            assertEquals(0, cold.balance("tokens").available());
            next = hot.handoff("new");
            assertThrows(IllegalStateException.class, () -> hot.settle(job, usage));
        }
        try (var successor = WeightedEscrow.open(a, plan, 0, next)) {
            assertEquals(usage, successor.settled(job).orElseThrow());
            assertEquals(COMMITTED, successor.settle(job, usage));
            assertThrows(IllegalArgumentException.class, () -> successor.commit(job));
            assertTrue(successor.receive(ticket));
            assertFalse(successor.receive(ticket));
            assertEquals(56, successor.balance("tokens").available());
        }
    }

    @Test
    void staleAdviceCannotSpendHeldRights() throws Exception {
        try (var hot = WeightedEscrow.open(a, plan, 0, first);
             var cold = WeightedEscrow.open(b, plan, 1, second)) {
            var p = request(0, 60);
            assertEquals(DECLINED, hot.reserve(p));
            var x = hot.sample(1, null);
            var y = cold.sample(1, null);
            assertEquals(60, x.meters().get("tokens").demand());
            assertTrue(DemandBalancer.propose(y, x).isPresent());
            assertEquals(HELD, cold.reserve(request(1, 50)));
            assertTrue(cold.redistribute(y, x, right.getPrivate()).isEmpty());
            assertTrue(cold.outbox(null, 10).isEmpty());
            assertEquals(50, cold.balance("tokens").held());
        }
    }

    @Test
    void billionScaleSignalsCannotWrapOrCreateFreeRights() {
        var idle = new DemandBalancer.Meter("units", Long.MAX_VALUE, 0, 1);
        var hot = new DemandBalancer.Meter("units", 0, Long.MAX_VALUE, 3);
        assertEquals(Long.MAX_VALUE - 1, DemandBalancer.donation(idle, hot));
        assertEquals(Long.MAX_VALUE, hot.plus(123, 4).demand());
        assertEquals(0, DemandBalancer.donation(hot, idle));
    }
}
