package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class MailboxAdmissionTest {
    @Test
    void fullPathSkipsStaleAndAtomicallyCommitsOnlyOnePerRoute() throws Exception {
        var limiter = RatebraidLimiter.builder().withExactLedger(100).build();
        var users = limiter.bind(new LimitPolicy("user", 1, 1, 60));
        var route = limiter.bindPinned(new LimitPolicy("route", 1, 1, 60), 71);
        var handoff = new OwnerMailbox[1];
        var job = new FutureTask<>(() -> {
            var service = new ComposedKeyGate(limiter, users, new ComposedKeyGate.Requirement(route, k -> 71));
            var auth = new SurvivalAdmission.Authority() {
                public boolean verified(long key, long t) {
                    return false;
                }

                public boolean eligibleNewcomer(long key, long t) {
                    assertNotEquals(100, key);
                    return key == 101;
                }
            };
            var a = new SurvivalAdmission.Lane(5, 10, DebtPlan.sustained(80, 1_000_000_000));
            var b = new SurvivalAdmission.Lane(1, 10, DebtPlan.sustained(20, 1_000_000_000));
            var p = new SurvivalAdmission.Policy(100, 0, a, b, 0, 4, 16, 10, 100);
            var guard = new SurvivalAdmission(p, auth, service, 0, new Random(5));
            assertThrows(IllegalArgumentException.class, () ->
                    new MailboxAdmission(handoff[0], guard, 5, k -> true));
            var dispatch = new MailboxAdmission(handoff[0], guard, 4, k -> {
                assertNotEquals(100, k);
                return k == 101;
            });
            assertEquals(3, dispatch.drain(100));
            assertEquals(3, dispatch.size());
            assertEquals(11, dispatch.requestId(0));
            assertEquals(MailboxAdmission.EXPIRED, dispatch.decision(0));
            assertEquals(ReadyAdmission.GRANTED, dispatch.decision(1));
            assertEquals(ReadyAdmission.KEY_LIMIT, dispatch.decision(2));
            assertEquals(1, guard.state(100).redeemed());
            assertEquals(0, guard.state(100).ordinary().live());
            assertEquals(0, dispatch.drain(101));
            assertThrows(IndexOutOfBoundsException.class, () -> dispatch.decision(0));
            return true;
        });
        var consumer = new Thread(job);
        var m = handoff[0] = new OwnerMailbox(Thread.currentThread(), consumer, 4, 5);
        assertTrue(m.offer(11, 100, 95));
        assertTrue(m.offer(12, 101, 96));
        assertTrue(m.offer(13, 102, 97));
        consumer.start();
        assertTrue(job.get(10, TimeUnit.SECONDS));
        assertEquals(0, users.checkNanos(100, 101));
        assertTrue(users.checkNanos(101, 101) > 0);
        assertEquals(0, users.checkNanos(102, 101));
    }
}
