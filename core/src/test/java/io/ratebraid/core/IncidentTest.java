package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Random;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

final class IncidentTest {
    private static final SurvivalAdmission.Authority AUTH = new SurvivalAdmission.Authority() {
        public boolean verified(long key, long t) {
            return key >= 100;
        }

        public boolean eligibleNewcomer(long key, long t) {
            return key < 10;
        }
    };

    private static SurvivalAdmission.Policy policy() {
        var a = new SurvivalAdmission.Lane(10, 100, new DebtPlan(1000, 10000, 1000));
        var b = new SurvivalAdmission.Lane(1, 100, new DebtPlan(50, 10000, 1000));
        return new SurvivalAdmission.Policy(1050, 0, a, b, 70, 16, 64, 100, 200);
    }

    private static SurvivalAdmission guard(OutcomeAudit audit) {
        return new SurvivalAdmission(policy(), AUTH, (k, t) -> 0, 0, new Random(9), 20, audit);
    }

    @Test
    void capacityIsHeldAcrossSetsForOrdinaryOpenEvenWithoutReports() {
        for (boolean rank : new boolean[]{true, false}) {
            var g = guard(null);
            if (rank) {
                g.update(new SurvivalAdmission.Audit(0, 100, 100, 0, 100), 0);
            }
            byte[] out = new byte[1];
            for (int i = 100; i < 108; i++) {
                assertEquals(1, g.admit(new long[]{i}, null, out, 1, 0));
            }
            assertEquals(0, g.admit(new long[]{108}, null, out, 1, 0));
            assertEquals(SurvivalAdmission.RESERVED, out[0]);
            assertEquals(2, g.admit(new long[]{12, 13}, null, new byte[2], 2, 0));
            assertEquals(10, g.state(0).ordinary().live());
        }
        assertThrows(IllegalArgumentException.class, () ->
                new SurvivalAdmission(policy(), AUTH, (k, t) -> 0, 0, new Random(9), 31, null));
    }

    @Test
    void inventoryStillProtectsOpenWhenAllServiceHasRefilled() {
        var small = new SurvivalAdmission.Lane(10, 1, new DebtPlan(10, 1000, 500));
        var p = new SurvivalAdmission.Policy(60, 0, small, policy().newcomers(), 70, 16, 64, 100, 200);
        var g = new SurvivalAdmission(p, AUTH, (k, t) -> 0, 0, new Random(1), 20, null);
        for (int i = 0; i < 8; i++) {
            assertEquals(1, g.admit(new long[]{100 + i}, null, new byte[1], 1, i));
        }
        assertEquals(0, g.admit(new long[]{200}, null, new byte[1], 1, 50));
        assertEquals(2, g.admit(new long[]{3, 4}, null, new byte[2], 2, 51));
    }

    @Test
    void auditIncludesRefusedWorkAndExcludesTicketRecipientsAndDuplicateEntries() {
        var samples = new ArrayList<OutcomeAudit.Sample>();
        var a = new OutcomeAudit(1, 1000, samples::add);
        var g = guard(a);
        assertThrows(IllegalStateException.class, () -> guard(a));
        assertThrows(IllegalStateException.class, () ->
                g.update(new SurvivalAdmission.Audit(0, 1000, 1000, 0, 1000), 0));
        var ticket = g.issue(1, 0);
        assertNotNull(ticket);
        for (int j = 0; j < 100; j++) {
            g.admit(new long[]{100 + j, 11, 11}, null, new byte[3], 3, 0);
        }
        g.admit(new long[]{1}, new SurvivalAdmission.Ticket[]{ticket}, new byte[1], 1, 0);
        assertEquals(201, samples.size());
        assertEquals(OutcomeAudit.Lane.TICKET, samples.get(200).lane());
        var other = new OutcomeAudit(1, 2, x -> { });
        for (var s : samples) {
            assertFalse(other.resolve(s, true));
            if (s.principal() != 101) {
                assertTrue(a.resolve(s, s.lane() != OutcomeAudit.Lane.OPEN));
                assertFalse(a.resolve(s, false));
            }
        }
        var report = g.closeAudit(10);
        assertEquals(1, report.missing());
        assertEquals(1, report.ticketGood());
        assertEquals(new SurvivalAdmission.Audit(0, 99, 100, 0, 100), report.decision());
        assertTrue(g.state(10).prioritizingVerified());
        assertFalse(a.resolve(samples.get(2), true));
        assertFalse(g.state(200).prioritizingVerified());
    }

    @Test
    void unresolvedBiasedOverflowAndOldWindowsCannotConferPriority() {
        for (int mode = 0; mode < 3; mode++) {
            var samples = new ArrayList<OutcomeAudit.Sample>();
            var a = new OutcomeAudit(1, mode == 1 ? 199 : 200, samples::add);
            var g = guard(a);
            for (int i = 0; i < 100; i++) {
                g.admit(new long[]{100 + i, 99}, null, new byte[2], 2, 0);
            }
            for (var sample : samples) {
                if (mode != 0 || sample.principal() >= 100) {
                    a.resolve(sample, sample.principal() >= 100);
                }
            }
            long t = mode == 2 ? 200 : 100;
            var r = g.closeAudit(t);
            assertEquals(mode == 1, r.overflow());
            assertFalse(g.state(t).prioritizingVerified());
            if (mode == 0) {
                assertEquals(100, r.decision().openGood());
            }
            assertThrows(IllegalArgumentException.class, () -> g.closeAudit(t));
        }
    }

    @Test
    void leakageIntervalsContainEveryCompletionOfMissingLabels() {
        var samples = new ArrayList<OutcomeAudit.Sample>();
        var a = new OutcomeAudit(1, 99, samples::add);
        a.bind(0);
        for (var lane : OutcomeAudit.Lane.values()) {
            for (int i = 0; i < 3; i++) {
                a.observe(lane, i, 0);
            }
        }
        for (var sample : samples) {
            if (sample.principal() != 2) {
                a.resolve(sample, sample.principal() == 0);
            }
        }
        var r = a.finish(1);
        assertEquals(new OutcomeAudit.Range(0.2, 0.5), r.verifiedLeakage());
        assertEquals(new OutcomeAudit.Range(1.0 / 3, 2.0 / 3), r.ticketLeakage());
        assertEquals(new OutcomeAudit.Range(0, 1), a.finish(2).verifiedLeakage());
        var one = new SurvivalAdmission.Lane(1, 100, new DebtPlan(1000, 10000, 100));
        var p = new SurvivalAdmission.Policy(1050, 0, one, policy().newcomers(), 50, 4, 1, 100, 200);
        assertThrows(IllegalArgumentException.class, () ->
                new SurvivalAdmission(p, AUTH, (k, t) -> 0, 0, new Random(1), 10, null));
    }

    @Test
    void sustainedAgainstExactFractionalCreditOracleAndExplicitLifetime() {
        var rng = new Random(313);
        for (long lifetime : new long[]{1, 31, 64, 65, 1009, 123456}) {
            for (int capacity : new int[]{1, 4, 20, 200}) {
                int burst = Math.min(7, capacity);
                var a = DebtPlan.sustained(capacity, lifetime).new Account(7);
                long width = (lifetime + 63) / 64;
                long d = (65 * width + capacity - burst) / (capacity - burst + 1);
                long credit = burst * d, t = 0;
                var due = new ArrayDeque<Long>();
                for (int i = 0; i < 5000; i++) {
                    long dt = rng.nextInt((int) (3 * d));
                    a.advance(dt);
                    t += dt;
                    while (!due.isEmpty() && due.getFirst() <= t) {
                        due.removeFirst();
                    }
                    credit = Math.min(burst * d, credit + dt);
                    assertEquals(credit / d, a.available());
                    assertEquals(due.size(), a.snapshot().live());
                    int take = rng.nextInt(a.available() + 1);
                    for (int j = 0; j < take; j++) {
                        a.commit(false);
                        due.addLast((t / width + 65) * width);
                    }
                    credit -= take * d;
                    assertTrue(due.size() <= capacity);
                }
                a.advance(Long.MAX_VALUE);
                assertEquals(burst, a.available());
            }
        }
        assertThrows(IllegalArgumentException.class, () -> DebtPlan.sustained(0, 100));
        assertThrows(IllegalArgumentException.class, () -> DebtPlan.sustained(1, Long.MAX_VALUE));
    }

    @Test
    void compositionHasNoPartialDebitsAndMappingExceptionClearsScratch() {
        var limiter = RatebraidLimiter.builder().withExactLedger(100).build();
        var principal = limiter.bind(new LimitPolicy("principal", 1, 1, 60));
        var route = limiter.bindPinned(new LimitPolicy("route", 1, 1, 60), 7);
        var bad = new AtomicBoolean(true);
        var gate = new ComposedKeyGate(limiter, principal, new ComposedKeyGate.Requirement(route, key -> {
            if (bad.getAndSet(false)) {
                throw new IllegalArgumentException();
            }
            return 7;
        }));
        assertThrows(IllegalArgumentException.class, () -> gate.checkNanos(4, 0));
        assertEquals(0, gate.checkNanos(5, 0));
        assertTrue(gate.checkNanos(6, 0) > 0);
        assertEquals(0, principal.checkNanos(4, 0));
        assertEquals(0, principal.checkNanos(6, 0));
        assertTrue(principal.checkNanos(5, 0) > 0);
    }

    @Test
    void expiredEntriesVisibleAndSlotsReusableBeforeWork() throws Exception {
        var batch = new OwnerMailbox.Batch(2);
        var producer = Thread.currentThread();
        var handoff = new OwnerMailbox[1];
        var job = new FutureTask<>(() -> {
            var m = handoff[0];
            assertThrows(IllegalStateException.class, () -> m.offer(1, 2, 3));
            assertEquals(2, m.drain(batch, 10));
            assertTrue(batch.expired(0));
            assertFalse(batch.expired(1));
            assertFalse(m.ready());
            return batch.keys[1];
        });
        var consumer = new Thread(job);
        var m = handoff[0] = new OwnerMailbox(producer, consumer, 2, 5);
        assertThrows(IllegalStateException.class, m::ready);
        assertTrue(m.offer(0, 80, 5));
        assertTrue(m.offer(1, 81, 6));
        assertFalse(m.offer(2, 82, 7));
        consumer.start();
        assertEquals(81L, job.get(5, TimeUnit.SECONDS));
        assertTrue(m.offer(3, 83, 8));
    }

    @Test
    void concurrentNoLossOrDuplicateAcrossRingWrap() throws Exception {
        var handoff = new OwnerMailbox[1];
        int n = 250000;
        var job = new FutureTask<>(() -> {
            var b = new OwnerMailbox.Batch(7);
            int received = 0;
            while (received < n && !Thread.interrupted()) {
                int count = handoff[0].drain(b, n);
                if (count == 0) {
                    Thread.yield();
                }
                for (int i = 0; i < count; i++) {
                    assertEquals(received, b.ids[i]);
                    assertEquals(~received, b.keys[i]);
                    assertEquals(received++, b.times[i]);
                    assertFalse(b.expired(i));
                }
            }
            return received;
        });
        var consumer = new Thread(job);
        var m = handoff[0] = new OwnerMailbox(Thread.currentThread(), consumer, 16, n + 1L);
        consumer.setDaemon(true);
        consumer.start();
        long start = System.nanoTime();
        try {
            for (int i = 0; i < n; i++) {
                while (!m.offer(i, ~i, i)) {
                    if (job.isDone()) {
                        fail("early consumer completion after " + job.get() + " items");
                    }
                    if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(20)) {
                        fail("consumer stalled at item " + i);
                    }
                    Thread.yield();
                }
                if ((i & 1023) == 0) {
                    start = System.nanoTime();
                }
            }
            assertEquals(n, job.get(20, TimeUnit.SECONDS));
        } finally {
            consumer.interrupt();
        }
    }
}
