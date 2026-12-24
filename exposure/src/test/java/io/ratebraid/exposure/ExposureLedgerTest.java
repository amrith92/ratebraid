package io.ratebraid.exposure;

import io.ratebraid.exposure.ExposureLedger.Charge;
import io.ratebraid.exposure.ExposureLedger.Fence;
import io.ratebraid.exposure.ExposureLedger.Intent;
import io.ratebraid.exposure.ExposureLedger.Outcome;
import io.ratebraid.exposure.ExposureLedger.Usage;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;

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

class ExposureLedgerTest {
    private static EmbeddedPostgres pg;
    private static DataSource admin;
    private static DataSource worker;
    private ExposureAuthority authority;
    private Fence fence;
    private ExposureLedger ledger;

    @BeforeAll
    static void start() throws Exception {
        pg = EmbeddedPostgres.builder().setServerConfig("fsync", "on").start();
        admin = pg.getPostgresDatabase();
        install(admin, "exposure.sql");
        try (var c = admin.getConnection(); var s = c.createStatement()) {
            s.execute("CREATE ROLE rb_worker LOGIN");
        }
        install(admin, "worker.sql");
        worker = pg.getDatabase("rb_worker", "postgres");
    }

    private static void install(DataSource source, String file) throws Exception {
        try (var in = ExposureLedgerTest.class.getResourceAsStream("/" + file);
             var c = source.getConnection(); var s = c.createStatement()) {
            s.execute(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @AfterAll
    static void stop() throws Exception {
        if (pg != null) {
            pg.close();
        }
    }

    @BeforeEach
    void setup() throws SQLException {
        authority = new ExposureAuthority(admin);
        fence = authority.create(UUID.randomUUID().toString(), "A");
        authority.provision(fence, "count", "requests", FIXED, 50);
        authority.provision(fence, "global", "paise", RENEWABLE, 100);
        authority.provision(fence, "account", "paise", FIXED, 200);
        ledger = new ExposureLedger(worker, fence);
    }

    private static Intent payment(String request, long cost) {
        return new Intent(request, "canonical-v1", List.of(new Charge("count", "requests", 1),
                new Charge("global", "paise", cost), new Charge("account", "paise", cost)));
    }

    @Test
    void weightedAtomicityAndRetryBinding() throws Exception {
        Intent p = payment("p", 70);
        assertTrue(ledger.status(p).isEmpty());
        assertEquals(HELD, ledger.reserve(p));
        assertEquals(HELD, ledger.reserve(new Intent("p", p.binding(),
                List.of(p.charges().get(2), p.charges().get(1), p.charges().get(0)))));
        assertEquals(DECLINED, ledger.reserve(payment("q", 31)));
        assertEquals(49, ledger.balance("count").available());
        assertEquals(130, ledger.balance("account").available());
        assertEquals(70, ledger.balance("global").held());
        assertThrows(IllegalArgumentException.class, () -> ledger.commit(payment("p", 69)));
        assertThrows(IllegalArgumentException.class, () -> ledger.reserve(new Intent("p", "other", p.charges())));
        assertThrows(IllegalStateException.class, () -> ledger.commit(payment("q", 31)));
        assertThrows(IllegalStateException.class, () -> ledger.commit(payment("unknown", 1)));
        assertEquals(COMMITTED, ledger.commit(p));
        assertEquals(COMMITTED, ledger.commit(p));
        assertEquals(COMMITTED, ledger.reserve(p));
        assertThrows(IllegalStateException.class, () -> ledger.release(p));
        assertEquals(70, ledger.balance("global").spent());
        assertEquals(0, ledger.balance("global").held());
    }

    @Test
    void controlPlaneAndOverflow() throws Exception {
        Charge increase = new Charge("global", "paise", 35);
        Intent declined = payment("old", 101);
        assertEquals(DECLINED, ledger.reserve(declined));
        var unauthorized = new ExposureAuthority(worker);
        assertThrows(SQLException.class, () -> unauthorized.renew(fence, "g", increase));
        assertThrows(SQLException.class, () -> unauthorized.transfer(fence, "B"));
        assertThrows(IllegalArgumentException.class, () ->
                authority.renew(fence, "g", new Charge("account", "paise", 5)));
        assertTrue(authority.renew(fence, "g", increase));
        assertFalse(authority.renew(fence, "g", increase));
        assertThrows(IllegalArgumentException.class, () ->
                authority.renew(fence, "g", new Charge("global", "paise", 1)));
        assertThrows(ArithmeticException.class, () ->
                authority.renew(fence, "max", new Charge("global", "paise", Long.MAX_VALUE)));
        assertEquals(135, ledger.balance("global").authorized());
        assertEquals(DECLINED, ledger.reserve(declined));
        assertEquals(HELD, ledger.reserve(payment("new", 135)));
        assertEquals(RELEASED, ledger.release(payment("new", 135)));
        assertEquals(RELEASED, ledger.release(payment("new", 135)));
        assertEquals(135, ledger.balance("global").available());
        assertThrows(IllegalStateException.class, () -> ledger.commit(payment("new", 135)));
        authority.provision(fence, "big", "units", FIXED, Long.MAX_VALUE);
        var max = new Intent("max", "ref", List.of(new Charge("big", "units", Long.MAX_VALUE)));
        assertEquals(HELD, ledger.reserve(max));
        assertEquals(COMMITTED, ledger.commit(max));
        assertEquals(0, ledger.balance("big").available());
    }

    @Test
    void malformedInputFailsClosed() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> payment("bad", 0));
        assertThrows(IllegalArgumentException.class, () -> payment("bad", -1));
        assertThrows(IllegalArgumentException.class, () -> payment(" ", 1));
        assertThrows(IllegalArgumentException.class, () -> new Intent("p", "b", List.of()));
        Charge count = new Charge("count", "requests", 1);
        assertThrows(IllegalArgumentException.class, () -> new Intent("p", "b", List.of(count, count)));
        assertThrows(IllegalArgumentException.class, () -> ledger.reserve(
                new Intent("p", "b", List.of(count, new Charge("global", "USD", 3)))));
        assertThrows(IllegalArgumentException.class, () -> ledger.reserve(
                new Intent("p", "b", List.of(count, new Charge("missing", "USD", 3)))));
        assertThrows(SQLException.class, () -> authority.provision(fence, "count", "requests", FIXED, 100));
        assertEquals(50, ledger.balance("count").available());
    }

    @Test
    void handoffPreservesHoldsAndFencesEveryMutation() throws Exception {
        var p = payment("p", 90);
        ledger.reserve(p);
        var next = authority.transfer(fence, "B");
        assertEquals(next, authority.transfer(fence, "B"));
        assertThrows(IllegalStateException.class, () -> authority.transfer(fence, "C"));
        assertThrows(IllegalStateException.class, () -> ledger.reserve(p));
        assertThrows(IllegalStateException.class, () -> ledger.commit(p));
        assertThrows(IllegalStateException.class, () -> ledger.release(p));
        assertThrows(IllegalStateException.class, () ->
                authority.renew(fence, "late", new Charge("global", "paise", 1)));
        var successor = new ExposureLedger(worker, next);
        assertEquals(DECLINED, successor.reserve(payment("q", 11)));
        assertEquals(COMMITTED, successor.commit(p));
        var back = authority.transfer(next, "A");
        assertThrows(IllegalStateException.class, () -> ledger.reserve(payment("r", 1)));
        assertEquals(10, new ExposureLedger(worker, back).balance("global").available());
    }

    @Test
    void concurrentOverlappingRequestsAndDuplicates() throws Exception {
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(8);
        try {
            var results = new ArrayList<Future<Outcome>>();
            for (int i = 0; i < 40; i++) {
                Intent p = payment("p" + (i % 20), 10);
                results.add(pool.submit(() -> {
                    start.await();
                    var client = new ExposureLedger(worker, fence);
                    return client.reserve(p) == DECLINED ? DECLINED : client.commit(p);
                }));
            }
            start.countDown();
            int successes = 0;
            for (var result : results) {
                if (result.get() == COMMITTED) {
                    successes++;
                }
            }
            assertEquals(20, successes);
            assertEquals(100, ledger.balance("global").spent());
            assertEquals(10, ledger.balance("count").spent());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void rotatingIdentitiesStillConsumeTheSameAggregate() throws Exception {
        for (int i = 0; i < 4; i++) {
            String payer = "payer." + i;
            String recipient = "recipient." + i;
            authority.provision(fence, payer, "paise", FIXED, 100);
            authority.provision(fence, recipient, "paise", FIXED, 100);
            var p = new Intent("tx." + i, "binding." + i, List.of(
                    new Charge("count", "requests", 1), new Charge(payer, "paise", 30),
                    new Charge(recipient, "paise", 30), new Charge("global", "paise", 30)));
            if (i < 3) {
                assertEquals(HELD, ledger.reserve(p));
                ledger.commit(p);
            } else {
                assertEquals(DECLINED, ledger.reserve(p));
                assertEquals(100, ledger.balance(payer).available());
                assertEquals(100, ledger.balance(recipient).available());
            }
        }
        assertEquals(90, ledger.balance("global").spent());
        assertEquals(3, ledger.balance("count").spent());
    }

    @Test
    void transferRacingCommitLeavesExactlyOneDebit() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 8; i++) {
                var p = payment("race." + i, 10);
                Fence before = fence;
                var previous = new ExposureLedger(worker, before);
                assertEquals(HELD, previous.reserve(p));
                var start = new CountDownLatch(1);
                var attempt = pool.submit(() -> {
                    start.await();
                    try {
                        return previous.commit(p);
                    } catch (IllegalStateException stale) {
                        assertEquals("stale owner", stale.getMessage());
                        return HELD;
                    }
                });
                var handoff = pool.submit(() -> {
                    start.await();
                    return authority.transfer(before, before.owner().equals("A") ? "B" : "A");
                });
                start.countDown();
                fence = handoff.get();
                var successor = new ExposureLedger(worker, fence);
                assertEquals(attempt.get(), successor.status(p).orElseThrow());
                assertThrows(IllegalStateException.class, () -> previous.commit(p));
                assertEquals(COMMITTED, successor.commit(p));
                assertEquals(10L * (i + 1), successor.balance("global").spent());
                assertEquals(0, successor.balance("global").held());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void sqlFailureAfterFirstDebitRollsBackWholeReservation() throws Exception {
        String book = fence.book();
        try (var c = admin.getConnection(); var s = c.createStatement()) {
            s.execute("ALTER TABLE rb_budget ADD CONSTRAINT test_fault CHECK (book_id <> '" + book
                    + "' OR budget_id <> 'global' OR held = 0)");
            try {
                assertThrows(SQLException.class, () -> ledger.reserve(payment("p", 50)));
                assertTrue(ledger.status(payment("p", 50)).isEmpty());
                assertEquals(200, ledger.balance("account").available());
                assertEquals(50, ledger.balance("count").available());
            } finally {
                s.execute("ALTER TABLE rb_budget DROP CONSTRAINT test_fault");
            }
        }
        assertEquals(HELD, ledger.reserve(payment("p", 50)));
    }

    @Test
    void persistentHoldsAndCommitsSurviveDatabaseRestarts(@TempDir Path directory) throws Exception {
        var builder = EmbeddedPostgres.builder().setDataDirectory(directory.toFile())
                .setCleanDataDirectory(false).setServerConfig("fsync", "on");
        var p = new Intent("p", "ref", List.of(new Charge("cash", "paise", 99)));
        Fence owner;
        try (var first = builder.start()) {
            DataSource db = first.getPostgresDatabase();
            install(db, "exposure.sql");
            var control = new ExposureAuthority(db);
            owner = control.create("test", "A");
            control.provision(owner, "cash", "paise", FIXED, 100);
            new ExposureLedger(db, owner).reserve(p);
        }
        try (var second = builder.start()) {
            var reopened = new ExposureLedger(second.getPostgresDatabase(), owner);
            assertEquals(HELD, reopened.reserve(p));
            assertEquals(COMMITTED, reopened.commit(p));
        }
        try (var third = builder.start()) {
            var reopened = new ExposureLedger(third.getPostgresDatabase(), owner);
            assertEquals(COMMITTED, reopened.commit(p));
            assertEquals(1, reopened.balance("cash").available());
        }
    }

    @Test
    void actualUsageIsExactCompleteAndIdempotent() throws Exception {
        Intent p = payment("meter", 90);
        var count = new Usage("count", "requests", 1);
        var zero = new Usage("account", "paise", 0);
        var global = new Usage("global", "paise", 30);
        assertEquals(HELD, ledger.reserve(p));
        assertThrows(IllegalArgumentException.class, () -> new Usage("count", "requests", -1));
        assertThrows(IllegalArgumentException.class, () -> ledger.settle(p, List.of(count, zero)));
        assertThrows(IllegalArgumentException.class, () -> ledger.settle(p, List.of(count, count, global)));
        assertThrows(IllegalArgumentException.class, () ->
                ledger.settle(p, List.of(count, zero, new Usage("global", "tokens", 30))));
        assertThrows(IllegalArgumentException.class, () ->
                ledger.settle(p, List.of(count, zero, new Usage("global", "paise", 91))));
        assertTrue(ledger.settled(p).isEmpty());
        assertEquals(90, ledger.balance("account").held());
        assertEquals(COMMITTED, ledger.settle(p, List.of(global, count, zero)));
        assertEquals(COMMITTED, ledger.settle(p, List.of(zero, count, global)));
        assertEquals(List.of(zero, count, global), ledger.settled(p).orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> ledger.commit(p));
        assertThrows(IllegalStateException.class, () -> ledger.release(p));
        assertEquals(200, ledger.balance("account").available());
        assertEquals(70, ledger.balance("global").available());
        assertEquals(1, ledger.balance("count").spent());
    }

    @Test
    void settlementFaultRollsBackReceiptAndRefund() throws Exception {
        var p = payment("fault", 70);
        var costs = List.of(new Usage("account", "paise", 10), new Usage("count", "requests", 0),
                new Usage("global", "paise", 12));
        ledger.reserve(p);
        try (var c = admin.getConnection(); var s = c.createStatement()) {
            s.execute("ALTER TABLE rb_charge ADD CONSTRAINT settle_fault CHECK (book_id <> '" + fence.book()
                    + "' OR budget_id <> 'global' OR actual IS NULL)");
            try {
                assertThrows(SQLException.class, () -> ledger.settle(p, costs));
                assertEquals(HELD, ledger.status(p).orElseThrow());
                assertTrue(ledger.settled(p).isEmpty());
                assertEquals(70, ledger.balance("account").held());
                assertEquals(0, ledger.balance("account").spent());
                assertEquals(1, ledger.balance("count").held());
            } finally {
                s.execute("ALTER TABLE rb_charge DROP CONSTRAINT settle_fault");
            }
        }
        assertEquals(COMMITTED, ledger.settle(p, costs));
    }
}
