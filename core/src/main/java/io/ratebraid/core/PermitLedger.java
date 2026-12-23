package io.ratebraid.core;

import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A policy-local, bounded virtual-time debt ledger. Pinned keys have scalar state.
 * Default keyed mode mirrors each debit to the sketch, including hot entries.
 * Opt-in lifecycle mode uses exact authority until expiry or conservative
 * spill. A cold key uses the minimum of its cells; collisions increase debt.
 * All accesses (including diagnostics) must hold lock.
 */
class PermitLedger {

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
    private final LifecycleExactTier lifecycle;
    private final RotatingOverflow rotating;
    private final SpillQueue fine;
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
    private int poolChecks;

    PermitLedger(int capacity, int depth, int width, Duration observationWindow, boolean fixed, boolean fractional) {
        this(capacity, depth, width, observationWindow, fixed, fractional, false);
    }

    PermitLedger(int capacity, int depth, int width, Duration observationWindow, boolean fixed,
                 boolean fractional, boolean lifecycleAware) {
        this(capacity, depth, width, observationWindow, fixed, fractional, lifecycleAware, null, capacity);
    }

    PermitLedger(int capacity, int depth, int width, Duration observationWindow, boolean fixed,
                 boolean fractional, boolean lifecycleAware, SharedExactMemory pool, int reserve) {
        this(capacity, depth, width, observationWindow, fixed, fractional, lifecycleAware, pool, reserve, false, null);
    }

    PermitLedger(int capacity, int depth, int width, Duration observationWindow, boolean fixed,
                 boolean fractional, boolean lifecycleAware, SharedExactMemory pool, int reserve,
                 boolean rotate, SpillQueue.Pool arena) {
        this(capacity, depth, width, observationWindow, fixed, fractional, lifecycleAware, pool, reserve,
                rotate, arena, false);
    }

    PermitLedger(int capacity, int depth, int width, Duration observationWindow, boolean fixed,
                 boolean fractional, boolean lifecycleAware, SharedExactMemory pool, int reserve,
                 boolean rotate, SpillQueue.Pool arena, boolean direct) {
        if (direct && (!rotate || !(arena instanceof IndexedOverflow.Arena))) {
            throw new IllegalArgumentException("direct spill requires indexed one-permit storage");
        }
        if (rotate && (!lifecycleAware || pool == null || pool.links == null)) {
            throw new IllegalArgumentException("rotating overflow requires segmented exact memory");
        }
        if (lifecycleAware && !fixed) {
            throw new IllegalArgumentException("lifecycle requires fixed-point accounting");
        }
        this.fixed = fixed;
        this.pinned = false;
        this.pinnedSpins = 0;
        this.hot = lifecycleAware ? null : new PrimitiveHotCache(capacity, fractional);
        this.lifecycle = direct ? new LifecycleExactTier(reserve, fractional)
                : lifecycleAware ? new LifecycleExactTier(capacity, fractional, pool, reserve) : null;
        this.width = width;
        this.widthMask = (width & (width - 1)) == 0 ? width - 1 : -1;
        this.counts = new long[depth][width];
        this.epochs = arena == null ? new long[depth][width] : null;
        this.fine = rotate && arena != null ? arena.stripe() : null;
        this.observationNanos = observationWindow.toNanos();
        this.debt = fixed ? null : new double[depth][width];
        int slices = arena instanceof IndexedOverflow.Arena index ? index.slices : 0;
        this.rotating = rotate ? new RotatingOverflow(depth, width, fractional, slices) : null;
        this.fixedDebt = fixed && !rotate ? new long[depth][width] : null;
        this.fixedResidues = fractional && !rotate ? new int[depth][width] : null;
        this.salts = new long[depth];
        for (int i = 0; i < depth; i++) {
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
        lifecycle = null;
        rotating = null;
        fine = null;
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
        precomputeCells(key, probe);
        if (lifecycle != null) {
            probe.lifecycleStarts = lifecycle.starts(key);
        }
    }

    private void precomputeCells(long key, Probe probe) {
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
     * Integer refinement of the virtual-time debt model. Fixed rates are rounded
     * DOWN once per grant. Carry fractional refill only across a continuous
     * generation, cap a huge elapsed interval at MAX + 1 (enough to drain every
     * possible outstanding debt), and rebase before any addition can overflow.
     */
    void advanceFixed(long now, FixedPointQuota.Grant grant, long coldStartDebt) {
        advanceFixed(now, grant, coldStartDebt, true);
    }

    private void advanceFixed(long now, FixedPointQuota.Grant grant, long coldStartDebt, boolean autoReclaim) {
        if (rotating != null && grant.cap() != FixedPointQuota.ONE) {
            throw new IllegalStateException("rotating overflow needs one permit");
        }
        if ((!initialized || previousGeneration != grant.generation()) && !pinned
                && rotating == null && fixedResidues == null && grant.rate() % FixedPointQuota.ONE != 0) {
            throw new IllegalStateException("fractional grant requires residue storage");
        }
        if (!initialized) {
            initialized = true;
            lastNanos = now;
            observationEpoch = Math.floorDiv(now, observationNanos);
            fixedRate = grant.rate();
            fixedCap = grant.cap();
            previousGeneration = grant.generation();
            fixedInitialDebt = coldStartDebt;
            fixedPinnedTat = coldStartDebt;
            return;
        }
        long elapsed = now - lastNanos;
        if (previousGeneration != grant.generation()) {
            if (lifecycle != null) {
                throw new IllegalStateException("lifecycle ledger requires static generation");
            }
            // Never carry fractional earned credit across a grant boundary.
            fixedRemainder = 0;
            // A new grant starts empty. Move the virtual origin past any
            // old debt in excess of the new cap (including any sub-quantum
            // residue). No stale cell can charge the smaller grant twice.
            fixedNow += Math.max(0L, fixedCap + 1 - grant.cap());
            fixedInitialDebt = fixedNow + grant.cap();
            if (pinned) {
                fixedPinnedTat = fixedInitialDebt;
            } else {
                hot.clear();
            }
        } else if (elapsed > 0) {
            long rate = Math.min(fixedRate, grant.rate());
            long advance = FixedPointQuota.earned(elapsed, rate, fixedRemainder, FixedPointQuota.MAX + 1);
            fixedRemainder = advance > FixedPointQuota.MAX ? 0
                    : FixedPointQuota.remainder(elapsed, rate, fixedRemainder);
            fixedNow += advance;
        }
        if (elapsed > 0) {
            lastNanos = now;
            long epoch = Math.floorDiv(now, observationNanos);
            if (!pinned && epochs == null && epoch != observationEpoch) {
                // All observation cells share this clock. Debt is independent.
                for (long[] row : counts) {
                    Arrays.fill(row, 0L);
                }
            }
            observationEpoch = epoch;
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
            } else {
                if (rotating != null) {
                    rotating.rebase(fixedNow);
                    if (fine != null) {
                        fine.rebase(fixedNow);
                    }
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
                }
                if (lifecycle != null) {
                    lifecycle.rebase(fixedNow);
                } else {
                    hot.clear();
                }
            }
            fixedInitialDebt = Math.max(0L, fixedInitialDebt - fixedNow);
            fixedNow = 0;
        }
        fixedRate = grant.rate();
        fixedCap = grant.cap();
        previousGeneration = grant.generation();
        if (autoReclaim && lifecycle != null && (fine != null || lifecycle.underPressure())
                && (++poolChecks & 63) == 0) {
            if (fine != null) {
                fine.sweep(fixedNow, fixedRemainder);
                if (!lifecycle.underPressure()) {
                    return;
                }
            }
            lifecycle.reclaimOne(fixedNow, fixedRemainder);
        }
    }

    /** Explicit maintenance in the same monotonic time domain as admission. */
    boolean reclaimSharedPage(long now, FixedPointQuota.Grant grant) {
        if (!initialized || lifecycle == null) {
            return false;
        }
        advanceFixed(effectiveNow(now), grant, 0L, false);
        if (fine != null) {
            fine.sweep(fixedNow, fixedRemainder);
        }
        return lifecycle.reclaimOne(fixedNow, fixedRemainder);
    }

    // Both pinned locks held. The compiler requires integral permits/sec,
    // so elapsed nanoseconds times the rate gives exact nano-permits.
    long clipped(long now, PermitLedger other) {
        if (!initialized || !other.initialized || lastNanos != other.lastNanos) {
            return 0; // First joint observation establishes a common baseline.
        }
        long elapsed = now - lastNanos;
        long rate = fixedRate / FixedPointQuota.ONE;
        if (elapsed <= 0) {
            return 0;
        }
        // At most MAX can retire this debt and at most MAX can fit next door.
        if (elapsed > 2 * FixedPointQuota.MAX / rate) {
            return FixedPointQuota.MAX;
        }
        return Math.max(0, elapsed * rate - debt());
    }

    private long debt() {
        return Math.max(0, fixedPinnedTat - fixedNow);
    }

    void absorb(long surplus) {
        fixedPinnedTat -= Math.min(debt(), surplus);
    }

    long jointRetry(long ownRetry, PermitLedger sibling) {
        if (ownRetry == 0) {
            return 0;
        }
        // Earliest t with ownRate*t + max(0, siblingRate*t - siblingDebt) >= missing.
        long missing = debt() - (fixedCap - FixedPointQuota.ONE);
        long combined = fixedRate / FixedPointQuota.ONE + sibling.fixedRate / FixedPointQuota.ONE;
        return Math.min(ownRetry, 1 + (missing + sibling.debt() - 1) / combined);
    }

    private static boolean earlier(long time, int residue, long other, long otherResidue) {
        return time < other || (time == other && residue < otherResidue);
    }

    private long prepareFixed(long key, Probe probe) {
        if (fixedRate == 0 || fixedCap < FixedPointQuota.ONE) {
            return Long.MAX_VALUE;
        }
        long tat;
        int residue = 0;
        if (pinned) {
            tat = fixedPinnedTat;
        } else {
            if (lifecycle != null) {
                if (!probe.cellsReady) {
                    // A hot hit needs no cell reads; hash starts now when the single-key path
                    // did not precompute them outside the lock.
                    probe.lifecycleStarts = lifecycle.starts(key);
                }
                probe.versionOrFingerprint = lifecycle.version();
            }
            int slot = lifecycle == null ? hot.find(key)
                    : lifecycle.find(key, probe.lifecycleStarts, fixedNow, fixedRemainder);
            if (slot >= 0) {
                tat = lifecycle == null ? hot.fixedTat(slot) : lifecycle.deadline(slot);
                residue = lifecycle == null ? hot.residue(slot) : lifecycle.residue(slot);
                if (lifecycle == null) {
                    hot.touch(slot);
                }
            } else if (rotating != null) {
                RotatingOverflow.Bank bank = rotating.match(key, fixedNow, fixedRemainder);
                tat = fixedInitialDebt;
                if (bank != null && bank.deadline() >= tat) {
                    tat = bank.deadline();
                    residue = bank.residue();
                }
                if (fine != null) {
                    // Segmented storage always rechecks exact placement at commit.
                    // Reuse its version word for the stable, owner-local fingerprint.
                    int code = fine.fingerprint(key);
                    probe.versionOrFingerprint = code;
                    if (fine instanceof IndexedOverflow index && index.interested(code)) {
                        CollisionReserve side = index.reserve();
                        int owner = side.owner(key, code);
                        if (owner >= 0) {
                            // Only a successful commit installs a full owner. A
                            // hint alone never makes a tag safe to disregard.
                            probe.slot = slot;
                            long due = side.due[owner];
                            int fraction = side.residues[owner];
                            if (earlier(due, fraction, fixedNow, fixedRemainder)) {
                                due = fixedNow;
                                fraction = (int) fixedRemainder;
                            }
                            probe.fixedNextTat = due + FixedPointQuota.ONE;
                            probe.fixedNextResidue = fraction;
                            return FixedPointQuota.retryPermit(due - fixedNow,
                                    fraction - fixedRemainder, fixedRate);
                        }
                    }
                    int i = fine.lookup(code);
                    long due = i == 0 ? 0L : fine instanceof IndexedOverflow tags
                            ? tags.deadlineFor(code, i) : fine.deadline(i);
                    if (i != 0 && fine instanceof IndexedOverflow index && index.reserve() != null
                            && earlier(fixedNow, (int) fixedRemainder, due, fine.residue(i))) {
                        index.observe(i, code, key, fixedNow, fixedRemainder, due);
                    }
                    if (i != 0 && earlier(tat, residue, due, fine.residue(i))) {
                        tat = due;
                        residue = fine.residue(i);
                    }
                }
            } else {
                if (!probe.cellsReady) {
                    precomputeCells(key, probe);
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
                if (lifecycle == null && hot.repeated(key)) {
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
        return FixedPointQuota.retryPermit(probe.fixedNextTat - fixedNow - fixedCap,
                residue - fixedRemainder, fixedRate);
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
                precomputeCells(key, probe);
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
        if (lifecycle != null) {
            commitLifecycle(key, probe);
        } else if (fixed) {
            hot.commitFixed(probe.slot, key, probe.fixedNextTat, probe.fixedNextResidue);
        } else {
            hot.commit(probe.slot, key, probe.nextTat);
        }
        if (!probe.cellsReady) {
            precomputeCells(key, probe);
        }
        for (int row = 0; row < salts.length; row++) {
            int cell = probe.cells[row];
            if (lifecycle != null) {
                // Exact-first authority is not mirrored. Observation accounting remains independent.
            } else if (fixed) {
                if (fixedResidues == null) {
                    fixedDebt[row][cell] = Math.max(fixedDebt[row][cell], probe.fixedNextTat);
                } else if (earlier(fixedDebt[row][cell], fixedResidues[row][cell],
                        probe.fixedNextTat, probe.fixedNextResidue)) {
                    fixedDebt[row][cell] = probe.fixedNextTat;
                    fixedResidues[row][cell] = probe.fixedNextResidue;
                }
            } else {
                debt[row][cell] = Math.max(debt[row][cell], probe.nextTat);
            }
            if (epochs != null && epochs[row][cell] != observationEpoch) {
                epochs[row][cell] = observationEpoch;
                counts[row][cell] = 1;
            } else if (counts[row][cell] != Long.MAX_VALUE) {
                counts[row][cell]++;
            }
        }
    }

    int liveSharedSlots() {
        return lifecycle.liveSharedSlots(fixedNow, fixedRemainder);
    }

    private void commitLifecycle(long key, Probe probe) {
        long next = probe.fixedNextTat;
        int residue = probe.fixedNextResidue;
        if (lifecycle.segmented() || fine instanceof IndexedOverflow) {
            if (fine instanceof IndexedOverflow index && index.reserve() != null) {
                int code = probe.slot < 0 ? (int) probe.versionOrFingerprint : fine.fingerprint(key);
                if (index.interested(code)
                        && index.reserve().commit(key, code, next, residue, fixedNow, fixedRemainder)) {
                    return;
                }
            }
            boolean stored = lifecycle.segmented()
                    ? lifecycle.commitSegmented(key, probe.lifecycleStarts, next, residue, fixedNow, fixedRemainder)
                    : lifecycle.insertPrivate(key, probe.lifecycleStarts, next, residue, fixedNow, fixedRemainder);
            if (!stored) {
                if (rotating != null) {
                    int code = fine == null ? 0 : probe.slot < 0
                            ? (int) probe.versionOrFingerprint : fine.fingerprint(key);
                    boolean saved = fine instanceof IndexedOverflow index
                            ? index.appendKey(key, code, next, residue, fixedNow, fixedRemainder)
                            : fine != null && fine.append(code, next, residue, fixedNow, fixedRemainder);
                    if (!saved) {
                        rotating.spill(key, fixedNow, fixedRemainder);
                    }
                } else {
                    spill(key, next, residue);
                }
            }
            return;
        }
        int slot = probe.slot;
        if (slot >= 0 && lifecycle.live(slot, fixedNow, fixedRemainder) && lifecycle.key(slot) == key) {
            lifecycle.put(slot, key, next, residue);
            return;
        }
        // Another selected target may have relocated/displaced this key. Revalidate
        // the miss snapshot by version, otherwise search all legal positions again.
        slot = slot < 0 && probe.versionOrFingerprint == lifecycle.version()
                ? lifecycle.selectAbsent(probe.lifecycleStarts, fixedNow, fixedRemainder)
                : lifecycle.select(key, probe.lifecycleStarts, fixedNow, fixedRemainder);
        if (lifecycle.live(slot, fixedNow, fixedRemainder) && lifecycle.key(slot) != key) {
            // Preserve exact authority whenever the victim has an expired alternate slot.
            if (lifecycle.relocateVictim(slot, fixedNow, fixedRemainder)) {
                lifecycle.put(slot, key, next, residue);
                return;
            }
            long victimTat = lifecycle.deadline(slot);
            int victimResidue = lifecycle.residue(slot);
            // Retain longer-lived exact authority; alternatively spill the incoming debt.
            if (!earlier(victimTat, victimResidue, next, residue)) {
                spill(key, next, residue);
                return;
            }
            // Publication precedes overwrite; lock spans the whole composed transaction.
            spill(lifecycle.key(slot), victimTat, victimResidue);
        }
        // Snapshot preparation may have seen an entry subsequently displaced by
        // another distinct target of this transaction. Its prepared deadline is
        // still a conservative upper bound on that key's true committed debt.
        if (!lifecycle.put(slot, key, next, residue)) {
            spill(key, next, residue);
        }
    }

    private void spill(long key, long next, int residue) {
        for (int row = 0; row < salts.length; row++) {
            int cell = index(key, row);
            int part = fixedResidues == null ? 0 : fixedResidues[row][cell];
            if (earlier(fixedDebt[row][cell], part, next, residue)) {
                fixedDebt[row][cell] = next;
                if (fixedResidues != null) {
                    fixedResidues[row][cell] = residue;
                }
            }
        }
    }

    boolean isHot(long key) {
        return pinned ? initialized : lifecycle != null
                ? lifecycle.find(key, fixedNow, fixedRemainder) >= 0 : hot.find(key) >= 0;
    }

    long observations(long key) {
        if (pinned) {
            return pinnedEpoch == observationEpoch ? pinnedCount : 0L;
        }
        long min = Long.MAX_VALUE;
        for (int row = 0; row < salts.length; row++) {
            int cell = index(key, row);
            min = Math.min(min, epochs == null || epochs[row][cell] == observationEpoch ? counts[row][cell] : 0L);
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
        int slot;
        private long lifecycleStarts;
        long versionOrFingerprint;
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
