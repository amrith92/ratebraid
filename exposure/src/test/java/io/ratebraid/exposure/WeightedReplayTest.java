package io.ratebraid.exposure;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.ratebraid.exposure.EscrowPlan.Budget;
import io.ratebraid.exposure.ExposureLedger.Charge;
import io.ratebraid.exposure.ExposureLedger.Intent;
import io.ratebraid.exposure.ExposureLedger.Outcome;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.stream.LongStream;

import static io.ratebraid.exposure.ExposureAuthority.Mode.FIXED;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Paired, closed-loop durability smoke test. No timing thresholds on shared runners. */
class WeightedReplayTest {
    private static final int N = 400;
    private final List<Budget> budgets = List.of(new Budget("tokens", "token", 32L * N, FIXED),
            new Budget("inference", "work", 3L * N, FIXED), new Budget("bill", "paise", 7L * N, FIXED));

    private interface Client {
        boolean run(Intent intent) throws Exception;
    }

    private record Sample(long[] all, long[] success) {
    }

    private static List<Charge> vector(long n) {
        return List.of(new Charge("tokens", "token", 32 * n), new Charge("inference", "work", 3 * n),
                new Charge("bill", "paise", 7 * n));
    }

    private static List<Intent> trace(EscrowPlan plan, int home, int size) {
        var list = new ArrayList<Intent>();
        for (int i = 0; list.size() < size; i++) {
            String key = "r" + i;
            if (plan.home(key) == home) {
                int sign = list.size() % 2 == 0 ? 1 : -1;
                list.add(new Intent(key, "digest." + key, List.of(new Charge("tokens", "token", 32 + 8 * sign),
                        new Charge("inference", "work", 3 - sign), new Charge("bill", "paise", 7 + sign))));
            }
        }
        return list;
    }

    private static Sample run(List<Intent> trace, Client client, CountDownLatch ready,
                              CountDownLatch go) throws Exception {
        long[] all = new long[trace.size()];
        long[] success = new long[trace.size()];
        int ok = 0;
        ready.countDown();
        go.await();
        for (int i = 0; i < all.length; i++) {
            long start = System.nanoTime();
            boolean accepted = client.run(trace.get(i));
            all[i] = System.nanoTime() - start;
            if (accepted) {
                success[ok++] = all[i];
            }
        }
        return new Sample(all, Arrays.copyOf(success, ok));
    }

    private static long percentile(long[] sorted, double p) {
        return sorted[(int) Math.ceil(sorted.length * p) - 1];
    }

    private static void measure(int trial, int hot, String mode, List<Intent> left, List<Intent> right,
                                Client first, Client second, long movement) throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            var ready = new CountDownLatch(2);
            var go = new CountDownLatch(1);
            var a = pool.submit(() -> run(left, first, ready, go));
            var b = pool.submit(() -> run(right, second, ready, go));
            ready.await();
            long start = System.nanoTime();
            go.countDown();
            Sample x = a.get();
            Sample y = b.get();
            long elapsed = System.nanoTime() - start;
            long[] all = LongStream.concat(Arrays.stream(x.all()), Arrays.stream(y.all())).sorted().toArray();
            long[] good = LongStream.concat(Arrays.stream(x.success()), Arrays.stream(y.success())).sorted().toArray();
            int expected = mode.equals("static") ? N / 2 + N - hot : N;
            assertEquals(expected, good.length);
            if (trial > 0) {
                System.out.println("WEIGHTED_CSV," + trial + "," + hot + "," + mode + "," + good.length
                        + "," + elapsed + "," + movement + "," + percentile(all, 0.5) + "," + percentile(all, 0.99)
                        + "," + percentile(good, 0.5) + "," + percentile(good, 0.99));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static boolean execute(WeightedEscrow shard, Intent p) throws Exception {
        return shard.reserve(p) == Outcome.HELD && shard.commit(p) == Outcome.COMMITTED;
    }

    private void compare(Path dir, HikariDataSource pool, KeyPair[] keys, int trial, int hot, String mode)
            throws Exception {
        String name = "run." + trial + "." + hot + "." + mode;
        var plan = new EscrowPlan(name, List.of(keys[0].getPublic(), keys[1].getPublic()), budgets);
        var left = trace(plan, 0, hot);
        var right = trace(plan, 1, N - hot);
        if (mode.equals("postgres")) {
            var control = new ExposureAuthority(pool);
            var owner = control.create(name, "service");
            for (Budget b : budgets) {
                control.provision(owner, b.name(), b.unit(), b.mode(), b.initial());
            }
            var ledger = new ExposureLedger(pool, owner);
            Client client = p -> ledger.reserve(p) == Outcome.HELD && ledger.commit(p) == Outcome.COMMITTED;
            measure(trial, hot, mode, left, right, client, client, 0);
            for (Budget b : budgets) {
                assertEquals(b.initial(), ledger.balance(b.name()).spent());
            }
            return;
        }
        if (mode.equals("single")) {
            var single = new EscrowPlan(name, List.of(keys[0].getPublic()), budgets);
            Path file = dir.resolve(name + ".single");
            var one = WeightedEscrow.initialize(file, single, 0, "local");
            try (var store = WeightedEscrow.open(file, single, 0, one)) {
                Client client = p -> execute(store, p);
                measure(trial, hot, mode, left, right, client, client, 0);
                for (Budget budget : budgets) {
                    assertEquals(budget.initial(), store.balance(budget.name()).spent());
                }
            }
            return;
        }
        Path a = dir.resolve(name + ".a");
        Path b = dir.resolve(name + ".b");
        var first = WeightedEscrow.initialize(a, plan, 0, "a");
        var second = WeightedEscrow.initialize(b, plan, 1, "b");
        try (var x = WeightedEscrow.open(a, plan, 0, first);
             var y = WeightedEscrow.open(b, plan, 1, second)) {
            long movement = 0;
            if (mode.equals("planned")) {
                var move = new WeightedEscrow.Transfer(1, 0, "move", vector(hot - N / 2));
                long start = System.nanoTime();
                x.receive(y.send(move, keys[1].getPrivate()));
                movement = System.nanoTime() - start;
            }
            measure(trial, hot, mode, left, right, p -> execute(x, p), p -> execute(y, p), movement);
            for (Budget budget : budgets) {
                var one = x.balance(budget.name());
                var two = y.balance(budget.name());
                assertEquals(budget.initial(), one.authorized() + two.authorized());
                assertEquals(0, one.held() + two.held());
                assertEquals(budget.initial() * (mode.equals("static") ? N / 2 + N - hot : N) / N,
                        one.spent() + two.spent());
            }
        }
    }

    @Test
    void pairedReplay(@TempDir Path directory) throws Exception {
        var generator = KeyPairGenerator.getInstance("Ed25519");
        var keys = new KeyPair[]{generator.generateKeyPair(), generator.generateKeyPair()};
        try (var pg = EmbeddedPostgres.builder().setServerConfig("fsync", "on")
                .setServerConfig("full_page_writes", "on").start()) {
            var config = new HikariConfig();
            config.setDataSource(pg.getPostgresDatabase());
            config.setMaximumPoolSize(2);
            try (var pool = new HikariDataSource(config)) {
                try (var in = getClass().getResourceAsStream("/exposure.sql");
                     var c = pool.getConnection(); var s = c.createStatement()) {
                    s.execute(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                }
                for (int trial = 0; trial <= 5; trial++) {
                    for (int hot : List.of(200, 360)) {
                        var modes = hot == 200 ? List.of("postgres", "single", "static")
                                : List.of("postgres", "single", "static", "planned");
                        for (int i = 0; i < modes.size(); i++) {
                            compare(directory, pool, keys, trial, hot, modes.get((i + trial) % modes.size()));
                        }
                    }
                }
            }
        }
    }
}
