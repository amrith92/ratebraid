package io.ratebraid.core;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class FixedCellTest {
    @Test
    void rebasingDebtNeverRebasesOrOverwritesObservationWords() {
        for (boolean fractional : new boolean[]{false, true}) {
            // Width one forces all keys to share the three mirrored words per row.
            var ledger = new PermitLedger(4, 3, 1, Duration.ofSeconds(10), true, fractional);
            long rate = FixedPointQuota.MAX - (fractional ? 1 : 0);
            var grant = new FixedPointQuota.Grant(rate, 2 * FixedPointQuota.ONE, -1);
            ledger.advanceFixed(0, grant, 0);
            assertEquals(0, take(ledger, 1));
            assertEquals(0, take(ledger, 2));
            assertEquals(2, ledger.observations(3));
            assertEquals(fractional ? 2 : 1, take(ledger, 3));
            ledger.advanceFixed(FixedPointQuota.ONE, grant, 0);
            assertEquals(0, take(ledger, 4));
            ledger.advanceFixed(FixedPointQuota.ONE + 1, grant, 0);
            assertEquals(3, ledger.observations(1));
            assertEquals(0, take(ledger, 5));
            if (!fractional) {
                assertEquals(0, take(ledger, 6));
            }
            assertEquals(1, take(ledger, 7));
            ledger.advanceFixed(10 * FixedPointQuota.ONE, grant, 0);
            assertEquals(0, ledger.observations(2));
            assertEquals(0, take(ledger, 8));
            assertEquals(1, ledger.observations(1));
        }
    }

    private static long take(PermitLedger ledger, long key) {
        var probe = new PermitLedger.Probe();
        long result = ledger.prepare(key, 0, 0, probe);
        if (result == 0) {
            ledger.commit(key, probe);
        }
        return result;
    }
}
