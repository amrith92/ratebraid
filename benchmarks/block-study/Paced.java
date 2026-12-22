package io.ratebraid.benchmarks;

import io.ratebraid.core.GuardProbe;
import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReference;

/** Absolute arrivals per worker. No coordinated omission or shedding of late work. */
public final class Paced {
    static final int N = 16_000, WARM = 4, WINDOWS = 6, WORKERS = 2;
    static final int LENGTH = (WARM + WINDOWS) * N;
    static final long SPACING = 10_000L;
    static final ThreadMXBean CPU = ManagementFactory.getThreadMXBean();
    static final boolean TRACE = Boolean.getBoolean("trace");
    static final boolean STALL = Boolean.getBoolean("stall");
    static final boolean PARK = Boolean.getBoolean("park");
    static final boolean AWARE = Boolean.getBoolean("aware");
    static volatile long epoch;
    static volatile boolean stop;

    static final class Gate {
        final RatebraidLimiter gate;
        final RatebraidLimiter.Budget root, device, tenant;
        final RatebraidLimiter.Budget[] routes = new RatebraidLimiter.Budget[6];
        Gate(String layout) {
            boolean renewal = layout.startsWith("renewal");
            var b = RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4, 2048)
                    .withShardCapacity(65536).withSegmentedExactMemory(renewal ? 73728 : 81920, 2048, 64);
            gate = switch (layout) {
                case "renewalBase" -> b.withShardCapacity(81920).withCompactOverflow(94208).build();
                case "renewal", "renewalAware" -> b.withShardCapacity(81920).withCompactOverflow(94208)
                        .withStagedAdmission(WORKERS, layout.equals("renewal") ? 2000 : 1200).build();
                case "blocks" -> b.withBlockOverflow(SLOTS).build();
                case "grouped" -> b.withGroupedOverflow(41400).build();
                case "compact", "park" -> b.withShardCapacity(98304).withCompactOverflow(72000).build();
                case "staged", "aware", "nospin" -> b.withShardCapacity(98304).withCompactOverflow(72000)
                        .withStagedAdmission(WORKERS, layout.equals("staged") ? 2000 : 1200).build();
                default -> throw new IllegalArgumentException(layout);
            };
            root = gate.bindPinned(new LimitPolicy("root", 10000, 10000, 60), 1);
            for (int i = 0; i < routes.length; i++) {
                routes[i] = gate.bind(new LimitPolicy("route-" + i, 1.0 / 64, 1, 60));
            }
            device = gate.bind(new LimitPolicy("device", 20, 40, 60));
            tenant = gate.bind(new LimitPolicy("tenant", 100, 200, 60));
        }
    }

    static final int SLOTS = 42912;

    static final class Worker {
        final int id;
        final long[] keys = new long[LENGTH];
        final long[] begin = new long[LENGTH], end = new long[LENGTH], cpu = new long[LENGTH];
        final long[] wait = new long[LENGTH], hold = new long[LENGTH];
        final byte[] ok = new byte[LENGTH], route = new byte[LENGTH];

        Worker(int id, long seed) {
            this.id = id;
            for (int i = 0; i < LENGTH; i++) {
                int key = (i & 15) == 15 ? i - 1 : i;
                long v = (seed * 1_000_000 + key * 2L + id + 1) * 0x9e3779b97f4a7c15L;
                keys[i] = v;
                route[i] = (byte) ((v >>> 60) == 0 ? 1 + (int) ((v >>> 32) % 5) : 0);
            }
        }

        void run(Gate g, int length, CyclicBarrier ready) throws Exception {
            var batch = g == null ? null : g.gate.newBatch();
            long[] probe = GuardProbe.clock();
            ready.await();
            long start = epoch;
            for (int i = 0; i < length; i++) {
                int seq = WORKERS * i + id;
                long due = start + SPACING * seq;
                long key = keys[i];
                if (AWARE) {
                    if (!batch.awaitArrival(due)) {
                        throw new InterruptedException();
                    }
                } else if (PARK) {
                    long left;
                    while ((left = due - System.nanoTime()) > 0) {
                        java.util.concurrent.locks.LockSupport.parkNanos(left);
                    }
                } else {
                    while (System.nanoTime() < due) {
                        Thread.onSpinWait();
                    }
                }
                if (STALL && id == 0 && i % 800 == 0) {
                    probe[3] = 1;
                }
                long cpuStart = TRACE ? CPU.getCurrentThreadCpuTime() : 0;
                long t = System.nanoTime();
                boolean granted = true;
                if (batch != null) {
                    batch.add(g.root, 1);
                    batch.add(g.routes[route[i]], key);
                    batch.add(g.device, (key & 4095) + 1);
                    batch.add(g.tenant, (key & 511) + 1);
                    granted = batch.checkNanos(1L + seq * 100_000L) == 0;
                }
                long finish = System.nanoTime();
                if (TRACE) {
                    cpu[i] = CPU.getCurrentThreadCpuTime() - cpuStart;
                    wait[i] = probe[1] - probe[0];
                    hold[i] = probe[2] - probe[1];
                }
                begin[i] = t;
                end[i] = finish;
                ok[i] = (byte) (granted ? 1 : 0);
                if (g != null && (i & 15) == 15 && granted && ok[i - 1] != 0) {
                    throw new AssertionError("duplicate grant inside 64 s");
                }
            }
            ready.await();
        }

        void write(DataOutputStream out) throws Exception {
            for (int i = WARM * N; i < LENGTH; i++) {
                out.writeLong(epoch + SPACING * (WORKERS * i + id));
                out.writeLong(begin[i]);
                out.writeLong(end[i]);
                out.writeLong(cpu[i]);
                out.writeLong(wait[i]);
                out.writeLong(hold[i]);
                out.writeByte(ok[i]);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        String layout = args[0];
        Gate[] pass = new Gate[3];
        if (!layout.equals("clock")) {
            for (int i = 0; i < pass.length; i++) {
                pass[i] = new Gate(layout);
            }
        }
        var error = new AtomicReference<Throwable>();
        var workers = new Worker[WORKERS];
        var threads = new Thread[WORKERS];
        // Two barriers per pass. Only the start barrier sets a new absolute origin.
        int[] generation = {0};
        var barrier = new CyclicBarrier(WORKERS, () -> {
            if ((generation[0]++ & 1) == 0) {
                epoch = System.nanoTime() + 10_000_000;
            }
        });
        if (args[2].equals("rival")) {
            Thread competitor = new Thread(() -> {
                while (!stop) {
                    Thread.onSpinWait();
                }
            });
            competitor.setDaemon(true);
            competitor.start();
        }
        for (int w = 0; w < WORKERS; w++) {
            Worker worker = new Worker(w, Long.parseLong(args[1]));
            workers[w] = worker;
            threads[w] = new Thread(() -> {
                try {
                    int training = Boolean.getBoolean("full") ? LENGTH : 5 * N;
                    worker.run(pass[0], training, barrier);
                    worker.run(pass[1], training, barrier);
                    worker.run(pass[2], LENGTH, barrier);
                } catch (Throwable failure) {
                    error.compareAndSet(null, failure);
                    barrier.reset();
                }
            });
            threads[w].start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        stop = true;
        if (error.get() != null) {
            throw new AssertionError(error.get());
        }
        try (var out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(args[3])))) {
            for (Worker w : workers) {
                w.write(out);
            }
        }
    }
}
