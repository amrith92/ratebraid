package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/** One JVM per arm and case. The paced trace never discards late arrivals. */
public final class LedgerTrial {
    private static final long SECOND = 1_000_000_000L;
    private static long start;

    private static final class Samples {
        final long[] bins = new long[4096];
        long count, slow, verySlow;
        void add(long ns) {
            if (ns < 0) throw new AssertionError("negative interval");
            int shift = Math.max(0, 57 - Long.numberOfLeadingZeros(ns));
            bins[(shift << 6) + (int) (ns >>> shift)]++;
            count++;
            if (ns >= 100_000) slow++;
            if (ns >= 500_000) verySlow++;
        }
        long p(int k) {
            if (count == 0) return -1;
            long needed = (count * k + 999) / 1000;
            for (int i = 0; i < bins.length; i++) {
                needed -= bins[i];
                if (needed <= 0) {
                    int shift = Math.max(0, (i >>> 6) - 1);
                    return ((long) i - (shift << 6)) << shift;
                }
            }
            throw new AssertionError();
        }
        void merge(Samples other) {
            count += other.count;
            slow += other.slow;
            verySlow += other.verySlow;
            for (int i = 0; i < bins.length; i++) bins[i] += other.bins[i];
        }
    }

    private static final class Worker {
        final Samples all = new Samples(), yes = new Samples(), no = new Samples(), scheduled = new Samples();
        long useful, legitimate, elapsed;
        Throwable error;
    }

    public static void main(String[] args) throws Exception {
        int n = Integer.parseInt(args[0]);
        String shape = args[1];
        boolean funded = shape.equals("funded");
        boolean burst = shape.equals("bursty");
        boolean skew = shape.equals("skewed");
        boolean rotate = shape.equals("rotating");
        boolean attack = rotate || shape.equals("adversarial");
        int offer = Integer.parseInt(args[2]);
        if (offer < 0 || offer % (8 * n) != 0 || offer > 2_000_000) throw new IllegalArgumentException();
        if (!funded && !burst && !skew && !attack && !shape.equals("balanced")) throw new IllegalArgumentException();
        var limiter = RatebraidLimiter.builder().withPolicies(List.of()).withConservationLedger()
                .withShardCapacity(65536).build();
        var route = limiter.bindPinned(new LimitPolicy("route", funded ? SECOND : 80000,
                funded ? 100_000_000 : 800, 60), 42);
        var user = limiter.bind(new LimitPolicy("user", attack ? 1000 : 10_000_000,
                attack ? 1000 : 100_000_000, 60));
        for (int phase = 0; phase < 2; phase++) {
            int seconds = phase == 0 ? 1 : 2;
            long duration = SECOND * seconds;
            var gate = new CyclicBarrier(n, () -> start = System.nanoTime() + 20_000_000);
            var threads = new Thread[n];
            var workers = new Worker[n];
            for (int i = 0; i < n; i++) {
                int w = i;
                var s = workers[w] = new Worker();
                long base = ((w + 1L) << 48) | ((long) phase << 44);
                threads[w] = new Thread(() -> {
                    try {
                        var batch = limiter.newBatch();
                        gate.await(10, TimeUnit.SECONDS);
                        for (long j = 0; offer == 0 || j < (long) offer * seconds / n; j++) {
                            long due = offer == 0 ? 0 : (j * n + w) * SECOND / offer;
                            long t;
                            while ((t = System.nanoTime() - start) < due) Thread.onSpinWait();
                            if (offer == 0 && t >= duration) break;
                            if (burst && t % 20_000_000 >= 4_000_000) {
                                if (offer != 0) throw new AssertionError("bursts are closed-loop only");
                                LockSupport.parkNanos(20_000_000 - t % 20_000_000);
                                j--;
                                continue;
                            }
                            boolean bad = attack && (j + w) % 8 != 7;
                            long key = (bad && !rotate) || (skew && j % 10 != 0) ? 1 : base + j;
                            long begin = System.nanoTime();
                            batch.add(route, 42);
                            batch.add(user, key);
                            long retry = batch.checkNanos(begin);
                            long end = System.nanoTime();
                            s.elapsed = end - start;
                            s.all.add(end - begin);
                            (retry == 0 ? s.yes : s.no).add(end - begin);
                            if (offer > 0) s.scheduled.add(s.elapsed - due);
                            if (!bad) {
                                s.legitimate++;
                                if (retry == 0) s.useful++;
                            }
                        }
                    } catch (Throwable failure) {
                        s.error = failure;
                    }
                });
                threads[w].start();
            }
            var total = new Worker();
            for (Thread t : threads) t.join();
            for (var s : workers) {
                if (s.error != null || s.all.count == 0) throw new AssertionError(s.error);
                total.all.merge(s.all);
                total.yes.merge(s.yes);
                total.no.merge(s.no);
                total.scheduled.merge(s.scheduled);
                total.useful += s.useful;
                total.legitimate += s.legitimate;
                total.elapsed = Math.max(total.elapsed, s.elapsed);
            }
            long elapsed = Math.max(duration, total.elapsed);
            long cap = 800 + 80000 * elapsed / SECOND;
            if (funded ? total.no.count != 0 : total.yes.count > cap) throw new AssertionError("route");
            if (attack && !rotate && total.yes.count - total.useful > 1000 + 1000 * elapsed / SECOND)
                throw new AssertionError("attacker budget");
            if (offer > 0 && total.all.count != (long) offer * seconds) throw new AssertionError("missing calls");
            if (phase == 1) {
                System.out.println("elapsed,calls,grants,legit,useful,cap,p50,p99,p999,grant99,grant999,"
                        + "deny99,deny999,over100,over500,scheduled99,scheduled999,workers");
                System.out.println(elapsed + "," + total.all.count + "," + total.yes.count + "," + total.legitimate
                        + "," + total.useful + "," + (funded ? -1 : cap) + "," + total.all.p(500) + ","
                        + total.all.p(990) + "," + total.all.p(999) + "," + total.yes.p(990) + "," + total.yes.p(999)
                        + "," + total.no.p(990) + "," + total.no.p(999) + "," + total.all.slow + "," + total.all.verySlow
                        + "," + total.scheduled.p(990) + "," + total.scheduled.p(999) + ","
                        + String.join("/", Arrays.stream(workers).map(s -> Long.toString(s.all.count)).toList()));
            }
        }
    }
}
