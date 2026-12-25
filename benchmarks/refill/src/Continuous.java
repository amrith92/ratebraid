package io.ratebraid.core;

import io.ratebraid.core.adaptive.ContinuousEntitlement;
import java.util.concurrent.ArrayBlockingQueue;

/** One continuous home bucket. Only reporting cadence changes between the sharing arms. */
final class Continuous extends Fenced {
    static final long COST = 12_200_000_000L;
    static final long TICK = 61_000_000_000L;
    final ContinuousEntitlement budget;
    final int interval;
    long sentCredit;
    long acceptedCredit;

    Continuous(int id, long generation, ArrayBlockingQueue<Frame> queue, int interval) {
        super(id, generation, queue);
        this.interval = interval;
        budget = new ContinuousEntitlement(generation, id, TICK, 50, COST);
    }

    @Override
    boolean accept(Frame f) {
        long accepted = budget.accept(new ContinuousEntitlement.Offer(
                f.epoch(), f.from(), f.serial(), f.at(), f.credit()));
        if (accepted > 0) {
            acceptedCredit += accepted;
            received++;
        }
        return accepted > 0;
    }

    @Override
    void poll(long tick) {
        sentCredit = acceptedCredit = 0;
        // Give every send at least one replay step to arrive. Apply old offers
        // before rotating the interval, even when reporting on every step.
        budget.advanceTo(tick);
        while (inbox.peek() != null && inbox.peek().at() < tick) {
            accept(inbox.remove());
        }
        if (interval > 0 && round > 0 && round % interval == 0) {
            var report = budget.settle(tick);
            if (report.credit() > 0) {
                var frame = new Frame(epoch, owner, 9, 0, report.start(), report.end(), report.credit(), COST);
                if (out.offer(frame)) {
                    sentCredit = report.credit();
                    sends++;
                } else {
                    dropped++;
                }
            }
        }
    }

    @Override
    void closeWindow(long tick) {
        round++;
    }
}
