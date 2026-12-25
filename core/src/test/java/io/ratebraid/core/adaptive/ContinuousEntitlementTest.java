package io.ratebraid.core.adaptive;

import org.junit.jupiter.api.Test;

import java.util.Random;

class ContinuousEntitlementTest {
    private static void check(boolean ok) {
        if (!ok) {
            throw new AssertionError("Continuous entitlement contract violated");
        }
    }

    private static void rejects(Class<? extends RuntimeException> type, Runnable operation) {
        try {
            operation.run();
            throw new AssertionError("Expected " + type);
        } catch (RuntimeException ex) {
            if (!type.isInstance(ex)) {
                throw ex;
            }
        }
    }

    private static int spend(ContinuousEntitlement owner) {
        int n = 0;
        while (owner.hasPermit()) {
            owner.commit();
            n++;
        }
        return n;
    }

    @Test
    void onlyClippedHomeCreditCanMove() {
        var a = new ContinuousEntitlement(1, 0, 0, 5, 10);
        var b = new ContinuousEntitlement(1, 1, 0, 5, 10);
        check(spend(a) == 5);
        check(a.settle(10).credit() == 0);
        check(a.accept(b.settle(10)) == 0);
        check(spend(a) == 1);
        a.advanceTo(13);
        a.settle(21);
        var loan = b.settle(21);
        check(loan.credit() == 11);
        check(a.accept(loan) == 11 && a.accept(loan) == 0);
        check(spend(a) == 2);
        a.advanceTo(29);
        check(!a.hasPermit());
        a.advanceTo(30);
        check(spend(a) == 1);
        check(a.settle(84).credit() == 4);
        check(spend(a) == 5);
    }

    @Test
    void overlappingDelayedOffersShareHistoricalHeadroom() {
        var a = new ContinuousEntitlement(2, 0, 0, 10, 1);
        var b = new ContinuousEntitlement(2, 1, 0, 10, 1);
        spend(a);
        a.settle(1);
        b.settle(1);
        spend(a);
        a.settle(5);
        var first = b.settle(5);
        spend(a);
        a.advanceTo(8);
        check(a.accept(first) == 4);
        check(spend(a) == 7);
        a.settle(10);
        var second = b.settle(10);
        check(a.accept(first) == 0);
        check(a.accept(second) == 2);
        check(spend(a) == 4);
        a.settle(100);
        check(spend(a) == 10);
        check(a.accept(b.settle(100)) == 0);
    }

    @Test
    void validatesFencesTimeAndArithmetic() {
        rejects(ArithmeticException.class, () -> new ContinuousEntitlement(1, 0, 0, 2, Long.MAX_VALUE));
        rejects(IllegalArgumentException.class, () -> new ContinuousEntitlement(1, 2, 0, 2, 1));
        var a = new ContinuousEntitlement(7, 0, 0, 8, 1);
        check(spend(a) == 8);
        rejects(IllegalStateException.class, a::commit);
        a.settle(1);
        a.settle(2);
        rejects(IllegalArgumentException.class, () -> a.advanceTo(1));
        rejects(IllegalArgumentException.class, () -> a.settle(2));
        check(a.accept(new ContinuousEntitlement.Offer(6, 1, 1, 2, 1)) == 0);
        check(a.accept(new ContinuousEntitlement.Offer(7, 0, 1, 2, 1)) == 0);
        check(a.accept(new ContinuousEntitlement.Offer(7, 1, 0, 2, 1)) == 0);
        check(a.accept(new ContinuousEntitlement.Offer(7, 1, 1, 3, 1)) == 0);
        check(a.accept(new ContinuousEntitlement.Offer(7, 1, 1, 2, 9)) == 0);
        check(a.accept(new ContinuousEntitlement.Offer(7, 1, 1, 2, 0)) == 0);
        check(a.accept(new ContinuousEntitlement.Offer(7, 1, 1, 2, 1)) == 1);
        check(a.settle(Long.MAX_VALUE).credit() == 8);
        check(spend(a) == 8);
    }

    @Test
    void irregularTimeLossAndReorderingPreserveEveryPrivateGrantAndThePooledEnvelope() {
        var random = new Random(85492);
        var owners = new ContinuousEntitlement[] {
            new ContinuousEntitlement(8, 0, 0, 17, 13), new ContinuousEntitlement(8, 1, 0, 17, 13)
        };
        long[] shadow = {221, 221};
        long now = 0;
        long pooled = 442;
        int receipts = 0;
        var latest = new ContinuousEntitlement.Offer[2];
        var late = new ContinuousEntitlement.Offer[2];
        for (int i = 0; i < 50000; i++) {
            int dt = random.nextInt(26) + 1;
            now += dt;
            pooled = Math.min(442, pooled + 2L * dt);
            boolean boundary = random.nextInt(4) == 0;
            for (int j = 0; j < 2; j++) {
                shadow[j] = Math.min(221, shadow[j] + dt);
                owners[j].advanceTo(now);
                if (boundary) {
                    late[j] = latest[j];
                    latest[j] = owners[j].settle(now);
                }
            }
            for (int j = 0; j < 2; j++) {
                var peer = latest[1 - j];
                var old = late[1 - j];
                if (old != null) {
                    check(owners[j].accept(old) == 0);
                }
                if (peer != null && random.nextBoolean()) {
                    if (owners[j].accept(peer) > 0) {
                        receipts++;
                    }
                    check(owners[j].accept(peer) == 0);
                }
                int requests = (i / 70) % 2 == j ? random.nextInt(14) : random.nextInt(2);
                for (int k = 0; k < requests; k++) {
                    if (shadow[j] >= 13) {
                        check(owners[j].hasPermit());
                        shadow[j] -= 13;
                    }
                    if (owners[j].hasPermit()) {
                        owners[j].commit();
                        pooled -= 13;
                        check(pooled >= 0);
                    }
                }
            }
        }
        check(receipts > 100);
    }
}
