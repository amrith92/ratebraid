package io.ratebraid.core;

import java.util.SplittableRandom;

/**
 * Local, untimed differential test. Deliberately concentrate the traffic
 * into four buckets per owner. A record lives for 31 fractional ticks.
 */
public final class QueueAudit {
    private static final int SCALE = 11;
    private static final int OWNERS = 4;
    private static final int KEYS = 80;
    private static final int STEPS = 250_000;

    private static int code(int i) {
        return ((i % 4) << 16) | (65535 - i / 4);
    }

    private static void check(FineOverflow queue, int[] oracle, int i, int now) {
        int pos = queue.lookup(code(i));
        long actual = pos == 0 ? 0 : queue.deadline(pos) * SCALE + queue.residue(pos);
        if (Math.max(actual, now) != Math.max(oracle[i], now)) {
            throw new AssertionError(i + " at " + now + " expected " + oracle[i] + " found " + actual);
        }
    }

    public static void main(String[] args) {
        System.out.println("grouped,slots,steps,appends,spills,checks");
        for (boolean grouped : new boolean[]{false, true}) {
            for (int slots : new int[]{3, 12, 63, 240}) {
                var arena = new FineOverflow.Arena(slots, grouped);
                FineOverflow[] queues = new FineOverflow[OWNERS];
                for (int p = 0; p < OWNERS; p++) {
                    queues[p] = new FineOverflow(arena);
                }
                var random = new SplittableRandom(1739L + slots);
                int[] times = new int[OWNERS];
                int[][] oracle = new int[OWNERS][KEYS];
                int appends = 0;
                int spills = 0;
                long checks = 0;
                for (int step = 0; step < STEPS; step++) {
                    int p = random.nextInt(OWNERS);
                    FineOverflow q = queues[p];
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
                    check(q, oracle[p], i, now);
                    checks++;
                    if (random.nextInt(3) == 0) {
                        q.sweep(now / SCALE, now % SCALE);
                    } else {
                        int due = now + 31;
                        if (q.append(code(i), due / SCALE, due % SCALE, now / SCALE, now % SCALE)) {
                            oracle[p][i] = due;
                            appends++;
                        } else {
                            spills++;
                        }
                    }
                    if (step % 64 == 0 || step == STEPS - 1) {
                        for (int owner = 0; owner < OWNERS; owner++) {
                            for (int j = 0; j < KEYS; j++) {
                                check(queues[owner], oracle[owner], j, times[owner]);
                                checks++;
                            }
                        }
                    }
                }
                System.out.printf("%b,%d,%d,%d,%d,%d%n", grouped, slots, STEPS, appends, spills, checks);
            }
        }
    }
}
