package io.ratebraid.core;

import org.junit.jupiter.api.Test;

final class QuotientLedgerTest {
    @Test
    void registrationAndGenericHandles() {
        QuotientCheck.policies();
    }

    @Test
    void commonTimeAndPlacementConflicts() {
        QuotientCheck.collisions();
    }

    @Test
    void exactTimeAndSaturatedStripe() {
        QuotientCheck.clocks();
    }

    @Test
    void stagedKeysAndSharedRoot() throws Exception {
        QuotientCheck.race(200000);
        QuotientCheck.race(1000000);
    }
}
