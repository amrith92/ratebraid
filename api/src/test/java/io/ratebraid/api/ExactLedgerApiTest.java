package io.ratebraid.api;

import io.ratebraid.core.policy.PolicyContext;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class ExactLedgerApiTest {
    @Test
    void explicitSlotsOverrideShardCapacityForKeyedPolicies() {
        var config =
                """
                policies:
                  - {id: default, keyBy: [ip], limitPerSecond: 1, burst: 1}
                """;
        var gate =
                Ratebraid.builder()
                        .withExactLedger(1)
                        .withShardCapacity(1024)
                        .withSketch(1, 1)
                        .withConfig(
                                new ByteArrayInputStream(config.getBytes(StandardCharsets.UTF_8)))
                        .build();
        var session = gate.newAdmissionSession();
        for (String ip : new String[] {"192.0.2.1", "192.0.2.2"}) {
            var request = new PolicyContext(ip, "/", Map.of());
            assertEquals(0, session.checkNanos(request, 0));
            assertEquals(1_000_000_000L, session.checkNanos(request, 0));
        }
        var stats = gate.limiter().storageStats("default");
        assertEquals(1, stats.exactWrites());
        assertEquals(1, stats.overflowWrites());
        assertThrows(IllegalArgumentException.class, () -> Ratebraid.builder().withExactLedger(-1));
    }

    @Test
    void packedBuilderCarriesTheCapacityToTheKeyedPolicy() {
        String yaml =
                """
                policies:
                  - {id: default, keyBy: [ip], limitPerSecond: 1, burst: 1}
                """;
        var gate =
                Ratebraid.builder()
                        .withPackedLedger(1, 1000, 50)
                        .withConfig(new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)))
                        .build();
        var session = gate.newAdmissionSession();
        var first = new PolicyContext("192.0.2.1", "/", Map.of());
        var second = new PolicyContext("192.0.2.2", "/", Map.of());
        assertEquals(0, session.checkNanos(first, 0));
        assertTrue(session.checkNanos(second, 0) > 0);
        assertEquals(1, gate.limiter().storageStats("default").deniedMisses());
        assertThrows(
                IllegalArgumentException.class,
                () -> Ratebraid.builder().withPackedLedger(1, 1, -1));
    }
}
