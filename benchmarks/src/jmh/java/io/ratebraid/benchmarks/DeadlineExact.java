package io.ratebraid.benchmarks;

import static io.ratebraid.benchmarks.ArchetypeReplay.*;

/**
 * Specialized exact baseline for unit-burst keyed budgets, monotonic time
 * and one permit per transaction. Every live key has exactly one FIFO record
 * because it cannot be admitted again until its previous debt expires.
 * Reclaims due heads, not arbitrary slots. Dynamic mode grows and shrinks
 * both the map and the queue. Fixed mode denies on safe capacity overflow.
 */
final class DeadlineExact implements Gate {
    static final class Scope {
        final DebtMap map;
        final Lifecycle lifecycle;
        final boolean fixed;
        long[] queue;
        int head, size;
        Scope(int capacity, Lifecycle lifecycle) {
            this.lifecycle = lifecycle;
            fixed = capacity != 0;
            map = new DebtMap(capacity, lifecycle, false);
            queue = new long[fixed ? capacity : 16];
            lifecycle.allocate(8L * queue.length);
        }
        void expire(long now) {
            while (size > 0) {
                long key = queue[head];
                lifecycle.probes++;
                int slot = map.index(key);
                if (map.keys[slot] != key) {
                    throw new AssertionError("missing deadline");
                }
                if (map.debt[slot] > now) {
                    break;
                }
                map.delete(slot);
                lifecycle.expired++;
                head = (head + 1) & (queue.length - 1);
                size--;
            }
            if (!fixed && map.keys.length > 16 && map.live * 8L < map.keys.length) {
                map.rebuild(now);
            }
            if (!fixed && queue.length > 16 && size * 8L < queue.length) {
                int cap = 16;
                while (cap < size * 2L) {
                    cap *= 2;
                }
                resize(cap);
            }
            if (size != map.live) {
                throw new AssertionError("queue/map mismatch");
            }
        }
        void resize(int cap) {
            long[] old = queue;
            lifecycle.rebuilds++;
            lifecycle.copySlots += size;
            lifecycle.allocate(8L * cap);
            queue = new long[cap];
            for (int i = 0; i < size; i++) {
                queue[i] = old[(head + i) & (old.length - 1)];
            }
            lifecycle.moved += size;
            head = 0;
            lifecycle.bytes -= 8L * old.length;
        }
        void debit(long key, long deadline, long now) {
            if (map.get(key) != 0) {
                throw new AssertionError("duplicate live debt");
            }
            if (size == queue.length) {
                if (fixed) {
                    throw new AssertionError("fixed queue overflow");
                }
                resize(queue.length * 2);
            }
            map.put(key, deadline, now);
            queue[(head + size) & (queue.length - 1)] = key;
            size++;
        }
    }
    final Limit[] limits;
    final Scope[] scopes;
    long rootFinish, last;
    DeadlineExact(Scenario scenario, int capacity, Lifecycle lifecycle) {
        limits = scenario.limits();
        if (scenario.members() != 1 || !limits[0].pinned()) {
            throw new IllegalArgumentException();
        }
        scopes = new Scope[limits.length];
        for (int i = 1; i < limits.length; i++) {
            if (limits[i].burst() != 1 || limits[i].pinned()) {
                throw new IllegalArgumentException("unit-burst keyed only");
            }
            scopes[i] = new Scope(capacity, lifecycle);
        }
    }
    public boolean admit(Request r) {
        if (r.time < last) {
            throw new IllegalArgumentException("nonmonotonic time");
        }
        last = r.time;
        boolean ok = rootFinish <= r.time + (limits[0].burst() - 1L) * limits[0].interval();
        for (int i = 1; i < scopes.length; i++) {
            Scope scope = scopes[i];
            scope.expire(r.time);
            if (scope.map.get(r.keys[i]) != 0 || !scope.map.canInsert(r.keys[i])) {
                ok = false;
            }
        }
        if (!ok) {
            return false;
        }
        rootFinish = Math.max(rootFinish, r.time) + limits[0].interval();
        for (int i = 1; i < scopes.length; i++) {
            scopes[i].debit(r.keys[i], r.time + limits[i].interval(), r.time);
        }
        return true;
    }
    public long entries() {
        long total = 0;
        for (int i = 1; i < scopes.length; i++) {
            total += scopes[i].size;
        }
        return total;
    }
    public long arrayBytes() {
        long total = 0;
        for (int i = 1; i < scopes.length; i++) {
            total += 16L * scopes[i].map.keys.length + 8L * scopes[i].queue.length;
        }
        return total;
    }
}
