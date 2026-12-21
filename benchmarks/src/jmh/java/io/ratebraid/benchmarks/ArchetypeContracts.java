package io.ratebraid.benchmarks;

import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.adaptive.StaticQuotaPlan;
import io.ratebraid.core.policy.LimitPolicy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;

/** Focused all-or-none and concurrent same-clock quota checks. */
public final class ArchetypeContracts {
    private static final long START = 1_000_000_000L;
    private static void require(boolean yes, String reason) {
        if (!yes) {
            throw new AssertionError(reason);
        }
    }

    private static void twoBudget(String engine) {
        var scenario = new ArchetypeReplay.Scenario("atomic", 1000, 1,
                new ArchetypeReplay.Limit[]{ArchetypeReplay.p("root", 1000, 1),
                        ArchetypeReplay.k("account", 1, 1)});
        var gate = ArchetypeReplay.gate(engine, scenario, 65536, 4096);
        var req = new ArchetypeReplay.Request(2);
        req.keys[0] = 1;
        req.time = START;
        req.keys[1] = ArchetypeReplay.key(1);
        require(gate.admit(req), engine + ": initial A");
        req.time += 1_000_000L;
        require(!gate.admit(req), engine + ": A still indebted");
        req.keys[1] = ArchetypeReplay.key(2);
        require(gate.admit(req), engine + ": rejected A must not debit root");
        req.keys[1] = ArchetypeReplay.key(3);
        require(!gate.admit(req), engine + ": root exhausted");
        req.time += 1_000_000L;
        require(gate.admit(req), engine + ": rejected C must not debit identity");
        req.time += 1_000_000_000L;
        require(gate.admit(req), engine + ": fully recovered identity");
    }

    private static void concurrent(int workers) throws InterruptedException {
        // Use exact pinned scopes here so collision loss cannot obscure partial debits.
        int cap = 8192;
        var limiter = RatebraidLimiter.builder().withPolicies(List.of()).withConservationLedger().build();
        var root = limiter.bindPinned(new LimitPolicy("root", 1, cap, 60), 1);
        var blocked = limiter.bindPinned(new LimitPolicy("blocked", 1, 1, 60), 1);
        var good = limiter.bindPinned(new LimitPolicy("good", 1, cap, 60), 1);
        require(blocked.checkNanos(1, START) == 0, "consume blocked budget");
        var gate = new CountDownLatch(1);
        var threads = new ArrayList<Thread>();
        var granted = new AtomicInteger();
        var rejectedGrants = new AtomicInteger();
        var failure = new AtomicReference<Throwable>();
        for (int w = 0; w < workers; w++) {
            var thread = new Thread(() -> {
                try {
                    var batch = limiter.newBatch();
                    gate.await();
                    for (int i = 0; i < cap; i++) {
                        batch.add(root, 1); batch.add(blocked, 1);
                        if (batch.checkNanos(START) == 0) {
                            rejectedGrants.incrementAndGet();
                        }
                        batch.add(root, 1); batch.add(good, 1);
                        if (batch.checkNanos(START) == 0) {
                            granted.incrementAndGet();
                        }
                    }
                } catch (Throwable ex) {
                     failure.compareAndSet(null, ex);
                     }
            });
            threads.add(thread); thread.start();
        }
        gate.countDown();
        for (Thread t : threads) {
            t.join();
        }
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
        require(rejectedGrants.get() == 0, "grant against exhausted budget");
        require(granted.get() == cap, "lost or manufactured root capacity: " + granted.get());
        require(root.checkNanos(1, START) != 0, "root must be exhausted");
        require(good.checkNanos(1, START) != 0, "good must be exhausted");
        System.out.printf("workers=%d validGrants=%d forbiddenGrants=%d attempts=%d%n",
                workers, granted.get(), rejectedGrants.get(), 2L * cap * workers);
    }
    private static void concurrentKeyed(int workers) throws InterruptedException {
        var limiter = RatebraidLimiter.builder().withPolicies(List.of()).withConservationLedger()
                .withSketch(4, 65536).withShardCapacity(4096).build();
        var root = limiter.bindPinned(new LimitPolicy("root", 1, 1000, 60), 1);
        var tenant = limiter.bind(new LimitPolicy("tenant", 1, 128, 60));
        var identity = limiter.bind(new LimitPolicy("identity", 1, 4, 60));
        var gate = new CountDownLatch(1);
        var threads = new ArrayList<Thread>();
        var total = new AtomicInteger();
        var tenants = new AtomicIntegerArray(8);
        var identities = new AtomicIntegerArray(257);
        var failure = new AtomicReference<Throwable>();
        for (int w = 0; w < workers; w++) {
            int worker = w;
            var thread = new Thread(() -> {
                try {
                    var batch = limiter.newBatch();
                    gate.await();
                    for (int i = 0; i < 4096; i++) {
                        int id = (i * 37 + worker * 13) % 257;
                        int group = id % 8;
                        batch.add(root, 1);
                        batch.add(tenant, ArchetypeReplay.key(group + 1));
                        batch.add(identity, ArchetypeReplay.key(id + 1));
                        if (batch.checkNanos(START) == 0) {
                            total.incrementAndGet(); tenants.incrementAndGet(group); identities.incrementAndGet(id);
                        }
                    }
                } catch (Throwable ex) {
                     failure.compareAndSet(null, ex);
                     }
            });
            threads.add(thread); thread.start();
        }
        gate.countDown();
        for (Thread t : threads) {
            t.join();
        }
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
        require(total.get() <= 1000 && total.get() > 0, "root bound");
        for (int i = 0; i < tenants.length(); i++) {
            require(tenants.get(i) <= 128, "tenant bound");
        }
        for (int i = 0; i < identities.length(); i++) {
            require(identities.get(i) <= 4, "identity bound");
        }
        System.out.printf("keyed workers=%d validGrants=%d attempts=%d%n", workers, total.get(), 4096L * workers);
    }

    private static RatebraidLimiter.Budget owner(StaticQuotaPlan plan, String member) {
        var limiter = RatebraidLimiter.builder().withPolicies(List.of()).withConservationLedger()
                .withStaticQuotaPlan(plan, member).build();
        return limiter.bindPinned(new LimitPolicy("regional", 1000, 20, 60), 1);
    }
    private static void restart() {
        var plan = StaticQuotaPlan.weighted(Map.of("a", 1L, "b", 1L));
        var a = owner(plan, "a"); var b = owner(plan, "b");
        require(a.checkNanos(1, START) != 0 && b.checkNanos(1, START) != 0, "empty start");
        long now = START + 100_000_000L;
        for (int i = 0; i < 10; i++) {
            require(a.checkNanos(1, now) == 0 && b.checkNanos(1, now) == 0, "member entitlement");
        }
        require(a.checkNanos(1, now) != 0 && b.checkNanos(1, now) != 0, "member burst cap");
        a = null; // retire previous owner before replacing it; not a cross-host fence test
        var replacement = owner(plan, "a");
        require(replacement.checkNanos(1, now) != 0, "replacement must not mint restart burst");
        require(replacement.checkNanos(1, now + 2_000_000L) == 0, "earned refill after restart");
        System.out.println("regional: two 50% owners, bounded burst, empty replacement");
    }
    private static void fixedMapChurn() {
        var map = new ArchetypeReplay.DebtMap(16);
        var expected = new HashMap<Long, Long>();
        var rng = new SplittableRandom(82);
        int denied = 0;
        for (long now = 1; now <= 20000; now++) {
            map.sweep(now);
            for (var entry : expected.entrySet()) {
                if (entry.getValue() > now) {
                    require(map.get(entry.getKey()) == entry.getValue(), "lost live debt");
                }
            }
            long key = ArchetypeReplay.key(1 + rng.nextInt(128));
            if (map.canInsert(key)) {
                long deadline = Math.max(now, map.get(key)) + 40;
                map.put(key, deadline, now);
                expected.put(key, deadline);
            } else {
                denied++;
            }
            require(map.keys.length == 16 && map.live <= 11, "fixed table capacity");
        }
        require(denied > 0, "overflow control must be exercised");
        System.out.println("fixed primitive ledger: 20k mixed expiry/insertion probes, overflow denials=" + denied);
    }

    public static void main(String[] args) throws InterruptedException {
        for (String engine : List.of("ratebraid", "primitive", "bucket4j", "bounded")) {
            twoBudget(engine);
            System.out.println(engine + ": denied requests did not debit either budget");
        }
        for (int w : new int[]{1, 4, 8}) {
            for (int run = 0; run < 3; run++) {
            concurrent(w); concurrentKeyed(w);
        }
        }
        restart();
        fixedMapChurn();
    }
}
