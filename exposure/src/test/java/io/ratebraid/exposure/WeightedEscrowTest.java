package io.ratebraid.exposure;

import io.ratebraid.exposure.EscrowPlan.Budget;
import io.ratebraid.exposure.ExposureLedger.Charge;
import io.ratebraid.exposure.ExposureLedger.Fence;
import io.ratebraid.exposure.ExposureLedger.Intent;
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
        left = generator.generateKeyPair();
        right = generator.generateKeyPair();
        plan = new EscrowPlan("fleet", List.of(left.getPublic(), right.getPublic()), List.of(
                new Budget("tokens", "token", 101, RENEWABLE), new Budget("gpu", "work", 40, FIXED),
                new Budget("bill", "paise", Long.MAX_VALUE, FIXED)));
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
            assertThrows(IllegalStateException.class, () -> receiver.renew("g", extra));
            assertTrue(sender.renew("g", extra));
            assertFalse(sender.renew("g", extra));
            assertThrows(IllegalArgumentException.class, () -> sender.renew("x", new Charge("gpu", "work", 1)));
            assertThrows(ArithmeticException.class, () ->
                    sender.renew("overflow", new Charge("tokens", "token", Long.MAX_VALUE - 60)));
            assertEquals(56, sender.balance("tokens").available());
            assertTrue(receiver.receive(sender.send(t, left.getPrivate())));
            assertEquals(DECLINED, receiver.reserve(request(1, 53)));
            assertEquals(25, receiver.balance("gpu").available());
            assertTrue(sender.receive(receiver.send(new Transfer(1, 0, "move", costs(2)), right.getPrivate())));
            assertEquals(56, sender.balance("tokens").available());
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
}
