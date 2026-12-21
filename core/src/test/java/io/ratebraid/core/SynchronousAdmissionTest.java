package io.ratebraid.core;

import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.concurrent.FutureTask;

import static org.junit.jupiter.api.Assertions.*;

class SynchronousAdmissionTest {
    static final SurvivalAdmission.Authority AUTH = new SurvivalAdmission.Authority() {
        @Override
        public boolean verified(long k, long t) {
            return k % 5 == 0;
        }

        @Override
        public boolean eligibleNewcomer(long k, long t) {
            return k % 3 != 0;
        }
    };

    static SurvivalAdmission build(int slots, SurvivalAdmission.Authority auth, ReadyAdmission.KeyGate ledger) {
        var ordinary = new SurvivalAdmission.Lane(8, 20, new DebtPlan(512, 1000, 200));
        var newcomers = new SurvivalAdmission.Lane(4, 20, new DebtPlan(256, 1000, 200));
        var policy = new SurvivalAdmission.Policy(768, 0, ordinary, newcomers, 85, 32, slots, 17, 100);
        return new SurvivalAdmission(policy, auth, ledger, 0, new Random(313));
    }

    @Test
    void matchesIssueThenAdmit() {
        for (int slots : new int[]{1, 16, 64}) {
            var a = build(slots, AUTH, (k, t) -> k % 13 == 0 ? 1 : 0);
            var b = build(slots, AUTH, (k, t) -> k % 13 == 0 ? 1 : 0);
            var rng = new Random(313);
            long now = 0;
            for (int i = 0; i < 20000; i++) {
                now += rng.nextInt(20);
                int n = rng.nextInt(33);
                long[] keys = new long[n];
                byte[] x = new byte[n], y = new byte[n];
                var objects = new SurvivalAdmission.Ticket[n];
                boolean[] flags = new boolean[n];
                if (i % 35 == 0) {
                    var audit = new SurvivalAdmission.Audit(now, 500, 500, 1, 500);
                    a.update(audit, now);
                    b.update(audit, now);
                }
                for (int j = 0; j < n; j++) {
                    keys[j] = rng.nextInt(40);
                    flags[j] = rng.nextBoolean();
                    if (flags[j]) {
                        objects[j] = a.issue(keys[j], now);
                    }
                }
                assertEquals(a.admit(keys, objects, x, n, now), b.admitFresh(keys, flags, y, n, now));
                for (int j = 0; j < n; j++) {
                    assertEquals(objects[j] != null, flags[j]);
                }
                assertArrayEquals(x, y);
                assertEquals(a.state(now), b.state(now));
            }
        }
    }

    @Test
    void mutualExclusionAtExpiryAndAfterRefusal() {
        var g = build(1, AUTH, (k, t) -> k == 2 ? 1 : 0);
        var t = g.issue(1, 0);
        assertNotNull(t);
        boolean[] flag = {true};
        byte[] result = new byte[1];
        g.admitFresh(new long[]{2}, flag, result, 1, 16);
        assertFalse(flag[0]);
        flag[0] = true;
        assertEquals(0, g.admitFresh(new long[]{2}, flag, result, 1, 17));
        assertTrue(flag[0]);
        assertEquals(0, g.admit(new long[]{1}, new SurvivalAdmission.Ticket[]{t}, result, 1, 17));
        assertEquals(SurvivalAdmission.INVALID_CREDENTIAL, result[0]);
        assertNull(g.issue(1, 33));
        assertNotNull(g.issue(1, 34));
    }

    @Test
    void failClosedOnMutationAndRejectForeignThread() throws Exception {
        long[] keys = {1};
        byte[] out = new byte[1];
        boolean[] flags = {true};
        var g = build(1, new SurvivalAdmission.Authority() {
            @Override
            public boolean verified(long k, long t) {
                return false;
            }

            @Override
            public boolean eligibleNewcomer(long k, long t) {
                keys[0] = 3;
                return true;
            }
        }, (k, t) -> {
            throw new AssertionError();
        });
        assertThrows(IndexOutOfBoundsException.class, () -> g.admitFresh(keys, new boolean[0], out, 1, 0));
        assertEquals(0, g.admitFresh(keys, flags, out, 1, 0));
        assertEquals(SurvivalAdmission.INVALID_CREDENTIAL, out[0]);
        var task = new FutureTask<>(() -> assertThrows(IllegalStateException.class,
                () -> g.admitFresh(keys, flags, out, 1, 1)));
        new Thread(task).start();
        task.get();
    }

    @Test
    void thrownAuthorityKeepsPriorSlotAndReleasesOwner() {
        var g = build(64, new SurvivalAdmission.Authority() {
            @Override
            public boolean verified(long k, long t) {
                return false;
            }

            @Override
            public boolean eligibleNewcomer(long k, long t) {
                if (k == 2) {
                    throw new ArithmeticException();
                }
                return true;
            }
        }, (k, t) -> 0);
        assertThrows(ArithmeticException.class, () -> g.admitFresh(
                new long[]{1, 2}, new boolean[]{true, true}, new byte[2], 2, 0));
        assertNull(g.issue(1, 16));
        assertNotNull(g.issue(1, 17));
    }

    @Test
    void occupiedSlotAndDuplicateStayDistinctFromGrant() {
        var guard = build(1, AUTH, (k, t) -> 0);
        boolean[] flags = {false, true, true, true};
        byte[] result = {9, 9, 9, 9};
        assertEquals(2, guard.admitFresh(new long[]{1, 1, 2}, flags, result, 3, 0));
        assertArrayEquals(new boolean[]{false, true, false, true}, flags);
        assertArrayEquals(new byte[]{ReadyAdmission.GRANTED, SurvivalAdmission.DUPLICATE,
                ReadyAdmission.GRANTED, 9}, result);
        assertEquals(1, guard.state(0).issued());
        assertEquals(0, guard.state(0).redeemed());
        assertNull(guard.issue(4, 16));
        assertNotNull(guard.issue(4, 17));
    }

    @Test
    void unrelatedCallbackCannotRedirectAnAlreadyAuthorizedKey() {
        long[] keys = {1, 5};
        var guard = build(1, new SurvivalAdmission.Authority() {
            @Override
            public boolean verified(long k, long t) {
                keys[0] = 999;
                return false;
            }

            public boolean eligibleNewcomer(long k, long t) {
                return k == 1;
            }
        }, (k, t) -> {
            assertTrue(k == 1 || k == 5);
            return 0;
        });
        guard.update(new SurvivalAdmission.Audit(0, 500, 500, 1, 500), 0);
        assertEquals(2, guard.admitFresh(keys, new boolean[]{true, false}, new byte[2], 2, 0));
        assertEquals(999, keys[0]);
    }

    @Test
    void mailboxPreservesOrderAndClearsStaleGrantsOnFailure() throws Exception {
        var log = new StringBuilder();
        var guard = build(1, new SurvivalAdmission.Authority() {
            @Override
            public boolean verified(long k, long t) {
                return false;
            }

            public boolean eligibleNewcomer(long k, long t) {
                log.append("issue").append(k);
                return true;
            }
        }, (k, t) -> 0);
        var boxes = new OwnerMailbox[1];
        var publisher = new FutureTask<>(() -> {
            for (int i = 1; i <= 7; i++) {
                assertTrue(boxes[0].offer(100 + i, i, i == 1 ? 0 : 10));
            }
            return true;
        });
        var ingress = new Thread(publisher);
        boxes[0] = new OwnerMailbox(ingress, Thread.currentThread(), 8, 50);
        var dispatch = MailboxAdmission.synchronous(boxes[0], guard, 3, k -> {
            log.append("candidate").append(k);
            if (k == 5) {
                throw new ArithmeticException();
            }
            return true;
        });
        ingress.start();
        assertTrue(publisher.get());
        assertEquals(3, dispatch.drain(50));
        assertEquals("candidate2issue2candidate3", log.toString());
        assertEquals(MailboxAdmission.EXPIRED, dispatch.decision(0));
        assertEquals(ReadyAdmission.GRANTED, dispatch.decision(1));
        assertEquals(ReadyAdmission.GRANTED, dispatch.decision(2));
        assertEquals(1, guard.state(50).redeemed());
        assertThrows(ArithmeticException.class, () -> dispatch.drain(51));
        assertEquals(104, dispatch.requestId(0));
        for (int i = 0; i < dispatch.size(); i++) {
            assertEquals(ReadyAdmission.SERVICE_LIMIT, dispatch.decision(i));
        }
        assertEquals(1, dispatch.drain(52));
        assertEquals(107, dispatch.requestId(0));
        assertEquals(ReadyAdmission.GRANTED, dispatch.decision(0));
        assertEquals(1, guard.state(52).issued());
    }
}
