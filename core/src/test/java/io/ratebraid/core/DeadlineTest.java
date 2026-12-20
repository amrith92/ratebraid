package io.ratebraid.core;

import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static io.ratebraid.core.OwnerMailbox.Offer.*;
import static org.junit.jupiter.api.Assertions.*;

final class DeadlineTest {
    private static final SurvivalAdmission.Authority AUTH = new SurvivalAdmission.Authority() {
        public boolean verified(long key, long t) {
            return key % 2 == 0;
        }

        public boolean eligibleNewcomer(long key, long t) {
            return true;
        }
    };

    private static SurvivalAdmission.Policy policy(int tickets) {
        var a = new SurvivalAdmission.Lane(1, 100, new DebtPlan(1000, 1000, 100));
        var b = new SurvivalAdmission.Lane(1, 20, new DebtPlan(tickets, 1000, 100));
        return new SurvivalAdmission.Policy(1100, 0, a, b, 0, 8, 8, 10, 100);
    }

    @Test
    void compareCertificatesWithActualBalancesAcrossBinsAndEpochs() {
        Random r = new Random(448);
        int checks = 0;
        for (int life = 1; life <= 150; life++) {
            for (int cap = 1; cap < 16; cap++) {
                for (DebtPlan p : new DebtPlan[]{
                        DebtPlan.sustained(cap, life),
                        new DebtPlan(cap, life, 1 + r.nextInt(life), new DebtPlan.Cohort(cap / 2, life))}) {
                    var account = p.new Account(1 + r.nextInt(5));
                    for (int step = 0; step < 200; step++) {
                        account.advance(r.nextInt(6));
                        while (account.available() > 0 && r.nextInt(5) > 0) {
                            account.commit(r.nextBoolean());
                        }
                        long delay = account.blockedNanos();
                        if (delay > 0) {
                            assertEquals(0, account.available());
                            account.advance(delay - 1);
                            assertEquals(0, account.available());
                            checks++;
                        }
                        assertTrue(account.snapshot().live() <= cap);
                    }
                }
            }
        }
        assertTrue(checks > 100000);
    }

    @Test
    void producerCannotRejectAnEarlierNewcomerOpportunity() {
        var g = new SurvivalAdmission(policy(100), AUTH, (k, t) -> 0, 0);
        assertEquals(1, g.admit(new long[]{3}, null, new byte[1], 1, 0));
        assertEquals(0, g.blockedNanos(0));
        var t = g.issue(7, 0);
        assertEquals(1, g.admit(new long[]{7}, new SurvivalAdmission.Ticket[]{t}, new byte[1], 1, 0));
        assertEquals(20, g.blockedNanos(0));
        assertEquals(1, g.blockedNanos(19));
        assertEquals(0, g.blockedNanos(20));
    }

    @Test
    void expiryAndForecastUseScheduledTimeAcrossSignedWrap() throws Exception {
        long start = Long.MAX_VALUE - 50;
        var g = new SurvivalAdmission(policy(0), AUTH, (k, t) -> 0, start);
        assertEquals(1, g.admit(new long[]{1}, null, new byte[1], 1, start));
        var q = new OwnerMailbox[1];
        var task = new FutureTask<Void>(() -> {
            assertEquals(EXPIRED, q[0].submit(0, 7, start, start + 20));
            assertEquals(NO_CREDIT, q[0].submit(1, 7, start + 80, start + 99));
            assertEquals(QUEUED, q[0].submit(2, 7, start + 81, start + 99));
            assertEquals(QUEUED, q[0].submit(3, 7, start + 90, start + 99));
            assertEquals(FULL, q[0].submit(4, 7, start + 91, start + 99));
            return null;
        });
        var sender = new Thread(task);
        q[0] = new OwnerMailbox(sender, Thread.currentThread(), 2, 20, new OwnerMailbox.Limits(true, 0));
        q[0].bind(g);
        q[0].completed(start, 10, 1);
        sender.start();
        task.get(5, TimeUnit.SECONDS);
        long[] out = new long[2];
        assertEquals(1, q[0].purgeExpired(out, start + 101));
        assertEquals(2, out[0]);
        var batch = new OwnerMailbox.Batch(2);
        assertEquals(1, q[0].drain(batch, start + 102));
        assertEquals(3, batch.ids[0]);
        assertFalse(batch.expired(0));
        assertFalse(q[0].ready());
    }

    @Test
    void hostileEstimateCannotExceedRefusalBudget() throws Exception {
        var g = new SurvivalAdmission(policy(0), AUTH, (k, t) -> 0, 0);
        var q = new OwnerMailbox[1];
        var task = new FutureTask<Void>(() -> {
            int shed = 0;
            for (int i = 1; i <= 10; i++) {
                var outcome = q[0].submit(i, i, 0, 0);
                if (outcome == PRESSURE) {
                    shed++;
                } else {
                    assertEquals(QUEUED, outcome);
                }
                assertTrue(100 * shed <= 20 * i);
            }
            assertEquals(2, shed);
            return null;
        });
        var sender = new Thread(task);
        q[0] = new OwnerMailbox(sender, Thread.currentThread(), 16, 100, new OwnerMailbox.Limits(false, 20));
        q[0].bind(g);
        q[0].completed(0, Long.MAX_VALUE, 1);
        sender.start();
        task.get(5, TimeUnit.SECONDS);
        assertEquals(8, q[0].purgeExpired(new long[16], 100));
    }

    @Test
    void missingLabelsCannotJustifyAClassFloor() {
        var a = new SurvivalAdmission.Audit(0, 0, 1000, 1000, 1000);
        assertEquals(13, new OutcomeAudit.Report(a, 2000, 0, 0, 0, 0, false, 0, 0).floor(15));
        assertEquals(0, new OutcomeAudit.Report(a, 2000, 1000, 0, 0, 0, false, 500, 500).floor(15));
        assertEquals(0, new OutcomeAudit.Report(a, 2000, 0, 0, 0, 0, true, 0, 0).floor(15));
    }
}
