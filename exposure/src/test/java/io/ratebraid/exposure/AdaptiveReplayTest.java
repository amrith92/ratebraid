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
import java.time.Duration;
import java.util.ArrayDeque;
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
    private static final String PRESSURE = System.getenv("RATEBRAID_PRESSURE");
    private static final int CAP = "half".equals(PRESSURE) ? N / 2 : N;
    private final List<Budget> budgets = List.of(new Budget("tokens", "token", 32L * CAP, FIXED),
            new Budget("work", "inference", 3L * CAP, FIXED), new Budget("bill", "paise", 7L * CAP, FIXED));

    private record Job(Intent intent, List<Usage> use) {
    }

    private static final class Calls {
        int attempts;
        int funded;
    }

    private record Client(WeightedAdmission ledger, Calls calls) {
    }

    private static Client client(WeightedEscrow local, WeightedEscrow donor, int peer, KeyPair[] keys, String mode) {
        if (!mode.startsWith("pull")) {
            return new Client(local, new Calls());
        }
        var calls = new Calls();
        var h = new HybridEscrow(local, peer, miss -> {
            calls.attempts++;
            if (mode.endsWith("Delay")) {
                try {
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new java.sql.SQLException("interrupted peer call", e);
                }
            }
            var reply = donor.fund(miss, mode.equals("pull1") ? 1 : 8, keys[peer].getPrivate());
            if (reply.isPresent()) {
                calls.funded++;
            }
            return reply;
        });
        WeightedAdmission admission = mode.startsWith("pullQuiet")
                ? new MissSuppression(h, 15, Duration.ofMillis(25)) : h;
        return new Client(admission, calls);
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
            case "shock" -> {
                var random = new java.util.SplittableRandom(12011L * trial);
                int spike = 4 + random.nextInt(2);
                boolean left = random.nextBoolean();
                if (window == spike) {
                    yield left ? 100 : 20;
                }
                yield window < 6 ? 32 : 10;
            }
            case "jitter" -> 2 * (1 + new java.util.SplittableRandom(907L * trial + window).nextInt(19));
            default -> throw new IllegalArgumentException(profile);
        };
    }

    // A spike hits the depleted receiver or the recent donor before the next delayed ticket arrives.
    private static int width(String profile, int window, int trial) {
        if (profile.equals("shock")) {
            int spike = 4 + new java.util.SplittableRandom(12011L * trial).nextInt(2);
            return window == spike ? 120 : window < 6 ? WIDTH : 20;
        }
        if (window >= 5 && profile.equals("burst")) {
            return window == 5 ? 120 : 20;
        }
        if (window >= 5 && profile.equals("trap")) {
            return window == 5 ? 180 : 5;
        }
        return WIDTH;
    }

    private record Pending(Job job, long start) {
    }

    private static final class Stats {
        final List<Long> all = new ArrayList<>();
        final List<Long> good = new ArrayList<>();
        final List<Long> admission = new ArrayList<>();
        final long[] used = new long[3];

        void execute(Client client, List<Job> trace, CountDownLatch go, int depth) throws Exception {
            var live = new ArrayDeque<Pending>();
            go.await();
            for (Job job : trace) {
                long begin = System.nanoTime();
                Outcome outcome = client.ledger().reserve(job.intent());
                long admitted = System.nanoTime();
                admission.add(admitted - begin);
                if (outcome == Outcome.HELD) {
                    live.addLast(new Pending(job, begin));
                    maxLive = Math.max(maxLive, live.size());
                    if (live.size() == depth) {
                        finish(client, live.removeFirst());
                    }
                } else {
                    all.add(admitted - begin);
                    assertEquals(Outcome.DECLINED, outcome);
                }
            }
            while (!live.isEmpty()) {
                finish(client, live.removeFirst());
            }
        }

        int maxLive;

        private void finish(Client client, Pending pending) throws Exception {
            Job job = pending.job();
            Outcome result = client.ledger().settle(job.intent(), job.use());
            long duration = System.nanoTime() - pending.start();
            assertEquals(Outcome.COMMITTED, result);
            all.add(duration);
            good.add(duration);
            for (int i = 0; i < used.length; i++) {
                used[i] += job.use().get(i).amount();
            }
        }
    }

    private static long p99(List<Long> x, List<Long> y) {
        List<Long> values = new ArrayList<>(x);
        values.addAll(y);
        Collections.sort(values);
        return values.get((int) Math.ceil(values.size() * 0.99) - 1);
    }

    private record Cut(DemandBalancer.Sample first, DemandBalancer.Sample second, Ticket sent) {
        private static String stock(DemandBalancer.Sample sample) {
            var m = sample.meters();
            return m.get("tokens").free() + "," + m.get("work").free() + "," + m.get("bill").free();
        }

        String values() {
            long[] delta = new long[3];
            if (sent != null) {
                for (Charge c : sent.transfer().charges()) {
                    int i = List.of("tokens", "work", "bill").indexOf(c.budget());
                    delta[i] = sent.transfer().from() == 0 ? c.amount() : -c.amount();
                }
            }
            return stock(first) + "," + stock(second) + "," + delta[0] + "," + delta[1] + "," + delta[2];
        }
    }

    private static final class Controller {
        private final WeightedEscrow[] shards;
        private final KeyPair[] keys;
        private final int delay;
        private final RegretBalancer solver;
        private final boolean estimated;
        private final List<Cut> cuts = new ArrayList<>();
        private final List<Integer> due = new ArrayList<>();
        private final DelayBound policy;
        private final JointCover joint;
        private final DemandBalancer.Sample[] previous = new DemandBalancer.Sample[2];
        private final List<Ticket> pending = new ArrayList<>();
        private int transfers;

        Controller(WeightedEscrow[] shards, KeyPair[] keys, String mode, int depth) {
            this.shards = shards;
            this.keys = keys;
            delay = mode.endsWith("Lag2") ? 2 : mode.endsWith("Lag") ? 1 : 0;
            estimated = mode.startsWith("estimate");
            var weights = Map.of("tokens", 48L, "work", 5L, "bill", 10L);
            joint = mode.startsWith("joint") || mode.startsWith("minimax") || estimated
                    ? new JointCover(delay, depth - 1, weights,
                            Map.of("tokens", 40L, "work", 2L, "bill", 8L),
                            Map.of("tokens", 24L, "work", 4L, "bill", 6L), true) : null;
            solver = estimated || mode.startsWith("minimax") ? new RegretBalancer(joint) : null;
            if (mode.startsWith("guard")) {
                policy = new DelayBound(delay, weights, depth - 1,
                        Map.of("tokens", 40L, "work", 4L, "bill", 8L));
            } else {
                policy = mode.startsWith("bounded") ? new DelayBound(delay, weights) : null;
            }
        }

        private void deliver(int round) throws Exception {
            while (!due.isEmpty() && due.get(0) <= round) {
                due.remove(0);
                Ticket t = pending.remove(0);
                assertTrue(shards[t.transfer().to()].receive(t));
            }
        }

        void tick(int round) throws Exception {
            deliver(round);
            int start = pending.size();
            var a = shards[0].sample(round, previous[0]);
            var b = shards[1].sample(round, previous[1]);
            previous[0] = a;
            previous[1] = b;
            if (estimated) {
                shards[0].redistributeEstimated(a, b, keys[0].getPrivate(), solver).ifPresent(pending::add);
                shards[1].redistributeEstimated(b, a, keys[1].getPrivate(), solver).ifPresent(pending::add);
            } else if (solver != null) {
                var limit = RegretBalancer.UNRESTRICTED;
                shards[0].redistributeMinimax(a, b, keys[0].getPrivate(), solver, limit, limit).ifPresent(pending::add);
                shards[1].redistributeMinimax(b, a, keys[1].getPrivate(), solver, limit, limit).ifPresent(pending::add);
            } else if (joint == null) {
                shards[0].redistribute(a, b, keys[0].getPrivate(), policy).ifPresent(pending::add);
                shards[1].redistribute(b, a, keys[1].getPrivate(), policy).ifPresent(pending::add);
            } else {
                shards[0].redistributeJoint(a, b, keys[0].getPrivate(), joint).ifPresent(pending::add);
                shards[1].redistributeJoint(b, a, keys[1].getPrivate(), joint).ifPresent(pending::add);
            }
            int count = pending.size() - start;
            transfers += count;
            for (int i = 0; i < count; i++) {
                due.add(round + delay);
            }
            if (solver != null || joint != null) {
                assertTrue(count <= 1);
                cuts.add(new Cut(a, b, count == 0 ? null : pending.get(start)));
            }
            deliver(round);
        }
    }

    private int depth;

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
            int count = width(profile, window, trial) - n;
            var first = left.subList(offset, offset + n);
            var second = right.subList(other, other + count);
            offset += n;
            other += count;
            var go = new CountDownLatch(1);
            var one = threads.submit(() -> {
                x.execute(a, first, go, depth);
                return true;
            });
            var two = threads.submit(() -> {
                y.execute(b, second, go, depth);
                return true;
            });
            go.countDown();
            one.get();
            two.get();
            if (control != null && !mode.equals("static") && !mode.startsWith("pull") && window + 1 < WINDOWS) {
                long before = System.nanoTime();
                control.tick(window + 1);
                long duration = System.nanoTime() - before;
                overhead += duration;
                maxTick = Math.max(maxTick, duration);
            }
        }
        long elapsed = System.nanoTime() - start;
        assertEquals(depth, Math.max(x.maxLive, y.maxLive));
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
            if (control != null && depth == 8 && !control.cuts.isEmpty()) {
                StringBuilder line = new StringBuilder("CUT_CSV,").append(trial).append(',').append(profile)
                        .append(',').append(mode);
                for (Cut cut : control.cuts) {
                    line.append(',').append(cut.values());
                }
                System.out.println(line);
            }
            if (mode.startsWith("pull")) {
                int pulls = a.calls().attempts + b.calls().attempts;
                int funded = a.calls().funded + b.calls().funded;
                assertTrue(funded <= pulls && pulls <= N);
                assertEquals(0, overhead);
                if (a.ledger() instanceof MissSuppression first && b.ledger() instanceof MissSuppression second) {
                    long suppressed = first.suppressed() + second.suppressed();
                    assertTrue(pulls + suppressed <= N);
                    assertTrue(pulls + suppressed >= N - x.good.size() - y.good.size());
                    System.out.println("SKIP_CSV," + depth + "," + trial + "," + profile + "," + mode + ","
                            + suppressed);
                }
                System.out.println("MISS_CSV," + depth + "," + trial + "," + profile + "," + mode + ","
                        + pulls + "," + funded);
            }
            String label = depth == 1 ? "ADAPT_CSV," : "PIPE_CSV,";
            System.out.println(label + trial + "," + profile + "," + mode + "," + x.good.size() + ","
                    + y.good.size() + "," + actual[0] + "," + actual[1] + "," + actual[2] + "," + elapsed + ","
                    + p99(x.admission, y.admission) + "," + p99(x.good, y.good) + "," + p99(x.all, y.all) + ","
                    + overhead + "," + maxTick + "," + (control == null ? 0 : control.transfers));
        }
    }

    private void compare(Path dir, HikariDataSource pool, KeyPair[] keys, ExecutorService threads,
                         int trial, String profile, String mode) throws Exception {
        String name = "adaptive." + depth + "." + trial + "." + profile + "." + mode;
        var plan = new EscrowPlan(name, List.of(keys[0].getPublic(), keys[1].getPublic()), budgets);
        if (mode.equals("postgres")) {
            var admin = new ExposureAuthority(pool);
            var fence = admin.create(name, "service");
            for (Budget b : budgets) {
                admin.provision(fence, b.name(), b.unit(), b.mode(), b.initial());
            }
            var pg = new ExposureLedger(pool, fence);
            var client = new Client(pg, new Calls());
            measure(threads, trial, profile, mode, plan, client, client, null, pg);
            return;
        }
        Path a = dir.resolve(name + ".a");
        Path b = dir.resolve(name + ".b");
        var first = WeightedEscrow.initialize(a, plan, 0, "a");
        var second = WeightedEscrow.initialize(b, plan, 1, "b");
        try (var x = WeightedEscrow.open(a, plan, 0, first);
             var y = WeightedEscrow.open(b, plan, 1, second)) {
            var controller = new Controller(new WeightedEscrow[]{x, y}, keys, mode, depth);
            measure(threads, trial, profile, mode, plan, client(x, y, 1, keys, mode),
                    client(y, x, 0, keys, mode), controller, null);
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
                if (PRESSURE != null) {
                    assertTrue(List.of("full", "half").contains(PRESSURE));
                    System.out.println("PRESSURE_CSV," + PRESSURE);
                }
                for (int live : PRESSURE == null ? List.of(1, 8) : List.of(8)) {
                    depth = live;
                    replay(directory, pool, keys, threads);
                }
            }
        } finally {
            threads.shutdownNow();
        }
    }

    private void replay(Path directory, HikariDataSource pool, KeyPair[] keys, ExecutorService threads)
            throws Exception {
        var modes = List.of("postgres", "static", "jointLag", "minimaxLag", "estimateLag",
                "pull1", "pull8", "pull8Delay");
        if (PRESSURE != null) {
            modes = List.of("postgres", "static", "pull8", "pullQuiet", "pull8Delay", "pullQuietDelay");
        }
        for (int trial = 0; trial <= 5; trial++) {
            for (String profile : List.of("balanced", "skew", "reverse", "swing", "jitter",
                    "burst", "trap", "shock")) {
                for (int i = 0; i < modes.size(); i++) {
                    compare(directory, pool, keys, threads, trial, profile, modes.get((i + 3 * trial) % modes.size()));
                }
            }
        }
    }
}
