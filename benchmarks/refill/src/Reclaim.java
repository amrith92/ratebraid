package io.ratebraid.core;

import io.ratebraid.core.adaptive.RefillEntitlement;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** The network adapter uses the same one-wait budget and wire layout as Variable. */
final class Reclaim extends Fenced {
    private static final int LOAN = 8;
    private final RefillEntitlement budget;
    private boolean tried, busy, peerBusy;
    private long observed;
    int exported, imported, waits;
    long waitTime;

    Reclaim(int id, long epoch, ArrayBlockingQueue<Frame> tx) {
        super(id, epoch, tx);
        budget = new RefillEntitlement(epoch, id, 50, 10, Variable.STEP);
    }

    @Override
    void poll(long t) {
        budget.openBurst(t);
        now = t;
        exported = imported = 0;
        tried = false;
        while (inbox.peek() != null && inbox.peek().at() < t) {
            accept(inbox.remove()); // Old messages can update a hint, never the balance.
        }
    }

    @Override
    boolean accept(Frame f) {
        if (f.epoch() != epoch || f.from() != 1 - owner || f.kind() != LOAN || f.at() > now
                || f.at() <= observed || f.credit() < 0 || f.credit() > 40) {
            return false;
        }
        observed = f.at();
        peerBusy = f.credit() == 0;
        if (!budget.accept(new RefillEntitlement.Loan(f.epoch(), f.from(), f.at(), (int) f.credit()))) {
            return false;
        }
        received++;
        imported = (int) f.credit();
        return true;
    }

    boolean ready() throws InterruptedException {
        if (budget.hasPermit())
            return true;
        if (tried)
            return false;
        tried = true;
        // Under sustained two-sided saturation, consume queued messages without parking.
        long start = System.nanoTime();
        boolean park = !(busy && peerBusy);
        if (park)
            waits++;
        for (int i = 0; i < 64; i++) {
            long left = 250_000 - (System.nanoTime() - start);
            Frame f = !park || left <= 0 ? inbox.poll() : inbox.poll(left, TimeUnit.NANOSECONDS);
            if (f == null || accept(f) || observed == now)
                break;
        }
        if (park)
            waitTime += System.nanoTime() - start;
        return budget.hasPermit();
    }

    void commit() {
        budget.commit();
    }

    @Override
    void closeWindow(long t) {
        var loan = budget.closeBurst();
        exported = loan.permits();
        if (exported > 0 || !busy) {
            if (!out.offer(new Frame(epoch, owner, LOAN, 0, t / Variable.STEP, t, exported, Variable.STEP))) {
                dropped++;
            } else if (exported > 0) {
                sends++;
            } else {
                statuses++;
            }
        }
        busy = exported == 0;
    }
}
