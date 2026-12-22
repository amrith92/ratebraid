package io.ratebraid.core;

import java.util.SplittableRandom;

/**
 * Local, untimed differential test. Deliberately concentrate the traffic
 * into one, four or eight buckets per owner. A record lives for 31 fractional ticks.
 */
public final class BlockAudit {
    private static final int SCALE = 11;
    private static final int OWNERS = 4;
    private static final int KEYS = 80;
    private static final int STEPS = 250_000;

    private static int code(int i, int buckets) {
        return ((i % buckets) << 16) | (65535 - i / buckets);
    }

    private static void check(BlockOverflow queue, int[] oracle, int i, int now, int buckets) {
        int pos = queue.lookup(code(i, buckets));
        long actual = pos == 0 ? 0 : queue.deadline(pos) * SCALE + queue.residue(pos);
        if (Math.max(actual, now) != Math.max(oracle[i], now)) {
            throw new AssertionError(i + " at " + now + " expected " + oracle[i] + " found " + actual);
        }
    }

    public static void main(String[] args) {
        System.out.println("buckets,slots,steps,appends,spills,checks");
        for (int buckets : new int[]{1, 4, 8}) {
            for (int slots : new int[]{16, 48, 128, 512}) {
                var arena = new BlockOverflow.Arena(slots);
                BlockOverflow[] queues = new BlockOverflow[OWNERS];
                for (int p = 0; p < OWNERS; p++) {
                    queues[p] = new BlockOverflow(arena);
                }
                var random = new SplittableRandom(1739L + slots);
                int[] times = new int[OWNERS];
                int[][] oracle = new int[OWNERS][KEYS];
                int appends = 0;
                int spills = 0;
                long checks = 0;
                for (int step = 0; step < STEPS; step++) {
                    int p = random.nextInt(OWNERS);
                    BlockOverflow q = queues[p];
                    times[p] += random.nextInt(3);
                    if (times[p] >= 100 * SCALE) {
                        int shift = times[p] / SCALE;
                        q.rebase(shift);
                        times[p] -= shift * SCALE;
                        for (int j = 0; j < KEYS; j++) {
                            oracle[p][j] = Math.max(0, oracle[p][j] - shift * SCALE);
                        }
                    }
                    int now = times[p];
                    int i = random.nextInt(KEYS);
                    check(q, oracle[p], i, now, buckets);
                    checks++;
                    if (random.nextInt(3) == 0) {
                        q.sweep(now / SCALE, now % SCALE);
                    } else {
                        int due = now + 31;
                        if (q.append(code(i, buckets), due / SCALE, due % SCALE, now / SCALE, now % SCALE)) {
                            oracle[p][i] = due;
                            appends++;
                        } else {
                            spills++;
                        }
                    }
                    if (step % 64 == 0 || step == STEPS - 1) {
                        for (int owner = 0; owner < OWNERS; owner++) {
                            for (int j = 0; j < KEYS; j++) {
                                check(queues[owner], oracle[owner], j, times[owner], buckets);
                                checks++;
                            }
                        }
                    }
                }
                System.out.printf("%d,%d,%d,%d,%d,%d%n", buckets, slots, STEPS, appends, spills, checks);
            }
        }
    }
}
