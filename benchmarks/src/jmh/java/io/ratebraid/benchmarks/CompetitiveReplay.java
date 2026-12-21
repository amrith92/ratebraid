package io.ratebraid.benchmarks;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.TimeMeter;
import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;

import java.lang.management.ManagementFactory;
import java.lang.ref.Reference;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.SplittableRandom;

/** One owner with a virtual clock. Every grant must fit both budgets at the instant of admission. */
public final class CompetitiveReplay {
    private static final long SECOND = 1_000_000_000L;
    private static final int RATE = 5000;
    private static final int BURST = 500;

    private interface Gate {
        boolean admit(long key, long now);
    }

    private static Gate ratebraid() {
        var limiter = RatebraidLimiter.builder().withPolicies(List.of()).withConservationLedger().build();
        var route = limiter.bindPinned(new LimitPolicy("route", RATE, BURST, 1), 1);
        var client = limiter.bind(new LimitPolicy("client", 1, 1, 1));
        var batch = limiter.newBatch();
        return (key, now) -> {
            batch.add(client, key);
            batch.add(route, 1);
            return batch.checkNanos(now) == 0;
        };
    }

    private static final class Buckets implements TimeMeter, Gate {
        private long time;
        private final Bucket route = bucket(BURST, RATE);
        private final Cache<Long, Bucket> clients = Caffeine.newBuilder().executor(Runnable::run)
                .ticker(this::currentTimeNanos).expireAfterAccess(Duration.ofSeconds(2)).build();

        private Bucket bucket(int burst, int rate) {
            return Bucket.builder().withCustomTimePrecision(this)
                    .addLimit(b -> b.capacity(burst).refillGreedy(rate, Duration.ofSeconds(1))).build();
        }

        public boolean isWallClockBased() {
            return false;
        }

        public long currentTimeNanos() {
            return time;
        }

        public boolean admit(long key, long now) {
            time = now;
            // Only this thread can mutate either bucket, and time is frozen through commit.
            Bucket client = clients.get(key, k -> bucket(1, 1));
            if (route.getAvailableTokens() == 0 || client.getAvailableTokens() == 0) {
                return false;
            }
            if (!route.tryConsume(1) || !client.tryConsume(1)) {
                throw new AssertionError("partial debit");
            }
            return true;
        }
    }

    private static final class Exact implements Gate {
        private final HashMap<Long, Long> next = new HashMap<>();
        private long finish;

        public boolean admit(long key, long now) {
            long interval = SECOND / RATE;
            if (next.getOrDefault(key, 0L) > now || finish > now + (BURST - 1) * interval) {
                return false;
            }
            finish = Math.max(now, finish) + interval;
            next.put(key, now + SECOND);
            return true;
        }
    }

    // Keep an explicit root until the first post-trace sample, including after the JIT's last use.
    private static volatile Gate retainedGate;

    private static long heap() {
        var memory = ManagementFactory.getMemoryMXBean();
        memory.gc();
        memory.gc();
        return memory.getHeapMemoryUsage().getUsed();
    }

    public static void main(String[] args) {
        String engine = args[0];
        String shape = args[1];
        int count = Integer.parseInt(args[2]);
        int keys = Integer.parseInt(args[3]);
        long seed = Long.parseLong(args[4]);
        if (count <= 0 || keys < 100 || !List.of("hot", "uniform", "rotation").contains(shape)) {
            throw new IllegalArgumentException("shape, positive count and at least 100 keys required");
        }
        var random = new SplittableRandom(seed);
        long[] next = new long[keys];
        long[] elapsed = new long[count];
        long[] success = new long[count];
        Gate gate = switch (engine) {
            case "ratebraid" -> ratebraid();
            case "bucket4j" -> new Buckets();
            case "exact" -> new Exact();
            default -> throw new IllegalArgumentException(engine);
        };
        retainedGate = gate;
        int granted = 0, good = 0, missed = 0, forbidden = 0;
        long balance = BURST * SECOND;
        long hash = 0;
        long arrivals = 0;
        int users = keys / 10;
        for (int i = 0; i < count; i++) {
            boolean legitimate = i % 10 == 0;
            int id = legitimate ? random.nextInt(users) : switch (shape) {
                case "hot" -> users;
                case "uniform" -> users + random.nextInt(keys - users);
                default -> users + (i - i / 10 - 1) % (keys - users);
            };
            long now = SECOND + 50_000L * i;
            long key = (id + 1L) * 0x9e3779b97f4a7c15L;
            arrivals = arrivals * 31 + key;
            long start = System.nanoTime();
            boolean admitted = gate.admit(key, now);
            elapsed[i] = System.nanoTime() - start;
            // Independent token balance follows this engine's own committed history.
            balance = Math.min(BURST * SECOND, balance + 50_000L * RATE);
            boolean legal = next[id] <= now && balance >= SECOND;
            hash = hash * 31 + (admitted ? 1 : 0);
            if (admitted) {
                if (!legal) {
                    forbidden++;
                }
                balance -= SECOND;
                next[id] = now + SECOND;
                success[granted++] = elapsed[i];
                if (legitimate) {
                    good++;
                }
            } else if (legal) {
                missed++;
            }
        }
        gate = null;
        long live = heap();
        retainedGate = null;
        long retained = live - heap();
        Reference.reachabilityFence(next);
        Reference.reachabilityFence(elapsed);
        Reference.reachabilityFence(success);
        Arrays.sort(elapsed);
        Arrays.sort(success, 0, granted);
        System.out.println("engine,shape,attempts,keys,seed,allowed,legitimateAllowed,legalDenied,forbidden,"
                + "p99Ns,allowedP99Ns,heapDelta,decisionHash,inputHash");
        System.out.printf("%s,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n", engine, shape, count, keys, seed,
                granted, good, missed, forbidden, elapsed[(int) ((count * 99L - 1) / 100)],
                granted == 0 ? -1 : success[(int) ((granted * 99L - 1) / 100)], retained, hash, arrivals);
        if (forbidden != 0 || (!engine.equals("ratebraid") && missed != 0)) {
            throw new AssertionError("contract violation");
        }
    }
}
