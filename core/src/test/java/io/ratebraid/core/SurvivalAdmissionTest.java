package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Random;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SurvivalAdmissionTest {
    private static final SurvivalAdmission.Authority AUTH = new SurvivalAdmission.Authority() {
        public boolean verified(long key, long t) {
            return key >= 100;
        }

        public boolean eligibleNewcomer(long key, long t) {
            return key < 10;
        }
    };

    private static SurvivalAdmission.Policy policy(int width) {
        var ordinary = new SurvivalAdmission.Lane(2, 10, new DebtPlan(10000, 1000, 100));
        var newcomers = new SurvivalAdmission.Lane(1, 10, new DebtPlan(100, 1000, 100));
        return new SurvivalAdmission.Policy(10200, 100, ordinary, newcomers, 0, width, 1, 20, 20);
    }

    private static SurvivalAdmission gate(ReadyAdmission.KeyGate ledger) {
        return new SurvivalAdmission(policy(8), AUTH, ledger, 0, new Random(4522));
    }

    @Test
    void partialDebtAllowanceCapsAllLotteryWinnersIncludingMixedSets() {
        for (int reserve : new int[]{0, 10}) {
            var ordinary = new SurvivalAdmission.Lane(8, 10, new DebtPlan(2, 1000, 100));
            var p = new SurvivalAdmission.Policy(102, 0, ordinary, policy(8).newcomers(),
                    reserve, 8, 1, 20, 20);
            var g = new SurvivalAdmission(p, AUTH, (k, t) -> 0, 0, new Random(17));
            if (reserve > 0) {
                g.update(new SurvivalAdmission.Audit(0, Integer.MAX_VALUE, Integer.MAX_VALUE,
                        0, Integer.MAX_VALUE), 0);
                assertTrue(g.state(0).prioritizingVerified());
            }
            byte[] out = new byte[6];
            long[] keys = {100, 1, 2, 3, 4, 5};
            assertEquals(2, g.admit(keys, null, out, 6, 0));
            assertEquals(2, g.state(0).ordinary().live());
            assertEquals(0, g.admit(keys, null, out, 6, 10));
        }
    }

    @Test
    void partialNewcomerAllowanceCannotSpendSurplusService() {
        var newcomers = new SurvivalAdmission.Lane(4, 10, new DebtPlan(1, 1000, 100));
        var p = new SurvivalAdmission.Policy(10001, 0, policy(8).ordinary(), newcomers,
                0, 8, 64, 20, 20);
        var g = new SurvivalAdmission(p, AUTH, (k, t) -> 0, 0, new Random(17));
        var tickets = new SurvivalAdmission.Ticket[]{g.issue(1, 0), g.issue(2, 0)};
        assertNotNull(tickets[0]);
        assertNotNull(tickets[1]);
        assertEquals(1, g.admit(new long[]{1, 2}, tickets, new byte[2], 2, 0));
        assertEquals(1, g.state(0).redeemed());
        assertEquals(1, g.state(0).newcomers().live());
    }

    @Test
    void paceHasNoFreshBurstOnRejectionOrHorizonBoundary() {
        var plan = new DebtPlan(12, 200, 100);
        var account = plan.new Account(2);
        for (int i = 0; i < 100; i++) {
            int n = account.available();
            assertEquals(i == 0 ? 2 : (i % 10 == 0 ? 1 : 0), n);
            for (int j = 0; j < n; j++) {
                account.commit(false);
            }
            account.advance(1);
        }
        assertEquals(1, account.available());
        account.commit(false);
        assertEquals(0, account.available());
        account.advance(100);
        assertEquals(0, account.available());
        account.advance(1000);
        assertEquals(0, account.snapshot().live());
    }

    @Test
    void releaseOnlyConfirmedCohortsAndNeverReclaimLiveKeys() {
        var plan = new DebtPlan(10, 640, 100, new DebtPlan.Cohort(4, 11), new DebtPlan.Cohort(6, 480));
        var a = plan.new Account(2);
        a.advance(19);
        assertEquals(0, a.available());
        a.advance(1);
        assertEquals(2, a.available());
        assertEquals(6, a.snapshot().live());
        a.commit(false);
        a.advance(459);
        assertEquals(7, a.snapshot().live());
        a.advance(1);
        assertEquals(1, a.snapshot().live());
        a.advance(189);
        assertEquals(1, a.snapshot().live());
        a.advance(1);
        assertEquals(0, a.snapshot().live());
    }

    @Test
    void differentialAgainstExplicitExpirationTimeline() {
        var rng = new Random(979);
        for (int lifetime : new int[]{1, 10, 64, 65, 1000, 15050}) {
            int horizon = Math.max(1, lifetime / 3);
            var a = new DebtPlan(100, lifetime, horizon).new Account(7);
            var due = new ArrayDeque<Long>();
            long t = 0;
            for (int step = 0; step < 15000; step++) {
                int delta = step % 101 == 0 ? lifetime * 3 : rng.nextInt(31);
                a.advance(delta);
                t += delta;
                while (!due.isEmpty() && due.getFirst() <= t) {
                    due.removeFirst();
                }
                assertTrue(due.size() <= a.snapshot().live());
                int n = Math.min(a.available(), rng.nextInt(30));
                for (int i = 0; i < n; i++) {
                    a.commit(false);
                    due.addLast(t + lifetime);
                }
                assertTrue(a.snapshot().live() + a.available() <= 100);
                assertTrue(due.size() <= 100);
            }
        }
    }

    @Test
    void auditExpiresAndCompromiseWithdrawsPriority() {
        var g = gate((k, t) -> 0);
        assertFalse(g.state(0).prioritizingVerified());
        g.update(new SurvivalAdmission.Audit(0, 1, 1, 0, 1), 0);
        assertFalse(g.state(0).prioritizingVerified());
        g.update(new SurvivalAdmission.Audit(1, 970, 1000, 20, 1000), 1);
        assertTrue(g.state(1).prioritizingVerified());
        assertThrows(IllegalArgumentException.class,
                () -> g.update(new SurvivalAdmission.Audit(0, 0, 1, 1, 1), 2));
        byte[] out = new byte[4];
        assertEquals(2, g.admit(new long[]{1, 2, 100, 101}, null, out, 4, 2));
        assertArrayEquals(new byte[]{0, 0, 1, 1}, out);
        assertFalse(g.state(21).prioritizingVerified());
        g.update(new SurvivalAdmission.Audit(22, 20, 1000, 970, 1000), 22);
        assertFalse(g.state(22).prioritizingVerified());
        assertThrows(IllegalArgumentException.class,
                () -> g.update(new SurvivalAdmission.Audit(24, 100, 100, 0, 100), 23));
        assertThrows(IllegalArgumentException.class, () -> g.state(20));
    }

    @Test
    void shufflePreventsFirstPositionMonopolyAndDeduplicates() {
        var g = gate((k, t) -> 0);
        int first = 0;
        byte[] out = new byte[5];
        long[] keys = {100, 100, 101, 102, 103};
        for (int i = 0; i < 2000; i++) {
            long t = i * 10L;
            g.update(new SurvivalAdmission.Audit(t, 1000, 1000, 0, 1000), t);
            assertEquals(2, g.admit(keys, null, out, keys.length, t));
            assertEquals(SurvivalAdmission.DUPLICATE, out[1]);
            first += out[0] == ReadyAdmission.GRANTED ? 1 : 0;
        }
        assertTrue(first > 850 && first < 1150);
    }

    @Test
    void boundTicketFailsClosedAcrossKeysOwnersAndExpiry() {
        var g = gate((k, t) -> 0);
        var other = gate((k, t) -> 0);
        assertNull(g.issue(99, 0));
        var pass = g.issue(1, 0);
        assertNotNull(pass);
        assertNull(g.issue(1, 0));
        assertNull(g.issue(2, 0));
        var proof = new SurvivalAdmission.Ticket[]{pass};
        byte[] out = {1};
        assertEquals(0, other.admit(new long[]{1}, proof, out, 1, 0));
        assertEquals(SurvivalAdmission.INVALID_CREDENTIAL, out[0]);
        assertEquals(0, g.admit(new long[]{2}, proof, out, 1, 1));
        assertEquals(1, g.admit(new long[]{1}, proof, out, 1, 1));
        assertEquals(0, g.admit(new long[]{1}, proof, out, 1, 11));
        assertNull(g.issue(2, 19));
        var second = g.issue(2, 20);
        assertNotNull(second);
        assertEquals(0, g.admit(new long[]{2}, new SurvivalAdmission.Ticket[]{second}, out, 1, 40));
        assertEquals(2, g.state(40).issued());
        assertEquals(1, g.state(40).redeemed());
    }

    @Test
    void keyRefusalCostsNoSlotServiceOrTicket() {
        AtomicInteger calls = new AtomicInteger();
        var g = gate((k, t) -> calls.getAndIncrement() == 0 ? 1 : 0);
        var proof = new SurvivalAdmission.Ticket[]{g.issue(1, 0)};
        byte[] out = new byte[1];
        assertEquals(0, g.admit(new long[]{1}, proof, out, 1, 0));
        assertEquals(ReadyAdmission.KEY_LIMIT, out[0]);
        assertEquals(0, g.state(0).newcomers().live());
        assertEquals(1, g.admit(new long[]{1}, proof, out, 1, 0));
        assertEquals(1, g.state(0).newcomers().live());
        assertEquals(1, g.state(0).redeemed());
    }

    @Test
    void commonRealLedgerAndDisjointCapacity() {
        var budget = RatebraidLimiter.builder().withPackedLedger(10000, 0, false)
                .build().bind(new LimitPolicy("demo", 1, 1, 1));
        var normal = new SurvivalAdmission.Lane(2, 10, new DebtPlan(2, 1000000000, 100));
        var special = new SurvivalAdmission.Lane(1, 10, new DebtPlan(2, 1000000000, 100));
        var p = new SurvivalAdmission.Policy(4, 0, normal, special, 0, 4, 1, 20, 20);
        var g = new SurvivalAdmission(p, AUTH, budget::checkNanos, 0);
        byte[] out = new byte[4];
        assertEquals(2, g.admit(new long[]{1, 2}, null, out, 2, 0));
        assertEquals(0, g.admit(new long[]{3}, null, out, 1, 10));
        assertEquals(SurvivalAdmission.DEBT_LIMIT, out[0]);
        assertEquals(0, g.admit(new long[]{1}, new SurvivalAdmission.Ticket[]{g.issue(1, 10)}, out, 1, 10));
        assertEquals(ReadyAdmission.KEY_LIMIT, out[0]);
        assertEquals(1, g.admit(new long[]{3}, new SurvivalAdmission.Ticket[]{g.issue(3, 30)}, out, 1, 30));
        assertTrue(budget.checkNanos(3, 30) > 0);
    }

    @Test
    void rejectsInvalidPlansAndConcurrentUse() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new DebtPlan(1, 10, 11));
        assertThrows(IllegalArgumentException.class, () -> new DebtPlan(1, 10, 5, new DebtPlan.Cohort(2, 9)));
        assertThrows(IllegalArgumentException.class, () -> new SurvivalAdmission.Policy(10000, 0,
                policy(1).ordinary(), policy(1).newcomers(), 0, 1, 2, 1, 1));
        var g = gate((k, t) -> 0);
        var task = new FutureTask<>(() -> assertThrows(IllegalStateException.class, () -> g.issue(1, 0)));
        new Thread(task).start();
        assertNotNull(task.get());
        assertThrows(IndexOutOfBoundsException.class,
                () -> g.admit(new long[1], null, new byte[1], 2, 1));
        var a = new DebtPlan(Integer.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE).new Account(1);
        a.advance(Long.MAX_VALUE - 1);
        assertTrue(a.available() > 0 && a.available() < Integer.MAX_VALUE);
        a.advance(Long.MAX_VALUE);
        assertEquals(0, a.snapshot().live());
    }

    @Test
    void reserveHoldsAcrossReadySetsAndExpiresWithQuality() {
        var conf = new SurvivalAdmission.Policy(12, 0,
                new SurvivalAdmission.Lane(4, 1, new DebtPlan(10, 100, 100)),
                new SurvivalAdmission.Lane(1, 1, new DebtPlan(2, 100, 100)), 75, 5, 1, 10, 30);
        var g = new SurvivalAdmission(conf, AUTH, (k, t) -> 0, 0);
        g.update(new SurvivalAdmission.Audit(0, 1000, 1000, 0, 1000), 0);
        var out = new byte[5];
        assertEquals(1, g.admit(new long[]{1, 2, 3, 4}, null, out, 4, 0));
        assertEquals(0, g.admit(new long[]{5}, null, out, 1, 1));
        assertEquals(SurvivalAdmission.RESERVED, out[0]);
        assertEquals(3, g.admit(new long[]{100, 101, 102, 103}, null, out, 4, 1));
        assertEquals(0, g.admit(new long[]{6}, null, out, 1, 20));
        assertEquals(1, g.admit(new long[]{6}, null, out, 1, 30));
        assertFalse(g.state(30).prioritizingVerified());
    }

    @Test
    void rejectReplayWithFreshServiceAndFreshKeyEligibility() {
        var g = gate((k, t) -> 0);
        var pass = g.issue(1, 0);
        var proofs = new SurvivalAdmission.Ticket[]{pass, pass};
        var out = new byte[2];
        assertEquals(1, g.admit(new long[]{1, 1}, proofs, out, 2, 0));
        assertArrayEquals(new byte[]{1, SurvivalAdmission.DUPLICATE}, out);
        assertEquals(0, g.admit(new long[]{1}, proofs, out, 1, 19));
        assertEquals(SurvivalAdmission.INVALID_CREDENTIAL, out[0]);
        assertEquals(1, g.state(19).redeemed());
    }

    @Test
    void failedDependencyLeavesOnlyTheCommittedPrefix() {
        var called = new AtomicInteger();
        SurvivalAdmission[] g = new SurvivalAdmission[1];
        g[0] = gate((k, t) -> {
            if (called.incrementAndGet() == 2) {
                g[0].issue(k, t);
            }
            return 0;
        });
        byte[] out = {1, 1};
        assertThrows(IllegalStateException.class, () -> g[0].admit(new long[]{5, 6}, null, out, 2, 0));
        assertEquals(1, out[0] + out[1]);
        assertEquals(1, g[0].state(0).ordinary().live());
        assertEquals(1, g[0].admit(new long[]{7, 8}, null, out, 2, 0));
        assertEquals(2, g[0].state(0).ordinary().live());
    }

    @Test
    void clockWrapAndExpiryRemainConsistent() {
        long t = Long.MAX_VALUE - 5;
        var g = new SurvivalAdmission(policy(8), AUTH, (k, time) -> 0, t);
        g.update(new SurvivalAdmission.Audit(t, 1000, 1000, 0, 1000), t);
        var pass = g.issue(1, t);
        assertTrue(g.state(t + 10).prioritizingVerified());
        assertFalse(g.state(t + 20).prioritizingVerified());
        assertEquals(0, g.admit(new long[]{1}, new SurvivalAdmission.Ticket[]{pass}, new byte[1], 1, t + 20));
        assertNotNull(g.issue(2, t + 20));
    }
}
