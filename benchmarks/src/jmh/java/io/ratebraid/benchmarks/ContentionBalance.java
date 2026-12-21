package io.ratebraid.benchmarks;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;

/** One elapsed interval for all contenders, including time spent in backoff. */
public final class ContentionBalance {
    private static volatile boolean stop;

    private ContentionBalance() {
    }

    public static void main(String[] args) throws Exception {
        String engine = args[0];
        System.out.println("engine,block,nanos,grants,denials,limit,minWorkerGrants,maxWorkerGrants,jain");
        for (int block = -1; block < 5; block++) {
            sample(engine, block);
        }
    }

    private static void sample(String engine, int block) throws Exception {
        var check = CompetitiveBenchmark.create(engine, 200, Duration.ofNanos(100_000), 2_000_000);
        var ready = new CountDownLatch(8);
        var start = new CountDownLatch(1);
        var threads = new Thread[8];
        var failures = new Throwable[8];
        long[] yes = new long[8];
        long[] no = new long[8];
        long[] finish = new long[8];
        stop = false;
        for (int i = 0; i < threads.length; i++) {
            int index = i;
            threads[i] = new Thread(() -> {
                ready.countDown();
                try {
                    start.await();
                    long accepted = 0;
                    long rejected = 0;
                    while (!stop) {
                        if (check.getAsBoolean()) {
                            accepted++;
                        } else {
                            rejected++;
                        }
                    }
                    finish[index] = System.nanoTime();
                    yes[index] = accepted;
                    no[index] = rejected;
                } catch (Throwable failure) {
                    failures[index] = failure;
                }
            });
            threads[i].start();
        }
        ready.await();
        long now = System.nanoTime();
        start.countDown();
        Thread.sleep(1000);
        stop = true;
        long elapsed = 0;
        long grants = 0;
        long denials = 0;
        long min = Long.MAX_VALUE;
        long max = 0;
        double sumSquares = 0;
        for (int i = 0; i < threads.length; i++) {
            threads[i].join();
            if (failures[i] != null) {
                throw new AssertionError(failures[i]);
            }
            elapsed = Math.max(elapsed, finish[i] - now);
            grants += yes[i];
            denials += no[i];
            min = Math.min(min, yes[i]);
            max = Math.max(max, yes[i]);
            sumSquares += (double) yes[i] * yes[i];
        }
        // A periodic limiter may cross a refresh boundary immediately.
        long bound = 200 + (engine.equals("resilience4j") ? 200 * ((elapsed + 99999) / 100000) : elapsed / 500);
        if (grants > bound || grants == 0 || denials == 0) {
            throw new AssertionError(engine + " invalid grants " + grants + " or denials " + denials);
        }
        double fairness = (double) grants * grants / (threads.length * sumSquares);
        System.out.println(engine + "," + block + "," + elapsed + "," + grants + "," + denials
                + "," + bound + "," + min + "," + max + "," + fairness);
    }
}
