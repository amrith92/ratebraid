package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;

/** Fresh keys except immediate retries. Only the timed driver uses nanoTime. */
public final class Trace {
    static final int[] START = {1,11,13,25,27,35,40,51,62};
    static final String[] NAMES = {"balanced","skew","overlap","peak","rotation","partial","recovered","half","opposite"};
    static final long SECOND = 1_000_000_000L;
    static final int MAX = 96000;
    static final int CAP = 22528;
    static final int RESERVE = 6144;
    static final int PAGE = 16;
    final long[] keys = new long[MAX];
    final int[] policies = new int[MAX];
    final long[] times = new long[MAX];
    final long[] grants = new long[MAX];
    final long[] denied = new long[MAX];
    final String arm;
    final int seed;
    final boolean graph;
    final int arena;
    final boolean adaptive;
    final com.sun.management.ThreadMXBean bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    Trace(String[] args) {
        arm = args[0];
        seed = Integer.parseInt(args[1]);
        graph = args[2].equals("graph");
        arena = Integer.parseInt(args[3]);
        adaptive = arm.startsWith("elastic");
    }

    static long quantile(long[] a, int n, int q) {
        return n == 0 ? 0 : a[(n * q - 1) / 1000];
    }

    void run(int iteration) throws Exception {
        var rng = new SplittableRandom(seed + 10000L * iteration);
        var builder = RatebraidLimiter.builder().withPolicies(List.of()).withMaxPolicies(5)
                .withSketch(4,(arm.equals("elastic-fit") || arm.equals("elastic-small")) ? 448 : arm.equals("elastic-narrow") ? 384 : 512)
                .withShardCapacity(arm.equals("elastic-fit") ? 21504 : CAP);
        if (adaptive) {
            builder.withAdaptiveSegmentedExactMemory(arena, RESERVE, PAGE);
        } else if (arm.equals("isolated")) {
            builder.withShardCapacity(20864).withLifecycleAwareLedger();
        } else {
            builder.withSegmentedExactMemory(arena, RESERVE, PAGE);
        }
        var limiter = builder.build();
        var route = limiter.bindPinned(new LimitPolicy("r", 100000, 10000, 60), 0);
        var user = new RatebraidLimiter.Budget[4];
        for (int i = 0; i < 4; i++) {
            user[i] = limiter.bind(new LimitPolicy("p" + i, .125, 1, 60));
        }
        var batch = limiter.newBatch();
        long key = 0;
        long remaining = 10000 * SECOND;
        long previous = 0;
        for (int p = 0; p < START.length; p++) {
            int n = p == 3 || p == 4 ? MAX : 32000;
            int protectedIdeal = 0;
            for (int i = 0; i < n; i++) {
                if (i % 20 == 19) {
                    keys[i] = keys[i-1];
                    policies[i] = policies[i-1];
                } else {
                    int policy = p == 0 ? rng.nextInt(4) : rng.nextInt(20) == 0 ? 3 : (p-1)%3;
                    if (policy == 3) {
                        protectedIdeal++;
                    }
                    do {
                        key++;
                    } while (p >= 7 && policy != 3 && ((PrimitiveHotCache.mix(key) >>> 5) & 1) != p-7);
                    keys[i] = key;
                    policies[i] = policy;
                }
            }
            long start = START[p] * SECOND;
            long t = System.nanoTime();
            int pages = limiter.reclaimSharedExactMemory(start, 5 * 64 * 48);
            long sweep = System.nanoTime() - t;
            int good = 0, reject = 0, protectedGood = 0, legalDenied = 0, over10 = 0, over100 = 0;
            boolean lastOK = false;
            long bytesStart = bean.getCurrentThreadAllocatedBytes();
            for (int i = 0; i < n; i++) {
                long now = start + i * 20000L;
                remaining = Math.min(10000 * SECOND, remaining + 100000L * (now - previous));
                previous = now;
                boolean legal = remaining >= SECOND && (i % 20 != 19 || !lastOK);
                long before = graph ? 0 : System.nanoTime();
                batch.add(route, 0);
                batch.add(user[policies[i]], keys[i]);
                lastOK = batch.checkNanos(now) == 0;
                long took = graph ? 0 : System.nanoTime() - before;
                times[i] = took;
                if (took >= 10000) over10++;
                if (took >= 100000) over100++;
                if (lastOK) {
                    if (!legal) throw new AssertionError("unsafe grant at " + i);
                    remaining -= SECOND;
                    grants[good++] = took;
                    if (policies[i] == 3) protectedGood++;
                } else {
                    denied[reject++] = took;
                    if (legal) legalDenied++;
                }
            }
            long allocated = bean.getCurrentThreadAllocatedBytes() - bytesStart;
            if (iteration == 0) {
                int live = limiter.liveSharedExactSlots();
                int mapped = arena - PAGE * limiter.availableSharedExactPages();
                if (live > mapped || mapped > arena || good > n * 19 / 20) throw new AssertionError();
                Arrays.sort(times,0,n);
                Arrays.sort(grants,0,good);
                Arrays.sort(denied,0,reject);
                System.out.println(arm+","+seed+","+NAMES[p]+","+n+","+good+","+n*19/20+","+legalDenied
                    +","+protectedGood+","+protectedIdeal+","+quantile(times,n,990)+","+quantile(times,n,999)
                    +","+quantile(grants,good,990)+","+quantile(grants,good,999)+","+quantile(denied,reject,990)
                    +","+over10+","+over100+","+sweep+","+pages+","+mapped+","+live+","+allocated
                    +","+(graph ? Footprint.bytes(limiter) : 0));
            }
        }
    }

    public static void main(String[] args) throws Exception {
        var t = new Trace(args);
        for (int i = t.graph ? 0 : Integer.getInteger("warm", 8); i >= 0; i--) t.run(i);
    }
}
