package io.ratebraid.exposure;

import io.ratebraid.exposure.EscrowPlan.Budget;
import io.ratebraid.exposure.ExposureLedger.Charge;
import io.ratebraid.exposure.ExposureLedger.Intent;
import io.ratebraid.exposure.WeightedEscrow.Ticket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static io.ratebraid.exposure.ExposureAuthority.Mode.FIXED;
import static io.ratebraid.exposure.ExposureLedger.Outcome.COMMITTED;
import static io.ratebraid.exposure.ExposureLedger.Outcome.DECLINED;
import static io.ratebraid.exposure.ExposureLedger.Outcome.HELD;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MultiPeerEscrowTest {
    @TempDir
    Path dir;
    private final KeyPair[] keys = new KeyPair[4];
    private final WeightedEscrow[] shards = new WeightedEscrow[4];
    private final List<Integer> donors = List.of(1, 2, 3);
    private final List<Integer> calls = new ArrayList<>();
    private EscrowPlan plan;

    @BeforeEach
    void setup() throws Exception {
        var gen = KeyPairGenerator.getInstance("Ed25519");
        for (int i = 0; i < 4; i++) {
            keys[i] = gen.generateKeyPair();
        }
        plan = new EscrowPlan("multi", Arrays.stream(keys).map(KeyPair::getPublic).toList(),
                List.of(new Budget("x", "token", 40, FIXED), new Budget("y", "work", 40, FIXED)));
        for (int i = 0; i < 4; i++) {
            var path = dir.resolve("shard" + i);
            var fence = WeightedEscrow.initialize(path, plan, i, "owner" + i);
            shards[i] = WeightedEscrow.open(path, plan, i, fence);
        }
    }

    @AfterEach
    void close() throws Exception {
        for (var shard : shards) {
            if (shard != null) {
                shard.close();
            }
        }
    }

    private Intent job(int home, String id, int x, int y) {
        while (plan.home(id) != home) {
            id += "x";
        }
        return new Intent(id, "bound", List.of(new Charge("x", "token", x), new Charge("y", "work", y)));
    }

    private Optional<Ticket> offer(HybridEscrow.Miss m) throws SQLException, GeneralSecurityException {
        calls.add(m.donor());
        return shards[m.donor()].contribute(m, 1, keys[m.donor()].getPrivate());
    }

    private void audit() throws SQLException {
        for (String id : List.of("x", "y")) {
            long sum = 0;
            for (var shard : shards) {
                var b = shard.balance(id);
                assertTrue(b.available() >= 0);
                sum += b.available() + b.held() + b.spent();
            }
            assertEquals(40, sum);
        }
    }

    @Test
    void validatesAndStopsEarly() throws Exception {
        for (var invalid : List.of(List.of(1, 1), List.of(0, 1))) {
            assertThrows(IllegalArgumentException.class,
                    () -> new MultiPeerEscrow(shards[0], invalid, 2, this::offer));
        }
        assertThrows(IllegalArgumentException.class,
                () -> new MultiPeerEscrow(shards[0], donors, 4, this::offer));
        assertThrows(IllegalArgumentException.class,
                () -> new MultiPeerEscrow(shards[0], donors, 2, this::offer, 0, Duration.ZERO));
        var h = new MultiPeerEscrow(shards[0], donors, 3, this::offer);
        var hit = job(0, "hit", 3, 2);
        assertEquals(HELD, h.reserve(hit));
        h.release(hit);
        assertTrue(calls.isEmpty());
        var miss = job(0, "miss", 12, 9);
        assertEquals(HELD, h.reserve(miss));
        assertEquals(COMMITTED, h.commit(miss));
        assertEquals(COMMITTED, h.status(miss).orElseThrow());
        assertEquals(2, h.settled(miss).orElseThrow().size());
        assertEquals(List.of(1), calls);
        audit();
    }

    @Test
    void combinesComplementaryDimensionsWithoutPartialHolds() throws Exception {
        assertEquals(HELD, shards[1].reserve(job(1, "one", 1, 10)));
        assertEquals(HELD, shards[2].reserve(job(2, "two", 10, 1)));
        var h = new MultiPeerEscrow(shards[0], donors, 2, m -> {
            if (m.donor() == 2) {
                assertEquals(List.of(new Charge("y", "work", 7)), m.shortfall());
                assertEquals(0, shards[0].balance("x").held());
                assertEquals(10, shards[0].balance("x").available());
            }
            return offer(m);
        });
        var req = job(0, "pair", 18, 17);
        assertEquals(HELD, h.reserve(req));
        assertEquals(List.of(1, 2), calls);
        assertEquals(COMMITTED, h.settle(req, List.of(new ExposureLedger.Usage("x", "token", 14),
                new ExposureLedger.Usage("y", "work", 11))));
        assertEquals(4, shards[0].balance("x").available());
        assertEquals(6, shards[0].balance("y").available());
        audit();
    }

    @Test
    void incompleteGroupDeclinesAndNextGroupCompletes() throws Exception {
        var h = new MultiPeerEscrow(shards[0], donors, 2, this::offer);
        var large = job(0, "large", 38, 9);
        assertEquals(DECLINED, h.reserve(large));
        assertEquals(30, shards[0].balance("x").available());
        assertEquals(0, shards[0].balance("y").held());
        assertEquals(DECLINED, h.reserve(large));
        assertEquals(List.of(1, 2), calls);
        reopen();
        var next = new MultiPeerEscrow(shards[0], donors, 2, this::offer);
        assertEquals(HELD, next.reserve(job(0, "fresh", 38, 9)));
        assertEquals(List.of(1, 2, 3), calls);
        audit();
    }

    private void reopen() throws Exception {
        for (int i = 0; i < 4; i++) {
            var fence = shards[i].handoff("replacement" + i);
            shards[i].close();
            shards[i] = WeightedEscrow.open(dir.resolve("shard" + i), plan, i, fence);
        }
    }

    @Test
    void ambiguousSecondReplyPinsGroupAcrossHandoff() throws Exception {
        var req = job(0, "lost", 25, 25);
        var h = new MultiPeerEscrow(shards[0], donors, 2, m -> {
            var answer = offer(m);
            if (m.donor() == 2) {
                throw new SQLException("lost second reply");
            }
            return answer;
        });
        assertThrows(SQLException.class, () -> h.reserve(req));
        assertTrue(h.status(req).isEmpty());
        assertEquals(10, shards[0].balance("x").available());
        reopen();
        var changed = new MultiPeerEscrow(shards[0], List.of(2, 1, 3), 2, this::offer);
        assertThrows(IllegalArgumentException.class, () -> changed.reserve(req));
        var single = new HybridEscrow(shards[0], 1, this::offer);
        assertThrows(IllegalArgumentException.class, () -> single.reserve(req));
        var recovered = new MultiPeerEscrow(shards[0], donors, 2, this::offer);
        assertThrows(IllegalArgumentException.class, () -> recovered.reserve(job(0, "lost", 26, 25)));
        assertEquals(HELD, recovered.reserve(req));
        assertEquals(List.of(1, 2, 1, 2), calls);
        for (int i : donors) {
            assertEquals(i == 3 ? 0 : 1, shards[i].outbox(null, 2).size());
        }
        audit();
    }

    @Test
    void racingLocalSpendIsRechecked() throws Exception {
        var h = new MultiPeerEscrow(shards[0], donors, 2, m -> {
            if (m.donor() == 2) {
                assertEquals(HELD, shards[0].reserve(job(0, "other", 4, 2)));
            }
            return offer(m);
        });
        assertEquals(DECLINED, h.reserve(job(0, "racing", 25, 23)));
        assertEquals(4, shards[0].balance("x").held());
        assertEquals(2, shards[0].balance("y").held());
        audit();
    }

    @Test
    void duplicateRequestsOnlyCreditEachSenderOnce() throws Exception {
        var h = new MultiPeerEscrow(shards[0], donors, 2,
                m -> shards[m.donor()].contribute(m, 1, keys[m.donor()].getPrivate()));
        var req = job(0, "same", 26, 23);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> h.reserve(req));
            var b = pool.submit(() -> h.reserve(req));
            assertEquals(HELD, a.get(10, TimeUnit.SECONDS));
            assertEquals(HELD, b.get(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertEquals(26, shards[0].balance("x").held());
        assertEquals(1, shards[1].outbox(null, 10).size());
        assertEquals(1, shards[2].outbox(null, 10).size());
        audit();
    }

    @Test
    void tightRotationAndExpiry() throws Exception {
        var now = new AtomicLong();
        var h = new MultiPeerEscrow(shards[0], donors, 2, this::offer, 2, Duration.ofNanos(10), now::get);
        for (int i : donors) {
            assertEquals(HELD, shards[i].reserve(job(i, "busy" + i, 10, 10)));
        }
        for (int i = 0; i < 2; i++) {
            assertEquals(DECLINED, h.reserve(job(0, "cold" + i, 14, 14)));
        }
        shards[3].release(job(3, "busy3", 10, 10));
        for (int i = 1; i <= 6; i++) {
            assertEquals(i == 6 ? HELD : DECLINED, h.reserve(job(0, "new" + i, 14, 14)));
        }
        assertEquals(4, h.suppressed());
        assertEquals(List.of(1, 2, 3, 1, 2, 3), calls);
        shards[2].release(job(2, "busy2", 10, 10));
        now.set(10);
        assertEquals(HELD, h.reserve(job(0, "expires", 5, 5)));
        assertEquals(List.of(1, 2, 3, 1, 2, 3, 1, 2), calls);
        audit();
    }
}
