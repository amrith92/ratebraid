package io.ratebraid.api;

import io.ratebraid.core.policy.PolicyContext;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReclaimTest {
    private static final long UNIT = 1_000_000_000L;
    private static final String YAML = """
            policies:
              - id: route
                limitPerSecond: 5
                burst: 5
                keyBy: [policy]
                partition:
                  reclaim: true
                  attribute: who
                  shares: {good: 0.4, open: 0.6}
                  fallback: open
            """;

    private static Ratebraid.Builder builder(String yaml) {
        return Ratebraid.builder().withConfig(new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)));
    }

    private static PolicyContext context(int lane, int source) {
        return new PolicyContext("192.0.2." + source, "/", lane == 0 ? Map.of("who", "good") : Map.of());
    }

    @Test
    void referenceWithWrapAndClockRegression() {
        var random = new SplittableRandom(1337);
        for (boolean empty : new boolean[]{false, true}) {
            var gate = builder(YAML).withEmptyStart(empty).withBudgetElimination().build().newAdmissionSession();
            long[] cap = {2 * UNIT, 3 * UNIT};
            long[] balance = empty ? new long[2] : cap.clone();
            long[] rates = {2, 3};
            long time = Long.MAX_VALUE - 500_000_000L;
            PolicyContext[] contexts = {context(0, 1), context(1, 2)};
            for (int i = 0; i < 100_000; i++) {
                long delta = i == 0 ? 0 : random.nextLong(-40_000_000L, 350_000_000L);
                long now = time + delta;
                long elapsed = Math.max(0, delta);
                time += elapsed;
                long x = balance[0] + elapsed * rates[0];
                long y = balance[1] + elapsed * rates[1];
                balance[0] = Math.min(cap[0], x + Math.max(0, y - cap[1]));
                balance[1] = Math.min(cap[1], y + Math.max(0, x - cap[0]));
                int lane = i % 512 < 256 ? i % 2 : random.nextInt(10) == 0 ? 0 : 1;
                long missing = UNIT - balance[lane];
                long expected = 0;
                if (missing > 0) {
                    long donorDebt = cap[1 - lane] - balance[1 - lane];
                    expected = Math.min((missing + rates[lane] - 1) / rates[lane],
                            (missing + donorDebt + 4) / 5);
                } else {
                    balance[lane] -= UNIT;
                }
                assertEquals(expected, gate.checkNanos(contexts[lane], now));
            }
        }
    }

    @Test
    void sustainedBorrowerLeavesTheFullDonorBurstIntact() {
        var gate = builder(YAML).withConservationLedger().build().newAdmissionSession();
        for (int i = 0; i < 3; i++) {
            assertEquals(0, gate.checkNanos(context(1, 1), 0));
        }
        for (int i = 1; i <= 100; i++) {
            long t = i * 200_000_000L;
            assertEquals(1, gate.checkNanos(context(1, 1), t - 1));
            assertEquals(0, gate.checkNanos(context(1, 1), t));
        }
        assertEquals(0, gate.checkNanos(context(0, 1), 20 * UNIT));
        assertEquals(0, gate.checkNanos(context(0, 1), 20 * UNIT));
        assertTrue(gate.checkNanos(context(0, 1), 20 * UNIT) > 0);
        assertEquals(0, gate.checkNanos(context(0, 1), Long.MAX_VALUE));
    }

    @Test
    void sourceRejectionDoesNotDebitEitherClass() {
        var session = builder(YAML + "  - {id: source, keyBy: [ip], limitPerSecond: 1, burst: 1}\n")
                .withBudgetElimination().build().newAdmissionSession();
        assertEquals(0, session.checkNanos(context(1, 1), 0));
        assertEquals(UNIT, session.checkNanos(context(0, 1), 0));
        assertEquals(0, session.checkNanos(context(0, 2), 0));
        assertEquals(0, session.checkNanos(context(0, 3), 0));
        assertEquals(0, session.checkNanos(context(1, 4), 0));
        assertEquals(0, session.checkNanos(context(1, 5), 0));
        assertTrue(session.checkNanos(context(1, 6), 0) > 0);
    }

    @Test
    void concurrentCallersCannotReplayClippedCredit() throws Exception {
        var gate = builder(YAML).withBudgetElimination().build();
        var worker = gate.newAdmissionSession();
        for (int i = 0; i < 3; i++) {
            assertEquals(0, worker.checkNanos(context(1, 1), 0));
        }
        var pool = Executors.newFixedThreadPool(8);
        try {
            var futures = new ArrayList<Future<Integer>>();
            for (int i = 0; i < 8; i++) {
                futures.add(pool.submit(() -> {
                    var session = gate.newAdmissionSession();
                    var ctx = context(1, 1);
                    int granted = 0;
                    for (int j = 0; j < 1000; j++) {
                        if (session.checkNanos(ctx, 200_000_000L) == 0) {
                            granted++;
                        }
                    }
                    return granted;
                }));
            }
            int count = 0;
            for (var result : futures) {
                count += result.get(10, TimeUnit.SECONDS);
            }
            assertEquals(1, count);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void unsupportedModesFailAtConstruction() {
        assertThrows(IllegalArgumentException.class, () -> builder(YAML).build());
        assertThrows(IllegalArgumentException.class,
                () -> builder(YAML).withConservationLedger().withLeasedQuotaShare(1).build());
        assertThrows(IllegalArgumentException.class,
                () -> builder(YAML).withConservationLedger().withQuotaShare(.5).build());
        for (var invalid : new String[]{YAML.replace("[policy]", "[policy, ip]"),
                YAML.replace("reclaim: true", "reclaim: 'yes'"),
                YAML.replace("open: 0.6", "open: 0.4, extra: 0.2")}) {
            assertThrows(IllegalArgumentException.class, () -> builder(invalid).withBudgetElimination().build());
        }
    }

    @Test
    void stagedEightWayBatchPreservesTheDonorAndEveryKey() {
        StringBuilder config = new StringBuilder(YAML);
        for (int i = 0; i < 7; i++) {
            config.append("  - {id: k").append(i).append(", keyBy: [ip], limitPerSecond: 1, burst: 1}\n");
        }
        var policies = io.ratebraid.core.policy.PolicyCompiler.fromYaml(
                new ByteArrayInputStream(config.toString().getBytes(StandardCharsets.UTF_8)));
        var limiter = io.ratebraid.core.RatebraidLimiter.builder().withPolicies(java.util.List.of())
                .withSketch(4, 32).withShardCapacity(16).withSegmentedExactMemory(32, 4, 4)
                .withIndexedOverflow(128, true).withStagedAdmission(4, 1200).build();
        var plan = policies.admissionPlan(limiter, new io.ratebraid.core.policy.KeyHasher("staged"));
        var session = plan.newSession();
        for (int i = 1; i <= 3; i++) {
            assertEquals(0, session.checkNanos(context(1, i), 0));
        }
        assertEquals(1, session.checkNanos(context(1, 4), 199_999_999));
        assertEquals(800_000_000L, session.checkNanos(context(1, 1), 200_000_000));
        assertEquals(0, session.checkNanos(context(1, 4), 200_000_000));
        assertEquals(0, session.checkNanos(context(0, 5), 200_000_000));
        assertEquals(0, session.checkNanos(context(0, 6), 200_000_000));
        assertTrue(session.checkNanos(context(0, 7), 200_000_000) > 0);
    }
}
