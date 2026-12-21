package io.ratebraid.benchmarks;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.TimeMeter;
import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.adaptive.StaticQuotaPlan;
import io.ratebraid.core.policy.LimitPolicy;

import java.lang.management.ManagementFactory;
import java.lang.ref.Reference;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Single-owner virtual-time replay with independently keyed, atomic one-permit budgets.
 * Latencies are diagnostic call times, not JMH or HTTP response times.
 */
public final class ArchetypeReplay {
    private static final long SECOND = 1_000_000_000L;
    private static final long START = SECOND;
    private static final long PIN = 1;
    private static volatile Gate retainedGate;

    record Limit(String name, long interval, int burst, boolean pinned) {
        double rate() {
             return (double) SECOND / interval; }
        Limit half() {
             return new Limit(name, Math.multiplyExact(interval, 2), burst / 2, pinned); }
    }
    record Scenario(String name, int offeredRate, int members, Limit[] limits) {
        boolean regional() {
             return members == 2; }
    }
    static Limit p(String name, int rate, int burst) {
         return new Limit(name, SECOND / rate, burst, true); }
    static Limit k(String name, int rate, int burst) {
         return new Limit(name, SECOND / rate, burst, false); }

    static Scenario scenario(String name) {
        return switch (name) {
            case "abuse-clean", "abuse-flood", "abuse-no-signal", "abuse-shared",
                "abuse-signal-leak" -> new Scenario(name,
                    name.equals("abuse-clean") ? 4000 : 20000, 1, new Limit[]{
                    p("route", 8000, 800), p("verified", 4000, 400), p("open", 4000, 400),
                    k("account", 2, 4), k("source", 20, 40)});
            case "tenant-balanced", "tenant-hot" -> new Scenario(name, 20000, 1, new Limit[]{
                    p("service", 10000, 1000), k("tenant", 1000, 100), k("resource", 2000, 200),
                    k("account", 10, 10)});
            case "region-skew", "region-shift" -> new Scenario(name, 10000, 2, new Limit[]{
                    p("shared-capacity", 10000, 1000)});
            case "cardinality-reuse", "cardinality-churn", "cardinality-late-legit" -> new Scenario(name, 20000, 1,
                new Limit[]{
                    p("service", 10000, 1000), new Limit("identity", 64 * SECOND, 1, false),
                    new Limit("resource", 64 * SECOND, 1, false)});
            case "dependency-balanced", "dependency-batch" -> new Scenario(name, 20000, 1, new Limit[]{
                    p("dependency", 10000, 1000), p("live", 8000, 800), p("batch", 2000, 200),
                    k("tenant", 1000, 100)});
            default -> throw new IllegalArgumentException(name);
        };
    }

    static final class Request {
        final long[] keys;
        int member;
        boolean good;
        long time;
        Request(int n) {
             keys = new long[n]; }
    }
    static long key(long ordinal) {
        // Bijective over 64 bits; all ordinals here are positive and small.
        long value = ordinal * 0x9e3779b97f4a7c15L;
        if (value == 0 || value == -1) {
            throw new AssertionError("reserved key");
        }
        return value;
    }
    static final class Trace {
        final Scenario s;
        final SplittableRandom random;
        final SplittableRandom legitimate;
        final SplittableRandom schedule;
        final SplittableRandom classification;
        int goodSlot, otherSlot;
        final int count;
        final int universe;
        final Request req;
        Trace(Scenario s, int count, int universe, long seed) {
            this.s = s;
            this.count = count;
            this.universe = universe;
            random = new SplittableRandom(seed);
            legitimate = new SplittableRandom(seed ^ 0x3c6ef372fe94f82bL);
            schedule = new SplittableRandom(seed ^ 0xbb67ae8584caa73bL);
            classification = new SplittableRandom(seed ^ 0xa54ff53a5f1d36f1L);
            req = new Request(s.limits.length);
        }
        Request at(int i) {
            Arrays.fill(req.keys, 0L);
            req.keys[0] = PIN;
            req.time = START + i * (SECOND / s.offeredRate);
            req.member = 0;
            req.good = true;
            String n = s.name;
            if (n.startsWith("abuse")) {
                boolean flood = !n.equals("abuse-clean");
                int blockSize = flood ? 10 : 2;
                int position = i % blockSize;
                // Choose one legitimate slot in every ten 50us slots. Clean traffic
                // keeps only that slot and one other slot. Both modes consume the
                // same schedule RNG and legitimate identity RNG per block.
                if (position == 0) {
                    goodSlot = schedule.nextInt(10);
                    otherSlot = schedule.nextInt(9);
                    if (otherSlot >= goodSlot) {
                        otherSlot++;
                    }
                }
                int slot = flood ? position : position == 0
                        ? Math.min(goodSlot, otherSlot) : Math.max(goodSlot, otherSlot);
                req.good = slot == goodSlot;
                req.time = START + (i / blockSize) * 500_000L + slot * 50_000L;
                boolean leaked = !req.good && n.equals("abuse-signal-leak") && classification.nextInt(100) == 0;
                if (!n.equals("abuse-shared")) {
                    req.keys[(req.good && !n.equals("abuse-no-signal")) || leaked ? 1 : 2] = PIN;
                }
                long user = req.good ? 1L + legitimate.nextInt(universe / 10)
                        : 1L + universe / 10 + random.nextInt(universe - universe / 10);
                req.keys[3] = key(user);
                req.keys[4] = key(req.good ? 1L + legitimate.nextInt(10000)
                        : 10001L + i % universe);
            } else if (n.startsWith("tenant")) {
                req.good = !n.equals("tenant-hot") || i % 10 == 0;
                int tenant = req.good ? 1 + random.nextInt(63) : 64;
                req.keys[1] = key(tenant);
                req.keys[2] = key(req.good ? 1 + random.nextInt(32) : 33);
                req.keys[3] = key(1L + random.nextInt(universe));
            } else if (n.startsWith("region")) {
                int hot = n.equals("region-shift") && i >= count / 2 ? 1 : 0;
                req.member = random.nextInt(20) == 0 ? 1 - hot : hot;
            } else if (n.startsWith("cardinality")) {
                boolean churn = !n.equals("cardinality-reuse");
                if (n.equals("cardinality-late-legit")) {
                    req.good = i >= count / 2 && schedule.nextInt(10) == 0;
                }
                int identity = churn ? i % universe : random.nextInt(Math.min(universe, 50000));
                req.keys[1] = key(1L + identity);
                req.keys[2] = key(1L + (churn
                        ? (identity * 37L) % universe : random.nextInt(Math.min(universe, 50000))));
            } else {
                req.good = i % (n.equals("dependency-batch") ? 10 : 2) == 0; // live traffic
                req.keys[req.good ? 1 : 2] = PIN;
                req.keys[3] = key(1 + random.nextInt(128));
            }
            return req;
        }
    }

    interface Gate {
        boolean admit(Request r);
        default long entries() {
             return -1; }
        default long arrayBytes() {
             return -1; }
    }

    static final class Ratebraid implements Gate {
        final RatebraidLimiter.AdmissionBatch[] batch;
        final RatebraidLimiter.Budget[][] budgets;
        Ratebraid(Scenario s, int width, int hot) {
             this(s, width, hot, false); }
        Ratebraid(Scenario s, int width, int hot, boolean lifecycle) {
            batch = new RatebraidLimiter.AdmissionBatch[s.members];
            budgets = new RatebraidLimiter.Budget[s.members][s.limits.length];
            var plan = StaticQuotaPlan.weighted(Map.of("a", 1L, "b", 1L));
            for (int member = 0; member < s.members; member++) {
                var builder = RatebraidLimiter.builder().withPolicies(List.of()).withConservationLedger()
                        .withSketch(4, width).withShardCapacity(hot);
                if (lifecycle) {
                    builder.withLifecycleAwareLedger();
                }
                if (s.regional()) {
                    builder.withStaticQuotaPlan(plan, member == 0 ? "a" : "b");
                }
                var limiter = builder.build();
                batch[member] = limiter.newBatch();
                for (int i = 0; i < s.limits.length; i++) {
                    Limit l = s.limits[i];
                    var policy = new LimitPolicy(l.name, l.rate(), l.burst, 60);
                    budgets[member][i] = l.pinned ? limiter.bindPinned(policy, PIN) : limiter.bind(policy);
                }
            }
        }
        public boolean admit(Request r) {
            var b = batch[r.member];
            for (int i = 0; i < r.keys.length; i++) {
                if (r.keys[i] != 0) {
                    b.add(budgets[r.member][i], r.keys[i]);
                }
            }
            return b.checkNanos(r.time) == 0;
        }
    }

    /**
     * Strong local exact control: scalar pinned state, primitive open addressing, incremental
     * expiration; only a committed debit inserts a record. No size eviction of live debt.
     * Rehash drops only fully recovered entries. Single owner removes cross-lock overhead.
     */
    static final class Lifecycle {
        long bytes, peakBytes, probes, expired, rebuilds, copySlots, moved;
        void allocate(long bytes) {
            this.bytes += bytes;
            peakBytes = Math.max(peakBytes, this.bytes);
        }
    }
    static final class DebtMap {
        long[] keys;
        long[] debt;
        final boolean bounded;
        final Lifecycle lifecycle;
        final boolean shrink;
        int live, used, cursor;
        DebtMap(int fixedSlots) {
             this(fixedSlots, null, false); }
        DebtMap(int fixedSlots, Lifecycle lifecycle, boolean shrink) {
            this.lifecycle = lifecycle;
            this.shrink = shrink;
            bounded = fixedSlots != 0;
            int size = bounded ? fixedSlots : 16;
            if (size < 16 || Integer.bitCount(size) != 1) {
                throw new IllegalArgumentException("power-of-two slots");
            }
            keys = new long[size];
            debt = new long[size];
            if (lifecycle != null) {
                lifecycle.allocate(16L * size);
            }
        }
        static int mix(long x) {
            x ^= x >>> 33; x *= 0xff51afd7ed558ccdL;
            x ^= x >>> 33; x *= 0xc4ceb9fe1a85ec53L;
            return (int) (x ^ (x >>> 33));
        }
        int index(long key) {
            int mask = keys.length - 1;
            int i = mix(key) & mask;
            while (keys[i] != 0 && keys[i] != key) {
                i = (i + 1) & mask;
            }
            return i;
        }
        long get(long key) {
             int i = index(key); return keys[i] == key ? debt[i] : 0; }
        void sweep(long now) {
            for (int scan = 0; scan < 8; scan++) {
                int i = cursor++ & (keys.length - 1);
                if (lifecycle != null) {
                    lifecycle.probes++;
                }
                if (keys[i] != 0 && keys[i] != -1 && debt[i] <= now) {
                    if (lifecycle != null) {
                        lifecycle.expired++;
                    }
                    if (bounded) {
                        delete(i);
                    } else {
                         keys[i] = -1; live--;
                         }
                }
            }
            // Hysteresis, evaluated on ordinary traffic, no knowledge of phase boundaries.
            if (shrink && !bounded && keys.length > 16 && live * 8L < keys.length
                    && (cursor & (keys.length - 1)) < 8) {
                rebuild(now);
            }
        }
        // Backward-shift deletion avoids accumulating tombstones in a fixed-size table.
        void delete(int hole) {
            int mask = keys.length - 1;
            int i = (hole + 1) & mask;
            while (keys[i] != 0) {
                int home = mix(keys[i]) & mask;
                if (((i - home) & mask) >= ((i - hole) & mask)) {
                    keys[hole] = keys[i]; debt[hole] = debt[i]; hole = i;
                    if (lifecycle != null) {
                        lifecycle.moved++;
                    }
                }
                i = (i + 1) & mask;
            }
            keys[hole] = 0; debt[hole] = 0; live--; used--;
        }
        boolean canInsert(long key) {
            return !bounded || keys[index(key)] == key || (live + 1L) * 10 <= keys.length * 7L;
        }
        void put(long key, long value, long now) {
            if (bounded && !canInsert(key)) {
                throw new AssertionError("bounded debit without reservation");
            }
            if (!bounded && (used + 1L) * 10 >= keys.length * 7L) {
                rebuild(now);
            }
            int mask = keys.length - 1;
            int i = mix(key) & mask;
            int tombstone = -1;
            while (keys[i] != 0 && keys[i] != key) {
                if (keys[i] == -1 && tombstone == -1) {
                    tombstone = i;
                }
                i = (i + 1) & mask;
            }
            if (keys[i] != key) {
                if (tombstone >= 0) {
                    i = tombstone;
                } else {
                    used++;
                }
                keys[i] = key; live++;
            }
            debt[i] = value;
        }
        void rebuild(long now) {
            long[] oldKeys = keys, oldDebt = debt;
            int survivors = 0;
            for (int i = 0; i < oldKeys.length; i++) {
                if (oldKeys[i] != 0 && oldKeys[i] != -1 && oldDebt[i] > now) {
                    survivors++;
                }
            }
            int size = 16;
            while (size * 6L < (survivors + 1L) * 10) {
                size *= 2;
            }
            if (lifecycle != null) {
                lifecycle.rebuilds++;
                lifecycle.copySlots += 2L * oldKeys.length;
                lifecycle.allocate(16L * size);
            }
            keys = new long[size]; debt = new long[size]; live = 0; used = 0; cursor = 0;
            for (int i = 0; i < oldKeys.length; i++) {
                if (oldKeys[i] != 0 && oldKeys[i] != -1 && oldDebt[i] > now) {
                    put(oldKeys[i], oldDebt[i], now);
                    if (lifecycle != null) {
                        lifecycle.moved++;
                    }
                }
            }
            if (lifecycle != null) {
                lifecycle.bytes -= 16L * oldKeys.length;
            }
        }
    }

    static final class PrimitiveExact implements Gate {
        final boolean pooled;
        final boolean empty;
        final Limit[] limits;
        final DebtMap[][] maps;
        final long[][] scalar;
        final boolean[] initialized;
        final long[] prepared;
        PrimitiveExact(Scenario s, boolean pooled, int fixedSlots) {
            this(s, pooled, fixedSlots, null, false);
        }
        PrimitiveExact(Scenario s, boolean pooled, int fixedSlots, Lifecycle lifecycle, boolean shrink) {
            this.pooled = pooled;
            empty = s.regional();
            limits = s.regional() && !pooled ? Arrays.stream(s.limits).map(Limit::half).toArray(Limit[]::new) :
                s.limits;
            int owners = pooled ? 1 : s.members;
            maps = new DebtMap[owners][limits.length];
            scalar = new long[owners][limits.length];
            initialized = new boolean[owners];
            prepared = new long[limits.length];
            for (int m = 0; m < owners; m++) {
                for (int i = 0; i < limits.length; i++) {
                    if (!limits[i].pinned) {
                    maps[m][i] = new DebtMap(fixedSlots, lifecycle, shrink);
                }
                }
            }
        }
        public boolean admit(Request r) {
            int m = pooled ? 0 : r.member;
            if (!initialized[m]) {
                if (empty) {
                    for (int i = 0; i < limits.length; i++) {
                    scalar[m][i] = r.time + limits[i].interval * limits[i].burst;
                }
                }
                initialized[m] = true;
            }
            boolean allowed = true;
            for (int i = 0; i < limits.length; i++) {
                long key = r.keys[i];
                if (key == 0) {
                    continue;
                }
                Limit l = limits[i];
                var map = maps[m][i];
                if (map != null) {
                    map.sweep(r.time);
                }
                long finish = map == null ? scalar[m][i] : map.get(key);
                if (finish > r.time + (l.burst - 1L) * l.interval || map != null && !map.canInsert(key)) {
                    allowed = false;
                }
                prepared[i] = Math.max(finish, r.time) + l.interval;
            }
            if (!allowed) {
                return false;
            }
            for (int i = 0; i < limits.length; i++) {
                if (r.keys[i] != 0) {
                var map = maps[m][i];
                if (map == null) {
                    scalar[m][i] = prepared[i];
                } else {
                    map.put(r.keys[i], prepared[i], r.time);
                }
            }
            }
            return true;
        }
        public long entries() {
            long n = 0;
            for (var row : maps) {
                for (var m : row) {
                if (m != null) {
                n += m.live;
            }
            }
            }
            return n;
        }
        public long arrayBytes() {
            long n = 0;
            for (var row : maps) {
                for (var m : row) {
                if (m != null) {
                n += 16L * m.keys.length;
            }
            }
            }
            return n;
        }
    }

    /** Exact Bucket4j plus Caffeine, not independent sequential consumption. */
    static final class Buckets implements Gate, TimeMeter {
        final Limit[] limits;
        final boolean empty;
        final Bucket[][] pinned;
        final Cache<Long, Bucket>[][] cache;
        final Bucket[] prepared;
        long now;
        @SuppressWarnings("unchecked")
        Buckets(Scenario s) {
            empty = s.regional();
            limits = empty ? Arrays.stream(s.limits).map(Limit::half).toArray(Limit[]::new) : s.limits;
            pinned = new Bucket[s.members][limits.length];
            cache = (Cache<Long, Bucket>[][]) new Cache<?, ?>[s.members][limits.length];
            prepared = new Bucket[limits.length];
            for (int m = 0; m < s.members; m++) {
                for (int i = 0; i < limits.length; i++) {
                if (!limits[i].pinned) {
                Limit l = limits[i];
                cache[m][i] = Caffeine.newBuilder().executor(Runnable::run).ticker(this::currentTimeNanos)
                        .expireAfterAccess(Duration.ofNanos(l.interval * l.burst)).build();
            }
            }
            }
        }
        public long currentTimeNanos() {
             return now; }
        public boolean isWallClockBased() {
             return false; }
        Bucket bucket(Limit l, boolean startEmpty) {
            return Bucket.builder().withCustomTimePrecision(this)
                    .addLimit(b -> b.capacity(l.burst).refillGreedy(1, Duration.ofNanos(l.interval))
                            .initialTokens(startEmpty ? 0 : l.burst)).build();
        }
        public boolean admit(Request r) {
            now = r.time;
            int m = r.member;
            boolean allowed = true;
            for (int i = 0; i < limits.length; i++) {
                if (r.keys[i] != 0) {
                var c = cache[m][i];
                if (c == null && pinned[m][i] == null) {
                    pinned[m][i] = bucket(limits[i], empty);
                }
                Bucket b = c == null ? pinned[m][i] : c.getIfPresent(r.keys[i]);
                prepared[i] = b;
                if (b != null && b.getAvailableTokens() < 1) {
                    allowed = false;
                }
            }
            }
            if (allowed) {
                for (int i = 0; i < limits.length; i++) {
                if (r.keys[i] != 0) {
                Bucket b = prepared[i];
                if (b == null) {
                     b = bucket(limits[i], false); cache[m][i].put(r.keys[i], b);
                     }
                // Frozen time and exclusive ownership guarantee successful preflight commits.
                if (!b.tryConsume(1)) {
                    throw new AssertionError("partial debit");
                }
            }
            }
            }
            Arrays.fill(prepared, null);
            return allowed;
        }
        public long entries() {
            long n = 0;
            for (var row : cache) {
                for (var c : row) {
                if (c != null) {
                     c.cleanUp(); n += c.estimatedSize();
                     }
            }
            }
            return n;
        }
    }

    /**
     * Independent verifier: integer credit measured in nanoseconds of refill, not
     * the exact control's virtual finish times or Ratebraid's implementation.
     * One verifier follows actual grants; a second admits independently.
     */
    static final class Oracle {
        static final class Token {
            long credit, last;
            Token(long credit, long last) {
                 this.credit = credit; this.last = last; }
            long at(long now, long cap) {
                 return Math.min(cap, credit + now - last); }
        }
        final boolean pooled;
        final boolean empty;
        final Limit[] limits;
        final Map<Long, Token>[][] state;
        final long[] origin;
        @SuppressWarnings("unchecked")
        Oracle(Scenario s, boolean pooled) {
            this.pooled = pooled;
            empty = s.regional();
            limits = empty && !pooled ? Arrays.stream(s.limits).map(Limit::half).toArray(Limit[]::new) : s.limits;
            int owners = pooled ? 1 : s.members;
            state = (Map<Long, Token>[][]) new Map<?, ?>[owners][limits.length];
            origin = new long[owners];
            for (int m = 0; m < owners; m++) {
                for (int i = 0; i < limits.length; i++) {
                state[m][i] = new HashMap<>();
            }
            }
        }
        boolean eligible(Request r) {
            int m = pooled ? 0 : r.member;
            if (origin[m] == 0) {
                origin[m] = r.time;
            }
            for (int i = 0; i < limits.length; i++) {
                if (r.keys[i] != 0) {
                Limit l = limits[i];
                long cap = l.interval * l.burst;
                Token t = state[m][i].get(r.keys[i]);
                long credit = t == null ? (empty ? Math.min(cap, r.time - origin[m]) : cap) : t.at(r.time, cap);
                if (credit < l.interval) {
                    return false;
                }
            }
            }
            return true;
        }
        void commit(Request r) {
            int m = pooled ? 0 : r.member;
            for (int i = 0; i < limits.length; i++) {
                if (r.keys[i] != 0) {
                Limit l = limits[i];
                long cap = l.interval * l.burst;
                Token t = state[m][i].get(r.keys[i]);
                if (t == null) {
                    t = new Token(empty ? Math.min(cap, r.time - origin[m]) : cap, r.time);
                    state[m][i].put(r.keys[i], t);
                }
                t.credit = t.at(r.time, cap) - l.interval;
                t.last = r.time;
            }
            }
        }
    }

    static Gate gate(String engine, Scenario s, int width, int hot) {
        return switch (engine) {
            case "ratebraid" -> new Ratebraid(s, width, hot);
            case "primitive" -> new PrimitiveExact(s, false, 0);
            case "bounded" -> new PrimitiveExact(s, false, width);
            case "bucket4j" -> new Buckets(s);
            case "pooled" -> {
                if (!s.regional()) {
                    throw new IllegalArgumentException("pooled only regional");
                }
                yield new PrimitiveExact(s, true, 0);
            }
            default -> throw new IllegalArgumentException(engine);
        };
    }
    static long heap() {
        var bean = ManagementFactory.getMemoryMXBean();
        bean.gc(); bean.gc();
        return bean.getHeapMemoryUsage().getUsed();
    }
    static long percentile(long[] a, int size, int thousandths) {
        return size == 0 ? -1 : a[(int) ((size * (long) thousandths - 1) / 1000)];
    }

    public static void main(String[] args) {
        String engine = args[0];
        Scenario s = scenario(args[1]);
        int count = Integer.parseInt(args[2]);
        int universe = Integer.parseInt(args[3]);
        long seed = Long.parseLong(args[4]);
        int width = Integer.parseInt(args[5]);
        int hot = Integer.parseInt(args[6]);
        if (count <= 0 || universe < 100) {
            throw new IllegalArgumentException("count/universe");
        }
        var warm = gate(engine, s, width, hot);
        var warmTrace = new Trace(s, Math.min(count, 20000), universe, seed ^ 0xabcdefL);
        for (int i = 0; i < warmTrace.count; i++) {
            warm.admit(warmTrace.at(i));
        }
        warm = null;
        boolean pooled = engine.equals("pooled");
        var actual = new Oracle(s, pooled);
        var independent = new Oracle(s, pooled);
        var global = s.regional() && !pooled ? new Oracle(s, true) : null;
        var trace = new Trace(s, count, universe, seed);
        long[] samples = new long[count];
        long[] successes = new long[count];
        Gate g = gate(engine, s, width, hot);
        retainedGate = g;
        long inputHash = 0, decisionHash = 0, duration = 0, globalBad = 0;
        int allowed = 0, good = 0, offeredGood = 0, legalDenied = 0, goodLegalDenied = 0, unsafe = 0;
        int oracleAllowed = 0, oracleGood = 0;
        int[] regionOffered = new int[2], regionAllowed = new int[2];
        for (int i = 0; i < count; i++) {
            Request r = trace.at(i);
            regionOffered[r.member]++;
            if (r.good) {
                offeredGood++;
            }
            inputHash = 31 * inputHash + r.time + r.member + (r.good ? 7 : 13);
            for (long key : r.keys) {
                inputHash = 31 * inputHash + key;
            }
            long start = System.nanoTime();
            boolean grant = g.admit(r);
            long ns = System.nanoTime() - start;
            samples[i] = ns;
            duration += ns;
            boolean legal = actual.eligible(r);
            boolean globallyLegal = global == null || global.eligible(r);
            if (independent.eligible(r)) {
                independent.commit(r); oracleAllowed++; if (r.good) {
                    oracleGood++;
                }
            }
            if (grant) {
                if (!legal) {
                    unsafe++;
                }
                if (!globallyLegal) {
                    globalBad++;
                }
                actual.commit(r);
                if (global != null) {
                    global.commit(r);
                }
                successes[allowed++] = ns;
                regionAllowed[r.member]++;
                if (r.good) {
                    good++;
                }
            } else if (legal) {
                legalDenied++; if (r.good) {
                    goodLegalDenied++;
                }
            }
            decisionHash = decisionHash * 31 + (grant ? 1 : 0);
        }
        long stateEntries = g.entries(), arrayBytes = g.arrayBytes();
        // Explicit read makes the retention root observable to the compiler.
        if (retainedGate != g) {
            throw new AssertionError("lost retention root");
        }
        g = null;
        long live = heap();
        retainedGate = null;
        long retained = live - heap();
        Reference.reachabilityFence(actual);
        Reference.reachabilityFence(independent);
        Reference.reachabilityFence(global);
        Arrays.sort(samples); Arrays.sort(successes, 0, allowed);
        System.out.println("engine,scenario,attempts,universe,seed,width,hot,offeredGood,allowed,good," +
            "oracleAllowed,oracleGood,"
                + "legalDenied,goodLegalDenied,unsafe,globalUnsafe,region0Offered,region0Allowed," +
                    "region1Offered,region1Allowed,"
                + "meanNs,p50Ns,p99Ns,p999Ns,allowedP99Ns,entries,primitiveArrayBytes,heapDelta," +
                    "inputHash,decisionHash");
        System.out.printf("%s,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",
                engine, s.name, count, universe, seed, width, hot, offeredGood, allowed, good, oracleAllowed,
                    oracleGood,
                legalDenied, goodLegalDenied, unsafe, globalBad, regionOffered[0], regionAllowed[0],
                    regionOffered[1], regionAllowed[1],
                duration / count, percentile(samples, count, 500), percentile(samples, count, 990),
                    percentile(samples, count, 999),
                percentile(successes, allowed, 990), stateEntries, arrayBytes, retained, inputHash, decisionHash);
        if (unsafe != 0 || globalBad != 0 || (!engine.equals("ratebraid") && !engine.equals("bounded") &&
            legalDenied != 0)) {
            throw new AssertionError("contract violation");
        }
    }
}
