package io.ratebraid.core;

import java.util.SplittableRandom;

/** Compare stored deadlines against an independent table in 1/256 nano-permit ticks. */
public final class CompactAudit {
    private static final long ONE = 256_000_000_000L;
    private static final int QUANTUM = 3_906_250;
    private static final int KEYS = 100;
    private static final int STEPS = 250_000;

    private static int code(int i, int buckets, boolean indexed) {
        return ((i % buckets) << 16) | (i == 0 ? (indexed ? 1 : 0) : 65536 - i);
    }

    private static void check(SpillQueue q, long now, long expected, int code) {
        int pos = q.lookup(code);
        long actual = pos == 0 ? 0 : 256 * q.deadline(pos) + q.residue(pos) / QUANTUM;
        if (Math.max(actual, now) != Math.max(expected, now)) {
            throw new AssertionError("expected " + expected + ", saw " + actual + " at " + now);
        }
    }

    public static void main(String[] args) {
        System.out.println("buckets,slots,steps,appends,spills,checks");
        boolean indexed = args.length > 0 && args[0].equals("indexed");
        for (int buckets : indexed ? new int[]{1, 8, 32} : new int[]{1, 4, 8}) {
            for (int slots : new int[]{32, 96, 512, 2048}) {
                SpillQueue.Pool arena = indexed ? new IndexedOverflow.Arena(slots,true)
                        : new CompactOverflow.Arena(slots);
                SpillQueue[] owner = new SpillQueue[4];
                long[] clocks = new long[4];
                long[][] oracle = new long[4][KEYS];
                for (int i = 0; i < owner.length; i++) {
                    owner[i] = arena.stripe();
                }
                var random = new SplittableRandom(137L + slots);
                int written = 0, spilled = 0, checks = 0;
                for (int j = 0; j < STEPS; j++) {
                    int p = random.nextInt(4);
                    var q = owner[p];
                    clocks[p] += random.nextInt(1024) == 0 ? (1L << 48) - ONE / 3
                            : random.nextLong(ONE / 25);
                    if (clocks[p] >= (1L << 51)) {
                        long shift = clocks[p] >>> 8;
                        q.rebase(shift);
                        clocks[p] &= 255;
                        for (int k = 0; k < KEYS; k++) {
                            oracle[p][k] = Math.max(0L, oracle[p][k] - 256 * shift);
                        }
                    }
                    long time = clocks[p];
                    int k = random.nextInt(KEYS);
                    check(q, time, oracle[p][k], code(k, buckets, indexed));
                    checks++;
                    long due = time + ONE;
                    if (random.nextInt(3) == 0) {
                        q.sweep(time >>> 8, (time & 255) * QUANTUM);
                    } else if (q.append(code(k, buckets, indexed), due >>> 8, (int) (due & 255) * QUANTUM,
                            time >>> 8, (time & 255) * QUANTUM)) {
                        oracle[p][k] = due;
                        written++;
                    } else {
                        spilled++;
                    }
                    if (j % 64 == 0 || j == STEPS - 1) {
                        for (int i = 0; i < owner.length; i++) {
                            for (int a = 0; a < KEYS; a++) {
                                check(owner[i], clocks[i], oracle[i][a], code(a, buckets, indexed));
                                checks++;
                            }
                        }
                    }
                }
                System.out.printf("%d,%d,%d,%d,%d,%d%n",buckets,slots,STEPS,written,spilled,checks);
            }
        }
    }
}
