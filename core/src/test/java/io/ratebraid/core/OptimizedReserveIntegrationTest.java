package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class OptimizedReserveIntegrationTest {
    private static Object field(Object obj, String name) throws Exception {
        Class<?> type = obj instanceof IndexedOverflow ? IndexedOverflow.class : obj.getClass();
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(obj);
    }

    static void check(boolean ok) {
        if (!ok) {
            throw new AssertionError();
        }
    }

    static void stagedPair(boolean shared) throws Exception {
        var builder = RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4, 32)
                .withShardCapacity(16).withSegmentedExactMemory(4, 4, 4).withStagedAdmission(2, 1200);
        if (shared) {
            builder.withSharedRetryAwareTagIndex(1024);
        } else {
            builder.withOptimizedRetryAwareTagIndex(1024, 8);
        }
        var l = builder.build();
        var accounts = l.bind(new LimitPolicy("account", 1.0 / 64, 1, 60));
        var service = l.bindPinned(new LimitPolicy("root", 1, 1, 60), 1);
        var tx = l.newBatch();
        for (int i = 0; i < (shared ? 8 : 4); i++) {
            check(accounts.checkNanos(i, 0) == 0);
        }
        var shards = (PermitLedger[]) field(field(accounts, "ledger"), "shards");
        check(shards.length == 1);
        if (shared) {
            check(shards[0].liveSharedSlots() == 4);
        }
        var q = (IndexedOverflow) field(shards[0], "fine");
        long salt = (long) field(q, "salt");
        Map<Integer, Long> tags = new HashMap<>();
        long a = 0, b = 0;
        for (long k = 10; k < 100000; k++) {
            Long other = tags.putIfAbsent(q.fingerprint(k) & 0x1fffff, k);
            if (other != null && ((PrimitiveHotCache.mix(k ^ salt)
                    ^ PrimitiveHotCache.mix(other ^ salt)) >>> 58) != 0) {
                a = other;
                b = k;
                break;
            }
        }
        check(a != 0);
        long period = 64000000000L;
        check(accounts.checkNanos(a, 0) == 0);
        check(q.lookup(q.fingerprint(a)) != 0);
        check(accounts.checkNanos(b, 0) > 0);
        for (int i = 1; i <= 1000; i++) {
            check(accounts.checkNanos(a, i) > 0);
        }
        check(accounts.checkNanos(a, period - 1) == 1);
        check(service.checkNanos(1, period) == 0);
        tx.add(accounts, a);
        tx.add(service, 1);
        check(tx.checkNanos(period) > 0);
        check(q.reserve().owner(a, q.fingerprint(a)) < 0);
        check(accounts.checkNanos(a, period) == 0);
        check(q.reserve().owner(a, q.fingerprint(a)) >= 0);
        check(accounts.checkNanos(b, period) == 0);
        tx.add(accounts, a);
        tx.add(service, 1);
        check(tx.checkNanos(period + 1000000000L) > 0);
        check(service.checkNanos(1, period + 1000000000L) == 0);
        for (int w = 2; w <= 40; w++) {
            check(accounts.checkNanos(a, period * w - 1) == 1);
            check(accounts.checkNanos(b, period * w - 1) == 1);
            tx.add(accounts, a);
            tx.add(accounts, b);
            tx.add(service, 1);
            check(tx.checkNanos(period * w) == 0);
            check(accounts.checkNanos(a, period * w) > 0);
            check(accounts.checkNanos(b, period * w) > 0);
        }
    }

    @org.junit.jupiter.api.Test
    void checks() throws Exception {
        for (int i = 0; i < 32; i++) {
            stagedPair(false);
            stagedPair(true);
        }
    }
}
