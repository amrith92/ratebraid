package io.ratebraid.core.adaptive;

import org.junit.jupiter.api.Test;

import java.util.Random;

class RefillEntitlementTest {
    private static void check(boolean result) {
        if (!result) {
            throw new AssertionError("Refill contract violated");
        }
    }

    private static void rejected(Runnable call) {
        try {
            call.run();
            throw new AssertionError("Expected rejection");
        } catch (IllegalStateException | IllegalArgumentException expected) {
            // No rights may be created or consumed on this path.
        }
    }

    private static RefillEntitlement owner(int id) {
        return new RefillEntitlement(1, id, 50, 10, 61);
    }

    private static int spend(RefillEntitlement owner, int demand) {
        int count = 0;
        while (count < demand && owner.hasPermit()) {
            owner.commit();
            count++;
        }
        return count;
    }

    @Test
    void saturatedPeerCannotKeepTheNextRefill() {
        var lender = owner(0);
        var borrower = owner(1);
        lender.openBurst(61);
        borrower.openBurst(61);
        check(spend(lender, 20) == 20);
        var loan = lender.closeBurst();
        check(loan.permits() == 30 && !borrower.accept(loan));
        check(spend(borrower, 180) == 50);
        check(borrower.accept(loan) && !borrower.accept(loan));
        check(spend(borrower, 180) == 30);
        check(borrower.closeBurst().permits() == 0);
        lender.openBurst(122);
        borrower.openBurst(122);
        check(spend(borrower, 180) == 50);
        check(!borrower.accept(loan));
        check(spend(lender, 50) == 50);
        check(!lender.hasPermit() && !borrower.hasPermit());
    }

    @Test
    void rejectsIncorrectTransitionsAndMessages() {
        rejected(() -> owner(2));
        rejected(() -> new RefillEntitlement(1, 0, 4, 5, 1));
        rejected(() -> new RefillEntitlement(1, 0, Integer.MAX_VALUE, 0, 1));
        var a = owner(0);
        rejected(a::commit);
        rejected(() -> a.openBurst(60));
        a.openBurst(61);
        rejected(() -> a.openBurst(122));
        check(spend(a, 51) == 50);
        rejected(a::commit);
        check(!a.accept(new RefillEntitlement.Loan(2, 1, 61, 10)));
        check(!a.accept(new RefillEntitlement.Loan(1, 0, 61, 10)));
        check(!a.accept(new RefillEntitlement.Loan(1, 1, 122, 10)));
        check(!a.accept(new RefillEntitlement.Loan(1, 1, 61, 41)));
        check(!a.accept(new RefillEntitlement.Loan(1, 1, 61, 0)));
        check(!a.accept(new RefillEntitlement.Loan(1, 1, 61, -1)));
        a.closeBurst();
        check(!a.accept(new RefillEntitlement.Loan(1, 1, 61, 10)));
        rejected(a::closeBurst);
        rejected(() -> a.openBurst(61));
        rejected(() -> a.openBurst(183));
    }

    @Test
    void exhaustivelyChecksTwoOwnerBursts() {
        for (int low = 0; low <= 50; low++) {
            for (int high = 50; high <= 110; high++) {
                var a = owner(0);
                var b = owner(1);
                a.openBurst(61);
                b.openBurst(61);
                check(spend(a, low) == low);
                var loan = a.closeBurst();
                check(loan.permits() == 50 - Math.max(10, low));
                check(spend(b, high) == 50);
                check(b.accept(loan) == (low < 50));
                int total = low + 50 + spend(b, high - 50);
                check(total == Math.min(high + low, 100 - Math.max(0, 10 - low)));
                check(b.closeBurst().permits() == 0);
            }
        }
    }

    @Test
    void isolationUnderLostLateAndDuplicateLoans() {
        var random = new Random(126);
        var owners = new RefillEntitlement[] {owner(0), owner(1)};
        var delayed = new RefillEntitlement.Loan[2];
        for (int tick = 1; tick <= 30000; tick++) {
            int first = random.nextInt(2);
            int second = 1 - first;
            var a = owners[first];
            var b = owners[second];
            a.openBurst(61L * tick);
            b.openBurst(61L * tick);
            int offeredA = random.nextInt(181);
            int offeredB = random.nextInt(181);
            int paidA = spend(a, offeredA);
            int paidB = spend(b, offeredB);
            check(paidA == Math.min(50, offeredA) && paidB == Math.min(50, offeredB));
            if (delayed[first] != null) {
                check(!b.accept(delayed[first]));
            }
            var loan = a.closeBurst();
            delayed[first] = loan;
            if (random.nextBoolean() && b.accept(loan)) {
                check(!b.accept(loan));
                paidB += spend(b, offeredB - paidB);
            }
            delayed[second] = b.closeBurst();
            check(!a.accept(delayed[second]));
            check(paidA + paidB <= 100);
        }
    }
}
