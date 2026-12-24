package io.ratebraid.exposure;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.ratebraid.exposure.EscrowPlan.Budget;
import io.ratebraid.exposure.ExposureLedger.Charge;
import io.ratebraid.exposure.ExposureLedger.Intent;
import io.ratebraid.exposure.ExposureLedger.Outcome;
import io.ratebraid.exposure.ExposureLedger.Usage;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static io.ratebraid.exposure.ExposureAuthority.Mode.FIXED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Four independent, closed-loop clients. Extra peer latency is in milliseconds. */
@EnabledIfEnvironmentVariable(named = "RATEBRAID_PEER_DELAY", matches = "0|2")
class PeerReplayTest {
    private static final int N = 400;
    private final KeyPair[] keys = new KeyPair[4];
    private final int delay = Integer.parseInt(System.getenv("RATEBRAID_PEER_DELAY"));

    private record Job(Intent intent, List<Usage> use) {
    }

    private record Pending(Job job, long start) {
    }

    private static final class Client {
        private WeightedAdmission ledger;
        private final List<Long> reserve = new ArrayList<>();
        private final List<Long> success = new ArrayList<>();
        private final List<Long> all = new ArrayList<>();
        private final List<Job> jobs = new ArrayList<>();
        private final long[] used = new long[3];
        private int calls;
        private int funded;
        private int coordinated;
        private int peak;
        private int offset;

        void prepare(EscrowPlan plan, int home, int trial) {
            for (int i = 0; jobs.size() < N; i++) {
                String key = "r." + trial + "." + i;
                if (plan.home(key) == home) {
                    int sign = (jobs.size() + trial) % 2 == 0 ? 1 : -1;
                    var intent = new Intent(key, "bind." + key, List.of(new Charge("tokens", "token", 48),
                            new Charge("work", "inference", 5), new Charge("bill", "paise", 10)));
                    jobs.add(new Job(intent, List.of(new Usage("tokens", "token", 32 + sign * 8),
                            new Usage("work", "inference", 3 - sign), new Usage("bill", "paise", 7 + sign))));
                }
            }
        }

        void run(int count, CountDownLatch gate) throws Exception {
            var live = new ArrayDeque<Pending>();
            gate.await();
            for (int i = 0; i < count; i++) {
                Job job = jobs.get(offset++);
                int before = calls;
                long start = System.nanoTime();
                Outcome result = ledger.reserve(job.intent());
                long dt = System.nanoTime() - start;
                reserve.add(dt);
                if (calls != before) {
                    coordinated++;
                    peak = Math.max(peak, calls - before);
                }
                if (result == Outcome.HELD) {
                    live.addLast(new Pending(job, start));
                    if (live.size() == 8) {
                        finish(live.removeFirst());
                    }
                } else {
                    assertEquals(Outcome.DECLINED, result);
                    all.add(dt);
                }
            }
            while (!live.isEmpty()) {
                finish(live.removeFirst());
            }
        }

        void finish(Pending p) throws Exception {
            Job job = p.job();
            Outcome result = ledger.settle(job.intent(), job.use());
            long dt = System.nanoTime() - p.start();
            assertEquals(Outcome.COMMITTED, result);
            all.add(dt);
            success.add(dt);
            for (int i = 0; i < used.length; i++) {
                used[i] += job.use().get(i).amount();
            }
        }
    }

    private static int[] arrivals(String profile, int window) {
        if (profile.equals("balanced")) {
            return new int[]{10, 10, 10, 10};
        }
        if (profile.equals("split")) {
            return new int[]{40, 0, 0, 0};
        }
        if (profile.equals("burst") && window >= 5) {
            return window == 5 ? new int[]{0, 0, 120, 0} : new int[]{2, 14, 2, 2};
        }
        int[] counts = {2, 2, 2, 2};
        counts[profile.equals("reverse") && window >= 6 ? 2 : 0] = 34;
        return counts;
    }

    private static long p99(List<Long> values) {
        Collections.sort(values);
        return values.isEmpty() ? -1 : values.get((int) Math.ceil(values.size() * 0.99) - 1);
    }

    private WeightedAdmission route(Client c, WeightedEscrow[] shards, int i, String mode) {
        boolean single = mode.startsWith("fixed");
        HybridEscrow.Peer rpc = miss -> {
            c.calls++;
            if (delay > 0) {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new SQLException(e);
                }
            }
            int d = miss.donor();
            var answer = single ? shards[d].fund(miss, 8, keys[d].getPrivate())
                    : shards[d].contribute(miss, 8, keys[d].getPrivate());
            if (answer.isPresent()) {
                c.funded++;
            }
            return answer;
        };
        var donors = List.of((i + 1) % 4, (i + 2) % 4, (i + 3) % 4);
        if (single) {
            var h = new HybridEscrow(shards[i], donors.get(0), rpc);
            return mode.equals("fixed") ? h : new MissSuppression(h, 15, Duration.ofMillis(25));
        }
        return new MultiPeerEscrow(shards[i], donors, Integer.parseInt(mode.substring(1)), rpc,
                15, Duration.ofMillis(25));
    }

    // Place each budget at a distinct donor, with all requests arriving on home zero.
    private void split(WeightedEscrow[] shards, List<Budget> limits) throws Exception {
        for (int i = 0; i < limits.size(); i++) {
            int to = i + 1;
            Budget b = limits.get(i);
            for (int j = 0; j < 4; j++) {
                if (j != to) {
                    var charge = new Charge(b.name(), b.unit(), b.initial() / 4);
                    var transfer = new WeightedEscrow.Transfer(j, to, "split." + i + "." + j, List.of(charge));
                    assertTrue(shards[to].receive(shards[j].send(transfer, keys[j].getPrivate())));
                }
            }
        }
    }

    private void replay(Path dir, ExecutorService workers, HikariDataSource pool, int trial, String profile,
                        String mode) throws Exception {
        int cap = profile.equals("overload") ? N / 2 : N;
        var limits = List.of(new Budget("tokens", "token", 32L * cap, FIXED),
                new Budget("work", "inference", 3L * cap, FIXED), new Budget("bill", "paise", 7L * cap, FIXED));
        String name = "p." + trial + "." + profile + "." + mode;
        var plan = new EscrowPlan(name, java.util.Arrays.stream(keys).map(KeyPair::getPublic).toList(), limits);
        var shards = new WeightedEscrow[4];
        var clients = new Client[4];
        ExposureLedger pg = null;
        try {
            if (mode.equals("postgres")) {
                var admin = new ExposureAuthority(pool);
                var f = admin.create(name, "pooled");
                for (var b : limits) {
                    admin.provision(f, b.name(), b.unit(), b.mode(), b.initial());
                }
                pg = new ExposureLedger(pool, f);
            } else {
                for (int i = 0; i < 4; i++) {
                    Path path = dir.resolve(name + "." + i);
                    var fence = WeightedEscrow.initialize(path, plan, i, "owner" + i);
                    shards[i] = WeightedEscrow.open(path, plan, i, fence);
                }
                if (profile.equals("split")) {
                    split(shards, limits);
                }
            }
            for (int i = 0; i < 4; i++) {
                var c = new Client();
                c.prepare(plan, i, trial);
                c.ledger = pg == null ? route(c, shards, i, mode) : pg;
                clients[i] = c;
            }
            for (int window = 0; window < 10; window++) {
                var gate = new CountDownLatch(1);
                int[] sizes = arrivals(profile, window);
                var futures = new ArrayList<Future<?>>();
                for (int j = 0; j < 4; j++) {
                    int index = j;
                    futures.add(workers.submit(() -> {
                        clients[index].run(sizes[index], gate);
                        return true;
                    }));
                }
                gate.countDown();
                for (var future : futures) {
                    future.get();
                }
            }
            audit(trial, profile, mode, clients, limits, shards, pg);
        } finally {
            for (var shard : shards) {
                if (shard != null) {
                    shard.close();
                }
            }
        }
    }

    private void audit(int trial, String profile, String mode, Client[] clients, List<Budget> limits,
                       WeightedEscrow[] shards, ExposureLedger pg) throws SQLException {
        List<Long> reserve = new ArrayList<>();
        List<Long> success = new ArrayList<>();
        List<Long> all = new ArrayList<>();
        int coordinated = 0;
        int calls = 0;
        int peak = 0;
        int funded = 0;
        long skipped = 0;
        long[] used = new long[3];
        for (var c : clients) {
            reserve.addAll(c.reserve);
            success.addAll(c.success);
            all.addAll(c.all);
            calls += c.calls;
            coordinated += c.coordinated;
            peak = Math.max(peak, c.peak);
            funded += c.funded;
            if (c.ledger instanceof MultiPeerEscrow m) {
                skipped += m.suppressed();
            } else if (c.ledger instanceof MissSuppression s) {
                skipped += s.suppressed();
            }
            for (int j = 0; j < used.length; j++) {
                used[j] += c.used[j];
            }
        }
        assertEquals(N, all.size());
        assertEquals(N, reserve.size());
        if (pg != null) {
            coordinated = N;
            calls = N;
            peak = 1;
        }
        assertTrue(peak <= (mode.startsWith("k") ? Integer.parseInt(mode.substring(1)) : 1));
        for (int j = 0; j < used.length; j++) {
            var b = limits.get(j);
            long spent = 0;
            long issued = 0;
            for (int i = 0; i < (pg == null ? 4 : 1); i++) {
                var balance = pg == null ? shards[i].balance(b.name()) : pg.balance(b.name());
                assertEquals(0, balance.held());
                assertTrue(balance.available() >= 0);
                spent += balance.spent();
                issued += balance.authorized();
            }
            assertEquals(b.initial(), issued);
            assertEquals(used[j], spent);
        }
        if (trial > 0) {
            System.out.println("PEER_CSV," + delay + "," + trial + "," + profile + "," + mode + "," + success.size()
                    + "," + used[0] + "," + used[1] + "," + used[2] + "," + coordinated + "," + calls + "," + peak
                    + "," + funded + "," + skipped + "," + p99(reserve) + "," + p99(success) + "," + p99(all));
        }
    }

    @Test
    void fourHomes(@TempDir Path dir) throws Exception {
        var gen = KeyPairGenerator.getInstance("Ed25519");
        for (int i = 0; i < 4; i++) {
            keys[i] = gen.generateKeyPair();
        }
        var workers = Executors.newFixedThreadPool(4);
        try (var server = EmbeddedPostgres.builder().setServerConfig("fsync", "on")
                .setServerConfig("full_page_writes", "on").start()) {
            var config = new HikariConfig();
            config.setDataSource(server.getPostgresDatabase());
            config.setMaximumPoolSize(4);
            try (var pool = new HikariDataSource(config)) {
                try (var in = getClass().getResourceAsStream("/exposure.sql");
                     var c = pool.getConnection(); var s = c.createStatement()) {
                    s.execute(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                }
                var modes = List.of("postgres", "fixed", "fixedQuiet", "k1", "k2", "k3");
                for (int t = 0; t <= 5; t++) {
                    for (String p : List.of("balanced", "skew", "reverse", "burst", "overload", "split")) {
                        for (int j = 0; j < modes.size(); j++) {
                            replay(dir, workers, pool, t, p, modes.get((j + t) % modes.size()));
                        }
                    }
                }
            }
        } finally {
            workers.shutdownNow();
        }
    }
}
