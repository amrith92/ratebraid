package io.ratebraid.core;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A policy-local, bounded virtual-time debt ledger. Pinned keys have scalar state. In the default
 * mode every accepted keyed permit is mirrored to all sketch rows, including permits granted by an
 * exact hot entry. A cold key uses the minimum of its cells; collisions can only increase debt. In
 * exact-first mode live residents cannot be replaced. Only overflow commits write the sketch. All
 * accesses (including diagnostics) must hold lock.
 */
final class PermitLedger {

    private static final double REBASE_AT = 1_000_000_000d;
    private static final boolean MULTICORE = Runtime.getRuntime().availableProcessors() > 1;

    private static final int COMPOSITE_SPINS = MULTICORE ? 256 : 0;
    private final boolean pinned;
    private final boolean fixed;
    private final int pinnedSpins;
    private double pinnedTat;
    private long pinnedCount;
    private long pinnedEpoch;
    final ReentrantLock lock = new ReentrantLock();
    private final double[][] debt;
    private final long[][] fixedDebt;
    // Sub-nano-permit parts of each virtual timestamp, only for fractional
    // or leased rates. Sketch minima and maxima compare the pair as a unit.
    private final int[][] fixedResidues;
    private final long[] salts;
    private final PrimitiveHotCache hot;
    final PrimitiveDebtTable exact;
    final PackedLedger packed;
    long spills;
    long spillDenials;
    private final long[][] counts;
    private final long[][] epochs;
    private final long observationNanos;
    private final int width;
    private final int widthMask;
    private long observationEpoch;
    final Probe singleProbe = new Probe();
    private boolean initialized;
    private long lastNanos;
    private double virtualNow;
    private double previousRate;
    private long previousGeneration;
    private double initialDebt;
    private long fixedNow;
    private long fixedPinnedTat;
    private long fixedInitialDebt;
    private long fixedRate;
    private long fixedCap;
    private long fixedRemainder;

    PermitLedger(
            int capacity,
            int depth,
            int width,
            Duration observationWindow,
            boolean fixed,
            boolean fractional) {
        this(capacity, depth, width, observationWindow, fixed, fractional, false);
    }

    PermitLedger(
            int capacity,
            int depth,
            int width,
            Duration observationWindow,
            boolean fixed,
            boolean fractional,
            boolean exactFirst) {
        this(capacity, depth, width, observationWindow, fixed, fractional, exactFirst, null);
    }

    PermitLedger(
            int capacity,
            int depth,
            int width,
            Duration observationWindow,
            boolean fixed,
            boolean fractional,
            boolean exactFirst,
            PackedLedger packed) {
        this.packed = packed;
        this.fixed = fixed;
        this.pinned = false;
        this.pinnedSpins = 0;
        this.hot =
                exactFirst || packed != null ? null : new PrimitiveHotCache(capacity, fractional);
        this.exact = exactFirst ? new PrimitiveDebtTable(capacity, fractional) : null;
        this.width = width;
        this.widthMask = (width & (width - 1)) == 0 ? width - 1 : -1;
        this.counts = exactFirst || packed != null ? null : new long[depth][width];
        this.epochs = exactFirst || packed != null ? null : new long[depth][width];
        this.observationNanos = observationWindow.toNanos();
        this.debt = fixed ? null : new double[depth][width];
        this.fixedDebt = fixed && packed == null ? new long[depth][width] : null;
        this.fixedResidues = fractional && packed == null ? new int[depth][width] : null;
        this.salts = new long[packed == null ? depth : 0];
        for (int i = 0; i < salts.length; i++) {
            salts[i] = ThreadLocalRandom.current().nextLong();
        }
    }

    /** A construction-time, non-evictable aggregate key. No sketch or hot-cache state. */
    PermitLedger(Duration observationWindow, int spins, boolean fixed, boolean closedChild) {
        this.fixed = fixed;
        pinned = true;
        // A compiled composition can collapse to one hot child. Retain
        // the first-lock wait policy without retaining the parent's lock.
        int defaultSpins = closedChild ? COMPOSITE_SPINS : 0;
        pinnedSpins = MULTICORE && spins >= 0 ? spins : defaultSpins;
        observationNanos = observationWindow.toNanos();
        width = 0;
        widthMask = -1;
        hot = null;
        exact = null;
        packed = null;
        counts = null;
        epochs = null;
        debt = null;
        fixedDebt = null;
        fixedResidues = null;
        salts = null;
    }

    // A short critical section commonly completes before an AQS park/unpark.
    // Bound the spin and retain the blocking fallback; never reject on contention.
    void acquire() {
        if (pinnedSpins > 0) {
            acquireWithSpins(pinnedSpins);
        } else {
            lock.lock();
        }
    }

    void acquireComposite() {
        acquireWithSpins(COMPOSITE_SPINS);
    }

    private void acquireWithSpins(int spins) {
        if (lock.tryLock()) {
            return;
        }
        for (int i = 0; i < spins; i++) {
            Thread.onSpinWait();
            if (!lock.isLocked() && lock.tryLock()) {
                return;
            }
        }
        lock.lock();
    }

    boolean initialized() {
        return initialized;
    }

    long effectiveNow(long now) {
        return initialized && now - lastNanos < 0 ? lastNanos : now;
    }

    void advance(long now, double rate, long generation, double coldStartDebt) {
        if (!initialized) {
            initialized = true;
            lastNanos = now;
            observationEpoch = Math.floorDiv(now, observationNanos);
            previousRate = rate;
            previousGeneration = generation;
            initialDebt = coldStartDebt;
            pinnedTat = coldStartDebt;
            return;
        }
        long elapsed = now - lastNanos;
        if (elapsed > 0) {
            // No retroactive refill over an unknown gap between distinct grants.
            if (previousGeneration == generation) {
                virtualNow += elapsed / 1_000_000_000d * Math.min(previousRate, rate);
            }
            lastNanos = now;
            observationEpoch = Math.floorDiv(now, observationNanos);
            if (virtualNow >= REBASE_AT) {
                if (pinned) {
                    pinnedTat = Math.max(0d, pinnedTat - virtualNow);
                } else {
                    // The mirrored ledger is authoritative on every cache miss.
                    for (double[] row : debt) {
                        for (int i = 0; i < row.length; i++) {
                            row[i] = Math.max(0d, row[i] - virtualNow);
                        }
                    }
                    hot.clear();
                    initialDebt = Math.max(0d, initialDebt - virtualNow);
                }
                virtualNow = 0d;
            }
        }
        previousRate = rate;
        previousGeneration = generation;
    }

    void precompute(long key, Probe probe) {
        if (!pinned && exact == null && packed == null) {
            computeCells(key, probe);
        }
    }

    private void computeCells(long key, Probe probe) {
        if (pinned) {
            return;
        }
        int size = salts.length;
        if (probe.cells == null || probe.cells.length < size) {
            probe.cells = new int[size];
        }
        for (int row = 0; row < size; row++) {
            probe.cells[row] = index(key, row);
        }
        probe.cellsReady = true;
    }

    /**
     * Integer refinement of the virtual-time debt model. Fixed rates are rounded DOWN once per
     * grant. Carry fractional refill only across a continuous generation, cap a huge elapsed
     * interval at MAX + 1 (enough to drain every possible outstanding debt), and rebase before any
     * addition can overflow.
     */
    void advanceFixed(long now, FixedPointQuota.Grant grant, long coldStartDebt) {
        if (packed != null) {
            packed.begin(initialized && previousGeneration != grant.generation());
        }
        if (packed == null
                && (!initialized || previousGeneration != grant.generation())
                && !pinned
                && fixedResidues == null
                && grant.rate() % FixedPointQuota.ONE != 0) {
            throw new IllegalStateException("fractional grant requires residue storage");
        }
        if (!initialized) {
            initialized = true;
            lastNanos = now;
            if (packed == null) {
                observationEpoch = Math.floorDiv(now, observationNanos);
            }
            fixedRate = grant.rate();
            fixedCap = grant.cap();
            previousGeneration = grant.generation();
            fixedInitialDebt = coldStartDebt;
            fixedPinnedTat = coldStartDebt;
            return;
        }
        long elapsed = now - lastNanos;
        if (previousGeneration != grant.generation()) {
            // Never carry fractional earned credit across a grant boundary.
            fixedRemainder = 0;
            // A new grant starts empty. Move the virtual origin past any
            // old debt in excess of the new cap (including any sub-quantum
            // residue). No stale cell can charge the smaller grant twice.
            fixedNow += Math.max(0L, fixedCap + 1 - grant.cap());
            fixedInitialDebt = fixedNow + grant.cap();
            if (pinned) {
                fixedPinnedTat = fixedInitialDebt;
            } else if (exact == null && packed == null) {
                hot.clear();
            }
        } else if (elapsed > 0) {
            if (packed != null) {
                packed.advanceWall(elapsed);
            }
            long rate = Math.min(fixedRate, grant.rate());
            // The compressed mode may also owe a rounding tick and a bounded
            // post-expiry reservation. A very large jump must drain both.
            long clamp = FixedPointQuota.MAX + (packed == null ? 1L : 2 * FixedPointQuota.ONE);
            // One nano-permit per nanosecond needs no quotient or carry.
            long advance =
                    rate == FixedPointQuota.ONE
                            ? Math.min(elapsed, clamp)
                            : FixedPointQuota.earned(elapsed, rate, fixedRemainder, clamp);
            if (advance >= clamp) {
                fixedRemainder = 0;
            } else if (rate != FixedPointQuota.ONE) {
                fixedRemainder = FixedPointQuota.remainder(elapsed, rate, fixedRemainder);
            }
            fixedNow += advance;
        }
        if (elapsed > 0) {
            lastNanos = now;
            if (packed == null) {
                observationEpoch = Math.floorDiv(now, observationNanos);
            }
        }
        // This clock belongs to exactly one pinned key. Discard residue
        // at saturation so an entire integer burst is immediately usable.
        // Keyed stripes retain independent fractional anchors instead.
        if (pinned && fixedPinnedTat <= fixedNow) {
            fixedRemainder = 0;
        }
        if (fixedNow >= FixedPointQuota.MAX) {
            if (pinned) {
                fixedPinnedTat = Math.max(0L, fixedPinnedTat - fixedNow);
            } else if (packed != null) {
                packed.rebase(fixedNow);
            } else {
                for (int r = 0; r < fixedDebt.length; r++) {
                    long[] row = fixedDebt[r];
                    for (int i = 0; i < row.length; i++) {
                        if (fixedResidues != null && row[i] < fixedNow) {
                            fixedResidues[r][i] = 0;
                        }
                        row[i] = Math.max(0L, row[i] - fixedNow);
                    }
                }
                if (exact == null) {
                    hot.clear();
                } else {
                    exact.rebase(fixedNow);
                }
            }
            fixedInitialDebt = Math.max(0L, fixedInitialDebt - fixedNow);
            fixedNow = 0;
        }
        fixedRate = grant.rate();
        fixedCap = grant.cap();
        previousGeneration = grant.generation();
    }

    private static boolean earlier(long time, int residue, long other, long otherResidue) {
        return time < other || (time == other && residue < otherResidue);
    }

    private long prepareFixed(long key, Probe probe) {
        if (fixedRate == 0 || fixedCap < FixedPointQuota.ONE) {
            return Long.MAX_VALUE;
        }
        if (packed != null) {
            if (probe.packed == null) {
                probe.packed = new PackedLedger.Plan();
            }
            return packed.prepare(
                    key,
                    fixedNow,
                    fixedRemainder,
                    fixedInitialDebt,
                    fixedCap,
                    fixedRate,
                    probe.packed);
        }
        long tat;
        int residue = 0;
        if (pinned) {
            tat = fixedPinnedTat;
        } else if (exact != null) {
            int plan = exact.locate(key, fixedNow, fixedRemainder);
            probe.slot = plan;
            if (plan >= 0) {
                tat = exact.deadline(plan);
                residue = exact.fraction(plan);
            } else if (spills == 0) {
                tat = 0;
            } else {
                // A vacancy does not imply a new identity. Inherit the
                // conservative estimate on every miss, including promotion.
                computeCells(key, probe);
                tat = Long.MAX_VALUE;
                for (int row = 0; row < salts.length; row++) {
                    int cell = probe.cells[row];
                    long candidate = fixedDebt[row][cell];
                    int part = fixedResidues == null ? 0 : fixedResidues[row][cell];
                    if (earlier(candidate, part, tat, residue)) {
                        tat = candidate;
                        residue = part;
                    }
                }
            }
            if (tat < fixedInitialDebt) {
                tat = fixedInitialDebt;
                residue = 0;
            }
        } else {
            int slot = hot.find(key);
            if (slot >= 0) {
                tat = hot.fixedTat(slot);
                residue = hot.residue(slot);
                hot.touch(slot);
            } else {
                if (!probe.cellsReady) {
                    precompute(key, probe);
                }
                tat = Long.MAX_VALUE;
                for (int row = 0; row < salts.length; row++) {
                    int cell = probe.cells[row];
                    long candidate = fixedDebt[row][cell];
                    int part = fixedResidues == null ? 0 : fixedResidues[row][cell];
                    if (earlier(candidate, part, tat, residue)) {
                        tat = candidate;
                        residue = part;
                    }
                }
                if (tat < fixedInitialDebt) {
                    tat = fixedInitialDebt;
                    residue = 0;
                }
                if (hot.repeated(key)) {
                    slot = hot.insertFixed(key, tat, residue);
                }
            }
            probe.slot = slot;
        }
        if (earlier(tat, residue, fixedNow, fixedRemainder)) {
            // Anchor at exact saturation. Rounding down leaks pre-saturation
            // credit, rounding up can suppress the final permit of a burst.
            tat = fixedNow;
            residue = (int) fixedRemainder;
        }
        probe.fixedNextTat = tat + FixedPointQuota.ONE;
        probe.fixedNextResidue = residue;
        long wait =
                FixedPointQuota.retryPermit(
                        probe.fixedNextTat - fixedNow - fixedCap,
                        residue - fixedRemainder,
                        fixedRate);
        if (wait > 0 && exact != null && probe.slot < 0) {
            spillDenials++;
        }
        return wait;
    }

    long prepare(long key, double rate, double burst, Probe probe) {
        if (fixed) {
            return prepareFixed(key, probe);
        }
        if (rate <= 0d || burst < 1d) {
            return Long.MAX_VALUE;
        }
        if (pinned) {
            double tat = Math.max(pinnedTat, virtualNow);
            probe.nextTat = tat + 1d;
            return retry((tat - virtualNow) - (burst - 1d), rate);
        }
        int slot = hot.find(key);
        double tat;
        if (slot >= 0) {
            tat = hot.tat(slot);
            hot.touch(slot);
        } else {
            if (!probe.cellsReady) {
                precompute(key, probe);
            }
            tat = estimateTat(probe);
            if (hot.repeated(key)) {
                slot = hot.insert(key, Math.max(tat, virtualNow));
            }
        }
        tat = Math.max(tat, virtualNow);
        probe.slot = slot;
        probe.nextTat = tat + 1d;
        double excess = (tat - virtualNow) - (burst - 1d);
        return retry(excess, rate);
    }

    private static long retry(double excess, double rate) {
        return excess > 0d ? Math.max(1L, (long) Math.ceil(excess / rate * 1_000_000_000d)) : 0L;
    }

    void commit(long key, Probe probe) {
        if (pinned) {
            if (fixed) {
                fixedPinnedTat = probe.fixedNextTat;
            } else {
                pinnedTat = probe.nextTat;
            }
            if (pinnedEpoch != observationEpoch) {
                pinnedEpoch = observationEpoch;
                pinnedCount = 1;
            } else if (pinnedCount != Long.MAX_VALUE) {
                pinnedCount++;
            }
            return;
        }
        if (packed != null) {
            packed.commit(key, probe.packed);
            return;
        }
        if (exact != null) {
            if (exact.commit(
                    probe.slot,
                    key,
                    probe.fixedNextTat,
                    probe.fixedNextResidue,
                    fixedNow,
                    fixedRemainder)) {
                return;
            }
            if (spills != Long.MAX_VALUE) {
                spills++;
            }
        } else if (fixed) {
            hot.commitFixed(probe.slot, key, probe.fixedNextTat, probe.fixedNextResidue);
        } else {
            hot.commit(probe.slot, key, probe.nextTat);
        }
        if (!probe.cellsReady) {
            computeCells(key, probe);
        }
        for (int row = 0; row < salts.length; row++) {
            int cell = probe.cells[row];
            if (fixed) {
                if (fixedResidues == null) {
                    fixedDebt[row][cell] = Math.max(fixedDebt[row][cell], probe.fixedNextTat);
                } else if (earlier(
                        fixedDebt[row][cell],
                        fixedResidues[row][cell],
                        probe.fixedNextTat,
                        probe.fixedNextResidue)) {
                    fixedDebt[row][cell] = probe.fixedNextTat;
                    fixedResidues[row][cell] = probe.fixedNextResidue;
                }
            } else {
                debt[row][cell] = Math.max(debt[row][cell], probe.nextTat);
            }
            if (exact != null) {
                continue;
            }
            if (epochs[row][cell] != observationEpoch) {
                epochs[row][cell] = observationEpoch;
                counts[row][cell] = 1;
            } else if (counts[row][cell] != Long.MAX_VALUE) {
                counts[row][cell]++;
            }
        }
    }

    boolean isHot(long key) {
        if (packed != null) {
            return packed.contains(key);
        }
        if (exact != null) {
            return exact.contains(key);
        }
        return pinned ? initialized : hot.find(key) >= 0;
    }

    long observations(long key) {
        if (exact != null || packed != null) {
            return 0;
        } // No per-cell observation arrays in this mode.
        if (pinned) {
            return pinnedEpoch == observationEpoch ? pinnedCount : 0L;
        }
        long min = Long.MAX_VALUE;
        for (int row = 0; row < salts.length; row++) {
            int cell = index(key, row);
            min = Math.min(min, epochs[row][cell] == observationEpoch ? counts[row][cell] : 0L);
        }
        return min;
    }

    private double estimateTat(Probe probe) {
        double min = Double.POSITIVE_INFINITY;
        for (int row = 0; row < debt.length; row++) {
            min = Math.min(min, debt[row][probe.cells[row]]);
        }
        return Math.max(initialDebt, min);
    }

    private int index(long key, int row) {
        long hash = PrimitiveHotCache.mix(key ^ salts[row]);
        return widthMask >= 0 ? (int) hash & widthMask : Math.floorMod(hash, width);
    }

    static final class Probe {
        private PackedLedger.Plan packed;
        private int slot;
        private double nextTat;
        private long fixedNextTat;
        private int fixedNextResidue;
        private int[] cells;
        private boolean cellsReady;

        void resetCells() {
            cellsReady = false;
        }
    }
}
