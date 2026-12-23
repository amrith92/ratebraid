package io.ratebraid.exposure;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.ratebraid.exposure.EscrowPlan.Budget;
import io.ratebraid.exposure.ExposureLedger.Charge;
import io.ratebraid.exposure.ExposureLedger.Intent;
import io.ratebraid.exposure.ExposureLedger.Outcome;
import io.ratebraid.exposure.ExposureLedger.Usage;
import io.ratebraid.exposure.WeightedEscrow.Ticket;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static io.ratebraid.exposure.ExposureAuthority.Mode.FIXED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** No trace fields or future workload counts are passed to the controller. */
class AdaptiveReplayTest {
    private static final int WINDOWS = 10;
    private static final int WIDTH = 40;
    private static final int N = WINDOWS * WIDTH;
    private final List<Budget> budgets = List.of(new Budget("tokens", "token", 32L * N, FIXED),
            new Budget("work", "inference", 3L * N, FIXED), new Budget("bill", "paise", 7L * N, FIXED));

    private record Job(Intent intent, List<Usage> use) {
    }

    private interface Reserve {
        Outcome apply(Intent p) throws Exception;
    }

    private interface Settle {
        Outcome apply(Intent p, List<Usage> usage) throws Exception;
    }

    private record Client(Reserve reserve, Settle settle) {
    }

    private static List<Job> jobs(EscrowPlan plan, int home, int trial) {
        List<Job> trace = new ArrayList<>();
        for (int i = 0; trace.size() < N; i++) {
            String key = "r." + trial + "." + i;
            if (plan.home(key) == home) {
                int sign = (trace.size() + trial) % 2 == 0 ? 1 : -1;
                var intent = new Intent(key, "digest." + key, List.of(new Charge("tokens", "token", 48),
                        new Charge("work", "inference", 5), new Charge("bill", "paise", 10)));
                trace.add(new Job(intent, List.of(new Usage("tokens", "token", 32 + sign * 8),
                        new Usage("work", "inference", 3 - sign), new Usage("bill", "paise", 7 + sign))));
            }
        }
        return trace;
    }

    private static int leftCount(String profile, int window, int trial) {
        return switch (profile) {
            case "balanced" -> 20;
            case "skew" -> 36;
            case "reverse" -> window < 6 ? 36 : 4;
            case "swing" -> window % 2 == 0 ? 38 : 2;
            case "burst" -> window < 5 ? 36 : window == 5 ? 120 : 0;
            case "trap" -> window < 5 ? 36 : window == 5 ? 0 : 5;
            case "jitter" -> 2 * (1 + new java.util.SplittableRandom(907L * trial + window).nextInt(19));
            default -> throw new IllegalArgumentException(profile);
        };
    }

    // A spike hits the depleted receiver or the recent donor before the next delayed ticket arrives.
    private static int width(String profile, int window) {
        if (window >= 5 && profile.equals("burst")) {
            return window == 5 ? 120 : 20;
        }
        if (window >= 5 && profile.equals("trap")) {
            return window == 5 ? 180 : 5;
        }
        return WIDTH;
    }

    private static final class Stats {
        final List<Long> all = new ArrayList<>();
        final List<Long> good = new ArrayList<>();
        final List<Long> admission = new ArrayList<>();
        final long[] used = new long[3];

        void execute(Client client, List<Job> trace, CountDownLatch go) throws Exception {
            go.await();
            for (Job job : trace) {
                long begin = System.nanoTime();
                Outcome outcome = client.reserve().apply(job.intent());
                long admitted = System.nanoTime();
                if (outcome == Outcome.HELD) {
                    outcome = client.settle().apply(job.intent(), job.use());
                }
                long end = System.nanoTime();
                admission.add(admitted - begin);
                all.add(end - begin);
                if (outcome == Outcome.COMMITTED) {
                    good.add(end - begin);
                    for (int i = 0; i < used.length; i++) {
                        used[i] += job.use().get(i).amount();
                    }
                } else {
                    assertEquals(Outcome.DECLINED, outcome);
                }
            }
        }
    }

    private static long p99(List<Long> x, List<Long> y) {
        List<Long> values = new ArrayList<>(x);
        values.addAll(y);
        Collections.sort(values);
        return values.get((int) Math.ceil(values.size() * 0.99) - 1);
    }

    private static final class Controller {
        private final WeightedEscrow[] shards;
        private final KeyPair[] keys;
        private final boolean delayed;
        private final DelayBound policy;
        private final DemandBalancer.Sample[] previous = new DemandBalancer.Sample[2];
        private final List<Ticket> pending = new ArrayList<>();
        private int transfers;

        Controller(WeightedEscrow[] shards, KeyPair[] keys, String mode) {
            this.shards = shards;
            this.keys = keys;
            delayed = mode.equals("lag") || mode.equals("boundedLag");
            policy = mode.startsWith("bounded")
                    ? new DelayBound(delayed ? 1 : 0, Map.of("tokens", 48L, "work", 5L, "bill", 10L)) : null;
        }

        void tick(int round) throws Exception {
            for (Ticket t : pending) {
                assertTrue(shards[t.transfer().to()].receive(t));
            }
            pending.clear();
            var a = shards[0].sample(round, previous[0]);
            var b = shards[1].sample(round, previous[1]);
            previous[0] = a;
            previous[1] = b;
            shards[0].redistribute(a, b, keys[0].getPrivate(), policy).ifPresent(pending::add);
            shards[1].redistribute(b, a, keys[1].getPrivate(), policy).ifPresent(pending::add);
            transfers += pending.size();
            if (!delayed) {
                for (Ticket t : pending) {
                    assertTrue(shards[t.transfer().to()].receive(t));
                }
                pending.clear();
            }
        }
    }

    private void measure(ExecutorService threads, int trial, String profile, String mode, EscrowPlan plan,
                         Client a, Client b, Controller control, ExposureLedger pg) throws Exception {
        var left = jobs(plan, 0, trial);
        var right = jobs(plan, 1, trial);
        Stats x = new Stats();
        Stats y = new Stats();
        int offset = 0;
        int other = 0;
        long overhead = 0;
        long maxTick = 0;
        long start = System.nanoTime();
        for (int window = 0; window < WINDOWS; window++) {
            int n = leftCount(profile, window, trial);
            int count = width(profile, window) - n;
            var first = left.subList(offset, offset + n);
            var second = right.subList(other, other + count);
            offset += n;
            other += count;
            var go = new CountDownLatch(1);
            var one = threads.submit(() -> {
                x.execute(a, first, go);
                return true;
            });
            var two = threads.submit(() -> {
                y.execute(b, second, go);
                return true;
            });
            go.countDown();
            one.get();
            two.get();
            if (control != null && !mode.equals("static") && window + 1 < WINDOWS) {
                long before = System.nanoTime();
                control.tick(window + 1);
                long duration = System.nanoTime() - before;
                overhead += duration;
                maxTick = Math.max(maxTick, duration);
            }
        }
        long elapsed = System.nanoTime() - start;
        assertEquals(N, x.all.size() + y.all.size());
        long[] actual = new long[3];
        for (int i = 0; i < budgets.size(); i++) {
            Budget budget = budgets.get(i);
            actual[i] = x.used[i] + y.used[i];
            assertTrue(actual[i] <= budget.initial());
            if (pg != null) {
                var pooled = pg.balance(budget.name());
                assertEquals(actual[i], pooled.spent());
                assertEquals(0, pooled.held());
            } else {
                var u = control.shards[0].balance(budget.name());
                var v = control.shards[1].balance(budget.name());
                long flight = control.pending.stream().flatMap(t -> t.transfer().charges().stream())
                        .filter(c -> c.budget().equals(budget.name())).mapToLong(Charge::amount).sum();
                assertEquals(budget.initial(), u.authorized() + v.authorized() + flight);
                assertEquals(actual[i], u.spent() + v.spent());
                assertEquals(0, u.held() + v.held());
            }
        }
        if (trial > 0) {
            System.out.println("ADAPT_CSV," + trial + "," + profile + "," + mode + "," + x.good.size() + ","
                    + y.good.size() + "," + actual[0] + "," + actual[1] + "," + actual[2] + "," + elapsed + ","
                    + p99(x.admission, y.admission) + "," + p99(x.good, y.good) + "," + p99(x.all, y.all) + ","
                    + overhead + "," + maxTick + "," + (control == null ? 0 : control.transfers));
        }
    }

    private void compare(Path dir, HikariDataSource pool, KeyPair[] keys, ExecutorService threads,
                         int trial, String profile, String mode) throws Exception {
        String name = "adaptive." + trial + "." + profile + "." + mode;
        var plan = new EscrowPlan(name, List.of(keys[0].getPublic(), keys[1].getPublic()), budgets);
        if (mode.equals("postgres")) {
            var admin = new ExposureAuthority(pool);
            var fence = admin.create(name, "service");
            for (Budget b : budgets) {
                admin.provision(fence, b.name(), b.unit(), b.mode(), b.initial());
            }
            var pg = new ExposureLedger(pool, fence);
            var client = new Client(pg::reserve, pg::settle);
            measure(threads, trial, profile, mode, plan, client, client, null, pg);
            return;
        }
        Path a = dir.resolve(name + ".a");
        Path b = dir.resolve(name + ".b");
        var first = WeightedEscrow.initialize(a, plan, 0, "a");
        var second = WeightedEscrow.initialize(b, plan, 1, "b");
        try (var x = WeightedEscrow.open(a, plan, 0, first);
             var y = WeightedEscrow.open(b, plan, 1, second)) {
            var controller = new Controller(new WeightedEscrow[]{x, y}, keys, mode);
            measure(threads, trial, profile, mode, plan, new Client(x::reserve, x::settle),
                    new Client(y::reserve, y::settle), controller, null);
        }
    }

    @Test
    void onlineReplay(@TempDir Path directory) throws Exception {
        var keygen = KeyPairGenerator.getInstance("Ed25519");
        var keys = new KeyPair[]{keygen.generateKeyPair(), keygen.generateKeyPair()};
        var threads = Executors.newFixedThreadPool(2);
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
                var modes = List.of("postgres", "static", "online", "lag", "bounded", "boundedLag");
                for (int trial = 0; trial <= 5; trial++) {
                    for (String profile : List.of("balanced", "skew", "reverse", "swing", "jitter",
                            "burst", "trap")) {
                        for (int i = 0; i < modes.size(); i++) {
                            compare(directory, pool, keys, threads, trial, profile,
                                    modes.get((i + trial) % modes.size()));
                        }
                    }
                }
            }
        } finally {
            threads.shutdownNow();
        }
    }
}
