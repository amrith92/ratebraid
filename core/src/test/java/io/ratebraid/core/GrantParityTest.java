package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GrantParityTest {
    @Test
    void splitDoesNotMintCapacityAndBothPathsRoundIdentically() {
        var policy = new LimitPolicy("fraction", 0.1, 11.9, 1);
        var share = FixedPointQuota.escrowGrant(policy, 1d / 3, 3);
        assertEquals(new FixedPointQuota.Grant(33_333_333, 3_000_000_000L, 3), share);
        assertEquals(share, FixedPointQuota.grant(policy, 1d / 3, 3));
        var disabled = new LimitPolicy("disabled", 0, 0, 1);
        assertEquals(0, FixedPointQuota.escrowGrant(disabled, 1, 3).cap());
        assertEquals(FixedPointQuota.ONE, FixedPointQuota.grant(disabled, 1, 3).cap());
        assertThrows(IllegalArgumentException.class, () -> FixedPointQuota.escrowGrant(policy, Double.NaN, 0));
    }
}
