package io.ratebraid.core;

import static io.ratebraid.core.Owner.*;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Two single-writer owners. The protocol only operates on a trusted common
 * grid with full refill between batches. Counts never reset within an epoch.
 * A snapshot can repair a missed send without recreating any earlier rights.
 */
final class Variable extends Fenced {
    static final int SNAP = 7, BEAT = 32, BASE = 50, FLOOR = 10;
    static final long STEP = 61 * U;
    final long waitNanos;
    long exported, imported, latest, nextBeat = Long.MAX_VALUE;
    int units = BASE, used, opening, waitCount;
    boolean demand, peerDemand, tried, closed = true;
    long waitTime;
    Variable(int id, long generation, ArrayBlockingQueue<Frame> tx, long allowance) {
        super(id, generation, tx);
        if (allowance < 0)
            throw new IllegalArgumentException();
        waitNanos = allowance;
    }
    // Each side receives floor(RATE * units/100). Discard fractional dust.
    static long share(int n) {
        return RATE * n / 100;
    }
    long cap() {
        return units * U;
    }
    long rate() {
        return share(units);
    }
    @Override
    boolean accept(Frame f) {
        if (closed || f.kind() != SNAP || f.epoch() != epoch || f.from() != 1 - owner || f.at() <= 0
                || f.at() % STEP != 0 || f.at() > now || f.at() <= latest || f.serial() != f.at() / STEP
                || f.credit() < imported || f.credit() - imported > 90 - units
                || (f.lane() != 0 && f.lane() != 1) || f.rate() != STEP)
            return false;
        int delta = (int) (f.credit() - imported);
        if (delta != 0) {
            // All imported units were detached idle or have since fully
            // refilled. An old snapshot cannot issue the same unit twice.
            units += delta;
            if (local.resize(now, rate(), cap(), delta * U) != 0)
                throw new AssertionError("import");
            imported = f.credit();
            received++;
        }
        latest = f.at();
        peerDemand = f.lane() == 1;
        return true;
    }
    void drain(boolean includeNow) {
        for (int i = 0; i < 64; i++) {
            Frame f = inbox.peek();
            if (f == null || f.at() > now || (!includeNow && f.at() == now))
                break;
            if (!accept(inbox.remove()))
                dropped++;
        }
    }
    @Override
    void poll(long t) {
        if (!closed || t <= 0 || t - now != STEP)
            throw new IllegalArgumentException("full-refill grid only");
        advance(t);
        closed = false;
        tried = false;
        used = 0;
        drain(false);
        opening = units;
    }
    // Only count offers already queued on this owner. No peer or future traffic.
    boolean ready(long t, int queued) {
        if (closed || t != now)
            throw new IllegalStateException();
        if (local.prepareLocal(0, 0, t) == 0)
            return true;
        if (used != units)
            throw new AssertionError("balance");
        boolean shifted = opening < BASE || (opening == BASE && peerDemand && !demand);
        if (tried || waitNanos == 0 || !shifted || queued < 2)
            return false;
        tried = true;
        waitCount++;
        long begin = System.nanoTime();
        try {
            for (int i = 0; i < 64 && used == units; i++) {
                long left = waitNanos - (System.nanoTime() - begin);
                if (left <= 0)
                    break;
                Frame f = inbox.poll(left, TimeUnit.NANOSECONDS);
                if (f == null)
                    break;
                if (f.at() > now)
                    throw new IllegalStateException("future tick");
                if (!accept(f))
                    dropped++;
                if (latest == now)
                    break;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        waitTime += System.nanoTime() - begin;
        return local.prepareLocal(0, 0, t) == 0;
    }
    void commit(long t) {
        if (closed || now != t || used >= units)
            throw new IllegalStateException();
        local.commitLocal(0, 0, t);
        used++;
    }
    @Override
    void closeWindow(long t) {
        if (closed || t != now)
            throw new IllegalStateException();
        // Use only completed local spends and the preceding demand signal.
        // A former borrower can return the whole surplus on a reversal.
        boolean hot = used >= BASE || (used == units && offers > used);
        boolean lend = peerDemand || (demand && units >= BASE);
        int retain = Math.max(used, lend ? FLOOR : BASE);
        int q = Math.max(0, units - retain);
        if (q != 0) {
            units -= q;
            long cut = local.detachIdle(now, rate(), cap(), q * U);
            if (cut != q * U)
                throw new AssertionError("debit before send");
            exported = Math.addExact(exported, q);
        }
        if (q != 0 || hot != demand || round >= nextBeat) {
            var f = new Frame(epoch, owner, SNAP, hot ? 1 : 0, t / STEP, t, exported, STEP);
            if (out.offer(f)) {
                if (q != 0)
                    sends++;
                else
                    statuses++;
                nextBeat = round + BEAT;
            } else {
                dropped++;
                nextBeat = round + 1;
            }
        }
        demand = hot;
        closed = true;
        round++;
        previousClose = t;
        offers = 0;
    }
}
