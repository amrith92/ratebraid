package io.ratebraid.core;

import java.util.List;
import java.util.SplittableRandom;

/** Additional causal probes. One already-allocated budget, no labels, no lookahead. */
public final class Surprise {
    public static void main(String[] args) {
        System.out.println("shape,seed,offered,admitted,attempts,rebalances");
        for (int i = 0; i < 12; i++) replay(i, false);
        replay(0, true);
    }

    private static void replay(int seed, boolean constant) {
        int workers = constant ? 2 : 4;
        var rng = new SplittableRandom(20261219L + seed);
        var clock = new SynchronizationAudit.Clock();
        var escrow = new LocalPermitEscrow(workers, 16, true,
                List.of(new LocalPermitEscrow.Budget("root", 300, 80)), clock);
        var plan = escrow.compose("root");
        int owner = 0;
        int left = 0;
        int attempts = 0;
        int admitted = 0;
        int offers = 32000;
        long credit = 0;
        for (int i = 1; i <= offers; i++) {
            if (!constant && left-- == 0) {
                owner = (owner + 1 + rng.nextInt(workers - 1)) % workers;
                left = (1 << rng.nextInt(1, 11)) - 1;
            }
            clock.set(i * 5_000_000L);
            credit = Math.min(80 * LocalPermitEscrow.ONE, credit + 1_500_000_000L);
            if (escrow.worker(owner).tryAcquire(plan)) {
                credit -= LocalPermitEscrow.ONE;
                if (credit < 0) throw new AssertionError("unearned credit");
                admitted++;
            }
            if (clock.coordinated()) attempts++;
        }
        if (admitted != offers) throw new AssertionError("unexpected denial");
        System.out.printf("%s,%d,%d,%d,%d,%d%n", constant ? "constant" : "surprise",
                seed, offers, admitted, attempts, escrow.stats().rebalances());
    }
}
